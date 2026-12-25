package labs.cerberus.ts.web

import labs.cerberus.ts.query.QueryException
import labs.cerberus.ts.query.QueryRow
import labs.cerberus.ts.rest.*
import labs.cerberus.ts.service.RestRequest
import labs.cerberus.ts.service.RestService
import labs.cerberus.ts.teamspeak.Client
import labs.cerberus.ts.teamspeak.TeamSpeakServer

/** Acts on connected people. Every request names the unique ID, because the server reuses client IDs. */
class WebModerationApi(server: TeamSpeakServer, rest: RestService) : TeamSpeakWebApi(server), AutoCloseable {
    private val registration = rest.registerController(Controller())
    data class PokeInput(val uniqueId: String, val message: String)
    data class MoveInput(val uniqueId: String, val channelId: Int)
    data class KickInput(val uniqueId: String, val from: String, val reason: String = "")
    data class BanInput(val uniqueId: String, val seconds: Long, val clientId: Int? = null, val includeIp: Boolean = false, val reason: String = "")

    /** The server cuts longer texts without an error. */
    private fun text(value: String, max: Int, label: String) {
        if (value.codePointCount(0, value.length) > max || value.any(Char::isISOControl))
            throw RestException(400, "$label: höchstens $max Zeichen, ohne Zeilenumbruch.")
    }
    private fun find(clients: List<Client>, id: Int, uniqueId: String): Client {
        val client = clients.find { it.id == id && !it.isQueryClient } ?: throw RestException(404, "Dieser Client ist nicht mehr verbunden.")
        if (client.uniqueId != uniqueId) throw RestException(409, "Unter dieser Client-ID ist inzwischen jemand anderes verbunden. Liste neu laden.")
        return client
    }
    /** Client commands address a number only; look it up immediately before use. */
    private fun act(id: Int, uniqueId: String, action: (Client) -> Unit) = query {
        val client = find(server.clients(refresh = true), id, uniqueId)
        try { action(client) } catch (e: QueryException) {
            if (e.error.id == 512) throw RestException(404, "Dieser Client ist nicht mehr verbunden.") else throw e
        } finally { server.invalidate() }
    }
    private fun reason(value: String) = if (value.isBlank()) "" else ", Grund: $value"
    private fun duration(seconds: Long) = when {
        seconds == 0L -> "dauerhaft"
        seconds % 86400 == 0L -> (seconds / 86400).let { if (it == 1L) "1 Tag" else "$it Tage" }
        seconds % 3600 == 0L -> (seconds / 3600).let { if (it == 1L) "1 Stunde" else "$it Stunden" }
        else -> "${seconds / 60} Minuten"
    }
    private fun value(row: QueryRow, key: String) = row[key]?.takeIf(String::isNotEmpty)
    private fun label(ban: QueryRow) = listOf("lastnickname", "name", "ip", "uid").firstNotNullOfOrNull { value(ban, it) } ?: "Bann ${ban["banid"]}"

