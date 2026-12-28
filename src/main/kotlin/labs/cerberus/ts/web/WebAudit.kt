package labs.cerberus.ts.web

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.plugin.ResourceScope
import labs.cerberus.ts.service.*
import java.io.IOException
import java.nio.file.*
import java.time.Clock

/**
 * Who changed what through the web interface, newest first. One JSON object per line, so an interrupted
 * write costs at most one entry. Music controls are left out: they would bury everything else.
 */
class WebAudit(private val file: Path, rest: RestService, private val clock: Clock = Clock.systemUTC(), private val limit: Int = 1000) : AutoCloseable {
    /** [confirmed] is false when the server failed to answer: the change may or may not have happened. */
    data class Entry(val time: Long, val actor: String, val action: String, val detail: String?, val confirmed: Boolean)
    private val mapper = jacksonObjectMapper()
    private val log = System.getLogger(javaClass.name)
    private val entries = ArrayDeque<Entry>()
    private var lines = 0
    private val scope = ResourceScope()

    init {
        require(limit > 0)
        try { load() } catch (e: IOException) { log.log(System.Logger.Level.WARNING, "The web change log cannot be read: ${e.message}", e) }
        try {
            scope.own(rest.observeWrites(::record))
            scope.own(rest.route("GET", "/api/web/audit") { RestResponse(body = entries()) })
        } catch (e: Throwable) { scope.close(); throw e }
    }
    @Synchronized fun entries(): List<Entry> = entries.toList()

