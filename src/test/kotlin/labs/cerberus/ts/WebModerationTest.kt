package labs.cerberus.ts

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.query.*
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import labs.cerberus.ts.web.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.time.*
import kotlin.test.*

class WebModerationTest {
    @TempDir lateinit var directory: Path
    private val mapper = jacksonObjectMapper()
    private val password = "A correct horse battery password!"
    private val alice = "fixture-alice"
    private val bot = "fixture-bot"

    private inner class Fixture(limit: Int = 1000) : AutoCloseable {
        val query = AdministrationFixture()
        val server = TeamSpeakServer(ConnectionConfig(password = "test", minimumCommandInterval = Duration.ZERO), EventBus()) { query }.apply { connect() }
        val accounts = WebAccounts(directory.resolve("accounts.json"), null)
        private val tokens = TokenService(directory.resolve("tokens.json"))
        val admin = tokens.generate(setOf("GET /api/web/*", "POST /api/web/*", "PUT /api/web/*", "DELETE /api/web/*", "POST /api/plugins/*"))
        val read = tokens.generate(setOf("GET /api/web/*"))
        val rest = RestService(tokens)
        private val owned = listOf(WebAudit(directory.resolve("audit.jsonl"), rest, limit = limit), WebAuthApi(accounts, rest),
            WebAdministrationApi(server, rest), WebModerationApi(server, rest),
            rest.route("POST", "/api/plugins/music/bots/{id}/actions") { RestResponse(body = mapOf("ok" to true)) })
        private val client = HttpClient.newHttpClient()
        init { rest.start(InetSocketAddress("127.0.0.1", 0)) }
        fun send(method: String, path: String, body: Any? = null, headers: Map<String, String> = mapOf("Authorization" to "Bearer $admin")): HttpResponse<String> {
            val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:${rest.port}$path")).timeout(Duration.ofSeconds(10))
                .header("X-Cerberus-Client", "web").header("Content-Type", "application/json")
            headers.forEach(builder::header)
            return client.send(builder.method(method, body?.let { HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(it)) }
                ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        }
        fun expect(status: Int, method: String, path: String, body: Any? = null, headers: Map<String, String> = mapOf("Authorization" to "Bearer $admin")): JsonNode {
            val response = send(method, path, body, headers)
            assertEquals(status, response.statusCode(), "$method $path: ${response.body()}")
            return mapper.readTree(response.body().ifEmpty { "null" })
        }
        /** Registers an account and returns the headers of its browser session. */
        fun session(name: String, role: WebAccounts.Role): Map<String, String> {
            val first = accounts.setupRequired()
            val user = accounts.register(name, password, if (first) accounts.setupCode() else null)
            if (!first) accounts.update(user.id, role, WebAccounts.Status.ACTIVE)
            val response = send("POST", "/api/auth/login", mapOf("username" to name, "password" to password), emptyMap())
            assertEquals(200, response.statusCode(), response.body())
            return mapOf("Cookie" to response.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';'),
                "X-CSRF-Token" to mapper.readTree(response.body())["csrfToken"].asText())
        }
        fun sent(name: String) = query.commands.filter { it.name == name }
        fun audit() = expect(200, "GET", "/api/web/audit").toList()
        override fun close() { owned.asReversed().forEach(AutoCloseable::close); rest.close(); server.close(); client.close() }
    }