    @RestController("/api/web")
    inner class Controller {
        @RequestMapping(RequestMethod.POST, "/clients/{id}/poke")
        fun poke(@PathParam("id") id: Int, @RequestBody body: PokeInput, request: RestRequest) {
            if (body.message.isBlank()) throw RestException(400, "Nachricht eingeben.")
            text(body.message, 100, "Nachricht")
            act(id, body.uniqueId) {
                request.auditDetail = "${it.nickname}: ${body.message}"
                server.poke(id, body.message)
            }
        }
        @RequestMapping(RequestMethod.POST, "/clients/{id}/move")
        fun move(@PathParam("id") id: Int, @RequestBody body: MoveInput, request: RestRequest) = act(id, body.uniqueId) {
            val channel = server.channels(refresh = true).find { channel -> channel.id == body.channelId }
                ?: throw RestException(404, "Dieser Channel existiert nicht mehr.")
            if (it.channelId == channel.id) throw RestException(409, "${it.nickname} ist bereits in diesem Channel.")
            request.auditDetail = "${it.nickname} nach ${channel.name}"
            server.move(id, channel.id)
        }
        @RequestMapping(RequestMethod.POST, "/clients/{id}/kick")
        fun kick(@PathParam("id") id: Int, @RequestBody body: KickInput, request: RestRequest) {
            if (body.from !in setOf("channel", "server")) throw RestException(400, "Kicken geht aus dem Channel oder vom Server.")
            text(body.reason, 80, "Grund")
            val fromServer = body.from == "server"
            act(id, body.uniqueId) {
                request.auditDetail = it.nickname + (if (fromServer) " vom Server" else " aus dem Channel") + reason(body.reason)
                try { server.kick(id, fromServer, body.reason) } catch (e: QueryException) {
                    if (e.error.id == 770) throw RestException(409, "${it.nickname} ist bereits im Standard-Channel.") else throw e
                }
            }
        }
        @RequestMapping(RequestMethod.GET, "/bans")
        fun bans() = query { rows("banlist").map {
            mapOf("id" to it.getValue("banid").toInt(), "uniqueId" to value(it, "uid"), "ip" to value(it, "ip"), "name" to value(it, "name"),
                "myTeamSpeakId" to value(it, "mytsid"), "nickname" to value(it, "lastnickname"), "reason" to it["reason"].orEmpty(),
                "invoker" to value(it, "invokername"), "createdAt" to it["created"]?.toLongOrNull(), "seconds" to (it["duration"]?.toLongOrNull() ?: 0))
        } }
        /** banadd disconnects a present client as well and still works after the person has left. */
        @RequestMapping(RequestMethod.POST, "/bans")
        fun ban(@RequestBody body: BanInput, request: RestRequest) {
            if (body.seconds != 0L && body.seconds !in 60..315_360_000) throw RestException(400, "Dauer: 1 Minute bis 10 Jahre oder dauerhaft.")
            text(body.reason, 80, "Grund")
            query {
                // Options are independent of the cached list: addresses are read here and nowhere else.
                val clients = run("clientlist", options = setOf("uid", "ip")).rows.map(Client::from)
                val rule = mapOf("time" to "${body.seconds}", "banreason" to body.reason)
                fun detail(nickname: String, scope: String) = "$nickname, ${duration(body.seconds)}, $scope${reason(body.reason)}"
                try {
                    if (body.includeIp) {
                        val client = find(clients, body.clientId ?: throw RestException(409, "Die IP-Adresse lässt sich nur sperren, solange der Client verbunden ist."), body.uniqueId)
                        val address = value(client.properties, "connection_client_ip")
                            ?: throw RestException(403, "Der Query-Bot darf keine IP-Adressen sehen. Ohne IP-Sperre bannen.")
                        val others = clients.filter { it.id != client.id && it.properties["connection_client_ip"] == address }
                        if (others.isNotEmpty()) throw RestException(409, "Dieselbe IP-Adresse nutzen auch: " +
                            "${others.take(5).joinToString { it.nickname }}${if (others.size > 5) " und ${others.size - 5} weitere" else ""}. Ohne IP-Sperre bannen.")
                        request.auditDetail = detail(client.nickname, "Identität und IP-Adresse")
                        run("banclient", mapOf("clid" to "${client.id}") + rule)
                    } else {
                        // Any text would be accepted as an identity and then never match.
                        val nickname = clients.find { it.uniqueId == body.uniqueId && !it.isQueryClient }?.nickname
                            ?: try { run("clientgetnamefromuid", mapOf("cluid" to body.uniqueId)).rows.first().getValue("name") } catch (e: QueryException) {
                                if (e.error.id == 512) throw RestException(404, "Diese Identität ist dem Server nicht bekannt.") else throw e
                            }
                        request.auditDetail = detail(nickname, "nur Identität")
                        run("banadd", mapOf("uid" to body.uniqueId) + rule)
                    }
                } finally { server.invalidate() }
            }
        }
        @RequestMapping(RequestMethod.DELETE, "/bans/{id}")
        fun lift(@PathParam("id") id: Int, request: RestRequest) {
            positive(id)
            query {
                val ban = rows("banlist").find { it["banid"] == "$id" } ?: throw RestException(404, "Dieser Bann besteht nicht mehr.")
                request.auditDetail = label(ban)
                run("bandel", mapOf("banid" to "$id"))
            }
        }
    }
    override fun close() = registration.close()
}