    private fun load() {
        if (!Files.exists(file)) return
        val stored = Files.readString(file)
        val rows = stored.lines().filter(String::isNotBlank)
        val valid = rows.mapNotNull { runCatching { mapper.readValue(it, Entry::class.java) }.getOrNull() }
        valid.takeLast(limit).forEach(entries::addFirst)
        lines = rows.size
        // Otherwise the next entry would continue the damaged line.
        if (valid.size < rows.size || stored.isNotEmpty() && !stored.endsWith("\n")) rewrite()
    }
    private fun record(request: RestRequest, route: String, status: Int) {
        val action = request.auditAction ?: ACTIONS["${request.method} $route"] ?: if (route.startsWith("/api/web/")) "${request.method} ${request.path}" else return
        if (status in 300..499) return
        add(Entry(clock.instant().epochSecond, request.actor ?: "Unbekannt", action, request.auditDetail ?: describe(request, route), status < 300))
    }
    @Synchronized private fun add(entry: Entry) {
        entries.addFirst(entry)
        while (entries.size > limit) entries.removeLast()
        try {
            if (lines >= 2 * limit || !Files.exists(file)) rewrite()
            else { Files.writeString(file, mapper.writeValueAsString(entry) + "\n", StandardOpenOption.APPEND); lines++ }
        } catch (e: IOException) {
            // The change itself already happened; failing the request now would only mislead.
            log.log(System.Logger.Level.WARNING, "The web change log cannot be written: ${e.message}", e)
        }
    }
    private fun rewrite() {
        val directory = Files.createDirectories(file.toAbsolutePath().parent)
        // Temporary files are readable by their owner only, and the moved file stays so.
        val temporary = Files.createTempFile(directory, ".audit-", ".tmp")
        try {
            Files.write(temporary, entries.reversed().map(mapper::writeValueAsString))
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING) }
            lines = entries.size
        } finally { Files.deleteIfExists(temporary) }
    }
    /** Reads only the named fields: a body may contain channel passwords. */
    private fun describe(request: RestRequest, route: String): String? {
        val body: JsonNode? = if (request.body.size > 65536) null else runCatching { mapper.readTree(request.body) }.getOrNull()
        val name = listOf("name", "expectedName").firstNotNullOfOrNull { body?.get(it)?.textValue() } ?: request.queryParameters["filename"]?.firstOrNull()
        val facts = request.pathParameters.map { (key, value) -> when (key) {
            "kind" -> if (route.startsWith("/api/web/groups/")) if (value == "server") "Servergruppe" else "Channelgruppe"
                else mapOf("channel" to "Channel", "server-group" to "Servergruppe", "channel-group" to "Channelgruppe")[value] ?: value
            "permissionId" -> "Recht $value"
            "databaseId" -> "Datenbank-ID $value"
            "channelId" -> "Channel $value"
            else -> if (value.toIntOrNull() != null) "ID $value" else value
        } } + listOf("databaseId" to "Datenbank-ID", "value" to "Wert", "maxBots" to "Limit").mapNotNull { (key, label) ->
            body?.get(key)?.takeIf(JsonNode::isIntegralNumber)?.let { "$label $it" }
        }
        val rest = facts.joinToString()
        return when { name == null -> rest.ifEmpty { null }; rest.isEmpty() -> name; else -> "$name ($rest)" }
    }
    override fun close() = scope.close()

    private companion object {
        val ACTIONS = mapOf(
            "POST /api/web/clients/{id}/poke" to "Client angestupst",
            "POST /api/web/clients/{id}/move" to "Client verschoben",
            "POST /api/web/clients/{id}/kick" to "Client gekickt",
            "POST /api/web/bans" to "Client gebannt",
            "DELETE /api/web/bans/{id}" to "Bann aufgehoben",
            "POST /api/web/channels" to "Channel erstellt",
            "PUT /api/web/channels/{id}" to "Channel geändert",
            "POST /api/web/channels/{id}/move" to "Channel einsortiert",
            "DELETE /api/web/channels/{id}" to "Channel gelöscht",
            "POST /api/web/groups/{kind}" to "Gruppe erstellt",
            "PUT /api/web/groups/{kind}/{id}" to "Gruppe umbenannt",
            "DELETE /api/web/groups/{kind}/{id}" to "Gruppe gelöscht",
            "PUT /api/web/permissions/{kind}/{id}/{permissionId}" to "Recht gesetzt",
            "DELETE /api/web/permissions/{kind}/{id}/{permissionId}" to "Recht entfernt",
            "POST /api/web/groups/{kind}/{id}/members" to "Gruppe zugewiesen",
            "DELETE /api/web/groups/server/{id}/members/{databaseId}" to "Gruppenzuweisung entfernt",
            "DELETE /api/web/groups/channel/{id}/members/{databaseId}/{channelId}" to "Gruppenzuweisung entfernt",
            "PUT /api/web/bot-permissions/people/permissions" to "Bot-Recht gesetzt",
            "DELETE /api/web/bot-permissions/people/permissions" to "Bot-Recht entfernt",
            "PUT /api/web/bot-permissions/people/groups" to "Bot-Gruppe zugewiesen",
            "DELETE /api/web/bot-permissions/people/groups" to "Bot-Gruppe entzogen",
            "POST /api/web/bot-permissions/groups" to "Bot-Gruppe erstellt",
            "DELETE /api/web/bot-permissions/groups" to "Bot-Gruppe gelöscht",
            "PUT /api/web/bot-permissions/groups/permissions" to "Bot-Recht gesetzt",
            "DELETE /api/web/bot-permissions/groups/permissions" to "Bot-Recht entfernt",
            "PUT /api/web/bot-permissions/groups/parents" to "Bot-Gruppe geändert",
            "DELETE /api/web/bot-permissions/groups/parents" to "Bot-Gruppe geändert",
            "PUT /api/web/bot-permissions/groups/server-group" to "Bot-Gruppe geändert",
            "POST /api/web/plugins/upload" to "Plugin hochgeladen",
            "POST /api/web/plugins/{id}/enable" to "Plugin aktiviert",
            "POST /api/web/plugins/{id}/disable" to "Plugin deaktiviert",
            "DELETE /api/web/plugins/{id}" to "Plugin gelöscht",
            "PUT /api/web/music/settings" to "Musik-Bot-Limit geändert",
            "PUT /api/auth/users/{id}" to "Web-Konto geändert",
            "DELETE /api/auth/users/{id}" to "Web-Konto gelöscht",
        )
    }
}