    @Test fun `client actions reach exactly the chosen client`(): Unit = Fixture().use { f ->
        f.expect(204, "POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to "Bitte leiser | danke"))
        assertEquals(mapOf("clid" to "11", "msg" to "Bitte leiser | danke"), f.sent("clientpoke").single().parameters)
        f.expect(204, "POST", "/api/web/clients/11/move", mapOf("uniqueId" to alice, "channelId" to 3))
        assertEquals(mapOf("clid" to "11", "cid" to "3"), f.sent("clientmove").single().parameters)
        assertTrue("bereits" in f.expect(409, "POST", "/api/web/clients/11/move", mapOf("uniqueId" to alice, "channelId" to 3))["error"].asText())
        f.expect(404, "POST", "/api/web/clients/11/move", mapOf("uniqueId" to alice, "channelId" to 77))
        f.expect(204, "POST", "/api/web/clients/11/kick", mapOf("uniqueId" to alice, "from" to "channel", "reason" to "Pause"))
        assertEquals(mapOf("clid" to "11", "reasonid" to "4", "reasonmsg" to "Pause"), f.sent("clientkick").single().parameters)
        assertTrue("Standard-Channel" in f.expect(409, "POST", "/api/web/clients/11/kick", mapOf("uniqueId" to alice, "from" to "channel"))["error"].asText())
        f.expect(204, "POST", "/api/web/clients/11/kick", mapOf("uniqueId" to alice, "from" to "server"))
        assertEquals("5", f.sent("clientkick").last().parameters["reasonid"])
        assertTrue(f.server.clients().none { it.id == 11 }, "The client list must not be served from an outdated cache")
    }

    @Test fun `a reused or freed client id never hits somebody else`(): Unit = Fixture().use { f ->
        f.query.replaceClient(11, "fixture-gone")
        val actions = listOf("poke" to mapOf("message" to "x"), "move" to mapOf("channelId" to 2), "kick" to mapOf("from" to "server"))
        for ((action, body) in actions) f.expect(409, "POST", "/api/web/clients/11/$action", body + ("uniqueId" to alice))
        f.expect(409, "POST", "/api/web/bans", mapOf("uniqueId" to alice, "clientId" to 11, "includeIp" to true, "seconds" to 0))
        f.query.replaceClient(11, null)
        for ((action, body) in actions) f.expect(404, "POST", "/api/web/clients/11/$action", body + ("uniqueId" to alice))
        // Query sessions cannot be moderated, including the framework's own.
        for ((action, body) in actions) f.expect(404, "POST", "/api/web/clients/99/$action", body + ("uniqueId" to ""))
        assertTrue(listOf("clientpoke", "clientmove", "clientkick", "banclient", "banadd").all { f.sent(it).isEmpty() })
    }

    @Test fun `limits that TeamSpeak would silently cut are refused`(): Unit = Fixture().use { f ->
        fun poke(message: String) = f.send("POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to message)).statusCode()
        fun kick(reason: String, from: String = "channel") = f.send("POST", "/api/web/clients/12/kick", mapOf("uniqueId" to bot, "from" to from, "reason" to reason)).statusCode()
        fun ban(seconds: Any?, reason: String = "") = f.send("POST", "/api/web/bans", mapOf("uniqueId" to alice, "seconds" to seconds, "reason" to reason)).statusCode()
        assertEquals(204, poke("\uD83D\uDE00".repeat(100))); assertEquals(204, poke("ä".repeat(100)))
        for (message in listOf("", "  ", "x".repeat(101), "a\nb", "a\u0000")) assertEquals(400, poke(message), message)
        for (reason in listOf("x".repeat(81), "a\tb")) assertEquals(400, kick(reason))
        assertEquals(400, kick("", "nirgendwo")); assertEquals(204, kick("ü".repeat(80)))
        for (seconds in listOf(-1, 59, 315_360_001L, null)) assertEquals(400, ban(seconds), "$seconds")
        assertEquals(400, ban(60, "x".repeat(81)))
        assertTrue(f.sent("banadd").isEmpty())
    }

    @Test fun `an identity ban also works after the person has left`(): Unit = Fixture().use { f ->
        f.expect(204, "POST", "/api/web/bans", mapOf("uniqueId" to alice, "clientId" to 11, "seconds" to 3600, "reason" to "Spam"))
        assertEquals(mapOf("uid" to alice, "time" to "3600", "banreason" to "Spam"), f.sent("banadd").single().parameters)
        assertTrue(f.expect(200, "GET", "/api/web/bans").single().let { it["uniqueId"].asText() == alice && it["ip"].isNull && it["nickname"].asText() == "UI-Testnutzer" })
        f.expect(204, "POST", "/api/web/bans", mapOf("uniqueId" to "fixture-gone", "seconds" to 0))
        assertEquals("Schon weg, dauerhaft, nur Identität", f.audit().first()["detail"].asText())
        // TeamSpeak accepts any text as an identity; such a ban would never match anybody.
        f.expect(404, "POST", "/api/web/bans", mapOf("uniqueId" to "quatsch", "seconds" to 0))
        f.expect(409, "POST", "/api/web/bans", mapOf("uniqueId" to "fixture-gone", "seconds" to 0, "includeIp" to true))
        assertEquals(2, f.sent("banadd").size); assertTrue(f.sent("banclient").isEmpty())
    }

    @Test fun `an address ban is refused while it would lock out others`(): Unit = Fixture().use { f ->
        val refused = f.expect(409, "POST", "/api/web/bans", mapOf("uniqueId" to bot, "clientId" to 12, "seconds" to 0, "includeIp" to true))
        assertTrue("Test-Query" in refused["error"].asText(), refused.toString())
        assertTrue(f.sent("banclient").isEmpty()); assertEquals(0, f.expect(200, "GET", "/api/web/bans").size())
        f.expect(204, "POST", "/api/web/bans", mapOf("uniqueId" to alice, "clientId" to 11, "seconds" to 0, "includeIp" to true, "reason" to "Dauerhaft"))
        val rules = f.expect(200, "GET", "/api/web/bans").toList()
        assertEquals(listOf(alice, null), rules.map { it["uniqueId"].textValue() }); assertEquals(listOf(null, "203.0.113.10"), rules.map { it["ip"].textValue() })
        assertTrue(rules.all { it["seconds"].asLong() == 0L && it["reason"].asText() == "Dauerhaft" && it["createdAt"].asLong() == 1798221771L })
        rules.forEach { f.expect(204, "DELETE", "/api/web/bans/${it["id"].asInt()}") }
        assertEquals(0, f.expect(200, "GET", "/api/web/bans").size())
        f.expect(404, "DELETE", "/api/web/bans/${rules[0]["id"].asInt()}"); f.expect(400, "DELETE", "/api/web/bans/0")
    }

    @Test fun `only administrators moderate and see addresses`(): Unit = Fixture().use { f ->
        val owner = f.session("Owner", WebAccounts.Role.ADMIN)
        val others = listOf(f.session("Listener", WebAccounts.Role.VIEWER), f.session("Musician", WebAccounts.Role.MUSIC))
        for (headers in others) {
            for (path in listOf("/api/web/bans", "/api/web/audit")) f.expect(403, "GET", path, headers = headers)
            f.expect(403, "POST", "/api/web/clients/11/kick", mapOf("uniqueId" to alice, "from" to "server"), headers)
            f.expect(403, "POST", "/api/web/bans", mapOf("uniqueId" to alice, "seconds" to 0), headers)
            f.expect(200, "GET", "/api/web/groups/server", headers = headers)
        }
        f.expect(401, "POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to "x"), mapOf("Authorization" to "Bearer ${f.read}"))
        f.expect(200, "GET", "/api/web/bans", headers = owner)
        f.expect(204, "POST", "/api/web/clients/11/kick", mapOf("uniqueId" to alice, "from" to "server"), owner)
        f.query.close()
        f.expect(503, "GET", "/api/web/bans", headers = owner)
    }

    @Test fun `the log names account action and target but never a secret`(): Unit = Fixture().use { f ->
        val owner = f.session("Owner", WebAccounts.Role.ADMIN)
        f.session("Listener", WebAccounts.Role.VIEWER)
        f.expect(204, "POST", "/api/web/clients/11/kick", mapOf("uniqueId" to alice, "from" to "server", "reason" to "Störung"), owner)
        f.audit().first().let {
            assertEquals("Owner", it["actor"].asText()); assertEquals("Client gekickt", it["action"].asText())
            assertEquals("UI-Testnutzer vom Server, Grund: Störung", it["detail"].asText()); assertTrue(it["confirmed"].asBoolean())
        }
        f.expect(204, "POST", "/api/web/clients/12/move", mapOf("uniqueId" to bot, "channelId" to 3))
        assertEquals(listOf("API-Token", "Client verschoben", "Musik-Testclient nach Support"), f.audit().first().let { listOf("actor", "action", "detail").map { key -> it[key].asText() } })
        f.expect(204, "POST", "/api/web/bans", mapOf("uniqueId" to bot, "seconds" to 86400), owner)
        assertEquals("Musik-Testclient, 1 Tag, nur Identität", f.audit().first()["detail"].asText())
        f.expect(204, "DELETE", "/api/web/bans/1", headers = owner)
        assertEquals("Bann aufgehoben" to "Musik-Testclient", f.audit().first().let { it["action"].asText() to it["detail"].asText() })
        val channel = f.expect(200, "POST", "/api/web/channels", mapOf("name" to "Geheimraum", "newPassword" to "channel-secret-42"), owner)["id"].asInt()
        assertEquals("Channel erstellt" to "Geheimraum", f.audit().first().let { it["action"].asText() to it["detail"].asText() })
        f.expect(204, "DELETE", "/api/web/channels/$channel", mapOf("expectedName" to "Geheimraum"), owner)
        assertEquals("Geheimraum (ID $channel)", f.audit().first()["detail"].asText())
        val listener = f.accounts.users().first { it.username == "Listener" }
        f.expect(200, "PUT", "/api/auth/users/${listener.id}", mapOf("role" to "MUSIC", "status" to "ACTIVE"), owner)
        assertEquals("Web-Konto geändert" to "Listener", f.audit().first().let { it["action"].asText() to it["detail"].asText().substringBefore(',') })
        f.expect(204, "DELETE", "/api/auth/users/${listener.id}", headers = owner)
        assertEquals("Web-Konto gelöscht" to "Listener", f.audit().first().let { it["action"].asText() to it["detail"].asText() })
        val count = f.audit().size
        // Refused requests, reads, sign-ins and music controls are no changes to the server.
        f.expect(404, "POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to "x"), owner)
        f.expect(200, "POST", "/api/plugins/music/bots/radio/actions", mapOf("action" to "pause"))
        f.session("Late", WebAccounts.Role.VIEWER)
        assertEquals(count, f.audit().size)
        val stored = Files.readString(directory.resolve("audit.jsonl"))
        for (secret in listOf("channel-secret-42", password, f.admin, owner.getValue("X-CSRF-Token"))) assertFalse(secret in stored)
    }

    @Test fun `the log survives restarts damage and stays bounded`() {
        val file = directory.resolve("audit.jsonl")
        Fixture(limit = 5).use { f -> repeat(12) { f.expect(204, "POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to "Nr. $it")) }
            assertEquals(5, f.audit().size); assertTrue("Nr. 11" in f.audit().first()["detail"].asText()) }
        assertTrue(Files.readAllLines(file).size < 12)
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        // A crash can leave half a line; neither it nor the following entry may be lost with the rest.
        Files.writeString(file, "{\"time\":17", StandardOpenOption.APPEND)
        Fixture(limit = 5).use { f ->
            assertEquals(5, f.audit().size)
            f.expect(204, "POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to "Danach"))
        }
        Fixture(limit = 5).use { f -> assertEquals(5, f.audit().size); assertTrue("Danach" in f.audit().first()["detail"].asText()) }
    }

    @Test fun `an unwritable log is reported but never undoes the action`() {
        Files.createDirectories(directory.resolve("audit.jsonl"))
        Fixture().use { f ->
            f.expect(204, "POST", "/api/web/clients/11/poke", mapOf("uniqueId" to alice, "message" to "x"))
            assertEquals(1, f.audit().size)
        }
    }
}
