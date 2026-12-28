package labs.cerberus.ts.pelican

import labs.cerberus.ts.plugin.PluginWebAccess
import labs.cerberus.ts.rest.*
import labs.cerberus.ts.service.RestRequest
import labs.cerberus.ts.service.RestResponse
import labs.cerberus.ts.service.StreamBody
import labs.cerberus.ts.web.WebAccounts
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.UUID
import java.util.concurrent.Semaphore

/** Every route starts by asking who is calling; everything that names a server goes through [server]. */
@RestController("")
class GameServerApi internal constructor(private val servers: GameServers) {
    private val transfers = Semaphore(8)

    private fun user(request: RestRequest): WebAccounts.User =
        request.webUser ?: throw RestException(403, "Gameserver lassen sich nur mit einem Web-Konto verwalten, nicht mit einem API-Token.")
    private fun administrator(request: RestRequest): WebAccounts.User = user(request).also { if (it.role != WebAccounts.Role.ADMIN) throw RestException(403, "Das dürfen nur Administratoren.") }
    /** The browser takes 401 for an expired session, so a key the panel refuses must not look like one. */
    private fun <T> panel(action: () -> T): T = try { action() } catch (e: PanelException) {
        throw RestException(when (e.status) { null, 401, 403 -> 502; in 400..499 -> e.status; else -> 502 }, e.message)
    }
    private fun <T> server(request: RestRequest, action: (Managed) -> T): T { val user = user(request); return panel { action(servers.require(user, request.pathParameters.getValue("id"))) } }

    // ---- Overview, creating, deleting

    data class Create(val template: String, val name: String, val variables: Map<String, String> = emptyMap())
    data class Delete(val expectedName: String)
    data class Assign(val account: String?)
    @RequestMapping(RequestMethod.GET, "/servers") fun list(request: RestRequest): Map<String, Any?> { val user = user(request); return panel { servers.overview(user) } }
    @RequestMapping(RequestMethod.POST, "/servers") fun create(@RequestBody body: Create, request: RestRequest): RestResponse {
        val user = user(request); request.audit("Gameserver erstellt", body.name)
        return panel { RestResponse(201, mapOf("id" to servers.create(user, body.template, body.name, body.variables).uuid)) }
    }
    @RequestMapping(RequestMethod.DELETE, "/servers/{id}") fun delete(@RequestBody body: Delete, request: RestRequest) = server(request) {
        request.audit("Gameserver gelöscht", body.expectedName); servers.delete(user(request), it.uuid!!, body.expectedName); Unit
    }
    @RequestMapping(RequestMethod.PUT, "/servers/{id}/owner") fun assign(@PathParam("id") id: String, @RequestBody body: Assign, request: RestRequest) {
        administrator(request)
        panel { servers.assign(id, body.account).let { (name, owner) -> request.audit("Gameserver zugewiesen", "$name an ${owner ?: "niemanden"}") } }
    }

    // ---- Operating

    data class Power(val signal: String)
    data class Command(val command: String)
    data class Change(val name: String? = null, val image: String? = null, val variables: Map<String, String> = emptyMap())
    @RequestMapping(RequestMethod.POST, "/servers/{id}/power") fun power(@RequestBody body: Power, request: RestRequest) = server(request) { servers.power(it.uuid!!, body.signal) }
    @RequestMapping(RequestMethod.GET, "/servers/{id}/console") fun console(@RequestParam("epoch", required = false, defaultValue = "0") epoch: Int,
        @RequestParam("after", required = false, defaultValue = "0") after: Long, request: RestRequest): Any = server(request) { servers.consoles.view(it.uuid!!, epoch, after) }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/command") fun command(@RequestBody body: Command, request: RestRequest) = server(request) { servers.command(it.uuid!!, body.command) }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/eula") fun eula(request: RestRequest) = server(request) { servers.acceptEula(it.uuid!!) }
    @RequestMapping(RequestMethod.GET, "/servers/{id}/settings") fun settings(request: RestRequest) = server(request) { servers.settings(user(request), it) }
    @RequestMapping(RequestMethod.PUT, "/servers/{id}/settings") fun change(@RequestBody body: Change, request: RestRequest) = server(request) { servers.change(user(request), it, body.name, body.image, body.variables) }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/reinstall") fun reinstall(request: RestRequest) = server(request) { request.audit("Gameserver neu installiert", servers.title(it)); servers.reinstall(it.uuid!!) }

    // ---- Files. Paths start at the server's own directory; the node enforces that as well.

    data class Folder(val directory: String, val name: String)
    data class Rename(val from: String, val to: String)
    data class Selection(val directory: String, val names: List<String>)
    data class Archive(val directory: String, val name: String)
    @RequestMapping(RequestMethod.GET, "/servers/{id}/files") fun files(@RequestParam("directory") directory: String, request: RestRequest) = server(request) { servers.panel().files(it.uuid!!, path(directory)) }
    @RequestMapping(RequestMethod.GET, "/servers/{id}/files/content") fun read(@RequestParam("file") file: String, request: RestRequest) = server(request) {
        // Saving a file that is not UTF-8 would destroy it, so it does not open in the first place.
        val content = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(servers.panel().read(it.uuid!!, target(file)))).toString() } catch (_: CharacterCodingException) { null }
        if (content == null || '\u0000' in content) throw RestException(415, "Das ist keine Textdatei. Lade sie herunter, um sie zu bearbeiten.")
        mapOf("content" to content)
    }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/files/folder") fun folder(@RequestBody body: Folder, request: RestRequest) = server(request) { servers.panel().folder(it.uuid!!, path(body.directory), entry(body.name)) }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/files/rename") fun rename(@RequestBody body: Rename, request: RestRequest) = server(request) {
        servers.panel().rename(it.uuid!!, target(body.from).drop(1), target(body.to).drop(1))
    }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/files/delete") fun remove(@RequestBody body: Selection, request: RestRequest) = server(request) { servers.panel().remove(it.uuid!!, path(body.directory), entries(body.names)) }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/files/compress") fun compress(@RequestBody body: Selection, request: RestRequest) = server(request) {
        mapOf("name" to servers.panel().compress(it.uuid!!, path(body.directory), entries(body.names)))
    }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/files/decompress") fun decompress(@RequestBody body: Archive, request: RestRequest) = server(request) { servers.panel().decompress(it.uuid!!, path(body.directory), entry(body.name)) }
    @RequestMapping(RequestMethod.GET, "/servers/{id}/files/download") fun download(@RequestParam("file") file: String, request: RestRequest) = server(request) {
        val path = target(file); attachment(path.substringAfterLast('/')) { servers.panel().download(it.uuid!!, path) }
    }
    internal fun streams(web: PluginWebAccess) {
        web.streamRoute("POST", "/servers/{id}/files/upload", MAXIMUM_UPLOAD) { request, body -> server(request) {
            val directory = path(parameter(request, "directory")); val name = entry(parameter(request, "name")); val length = request.headers.getValue("content-length").single().toLong()
            if (!transfers.tryAcquire()) throw RestException(503, "Gerade laufen zu viele Übertragungen. Versuche es gleich noch einmal.")
            try { servers.panel().upload(it.uuid!!, directory, name, length, body) } finally { transfers.release() }
            RestResponse(204, null)
        } }
        web.streamRoute("PUT", "/servers/{id}/files/content", MAXIMUM_EDIT) { request, body -> server(request) {
            servers.panel().write(it.uuid!!, target(parameter(request, "file")), body.readAllBytes()); RestResponse(204, null)
        } }
    }

    // ---- Backups

    data class Backup(val name: String = "")
    data class Restore(val name: String, val truncate: Boolean)
    data class RemoveBackup(val name: String)
    @RequestMapping(RequestMethod.GET, "/servers/{id}/backups") fun backups(request: RestRequest) = server(request) { servers.panel().backups(it.uuid!!) }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/backups") fun backup(@RequestBody body: Backup, request: RestRequest) = server(request) {
        if (body.name.length > 100 || body.name.any(Char::isISOControl)) throw RestException(400, "Name: höchstens 100 Zeichen.")
        servers.panel().backup(it.uuid!!, body.name.trim())
    }
    @RequestMapping(RequestMethod.DELETE, "/servers/{id}/backups/{backup}") fun removeBackup(@PathParam("backup") backup: UUID, @RequestBody body: RemoveBackup, request: RestRequest) = server(request) {
        request.audit("Backup gelöscht", "${body.name.take(100)} von ${servers.title(it)}"); servers.panel().removeBackup(it.uuid!!, backup.toString())
    }
    @RequestMapping(RequestMethod.POST, "/servers/{id}/backups/{backup}/restore") fun restore(@PathParam("backup") backup: UUID, @RequestBody body: Restore, request: RestRequest) = server(request) {
        request.audit("Backup wiederhergestellt", "${body.name.take(100)} auf ${servers.title(it)}"); servers.restore(it.uuid!!, backup.toString(), body.truncate)
    }
    @RequestMapping(RequestMethod.GET, "/servers/{id}/backups/{backup}/download") fun downloadBackup(@PathParam("backup") backup: UUID, request: RestRequest) = server(request) {
        attachment("${servers.title(it)}-backup-${backup.toString().take(8)}.tar.gz") { servers.panel().downloadBackup(it.uuid!!, backup.toString()) }
    }

    // ---- Administration

    data class Connect(val panelUrl: String, val applicationKey: String? = null, val clientKey: String? = null)
    data class ChosenVariable(val key: String, val value: String, val editable: Boolean)
    data class SaveTemplate(val name: String, val description: String = "", val egg: Int, val image: String, val memory: Int, val cpu: Int, val disk: Int, val backups: Int,
        val ports: List<String>, val tags: List<String> = emptyList(), val offered: Boolean = true, val variables: List<ChosenVariable> = emptyList())
    data class SaveGrant(val maxServers: Int, val maxMemory: Int)
    @RequestMapping(RequestMethod.GET, "/admin") fun administration(request: RestRequest): Map<String, Any?> { administrator(request); return servers.administration() }
    @RequestMapping(RequestMethod.PUT, "/admin/connection") fun connect(@RequestBody body: Connect, request: RestRequest): Map<String, Any?> {
        administrator(request); request.audit("Gameserver-Panel verbunden")
        return panel { servers.connect(body.panelUrl, body.applicationKey, body.clientKey) }.let { mapOf("panelUrl" to it.panelUrl, "owner" to it.ownerName) }
    }
    @RequestMapping(RequestMethod.GET, "/admin/eggs") fun eggs(request: RestRequest): List<Map<String, Any?>> { administrator(request); return panel { servers.panel().eggs() } }
    @RequestMapping(RequestMethod.GET, "/admin/eggs/{egg}") fun egg(@PathParam("egg") egg: Int, request: RestRequest): Map<String, Any?> { administrator(request); return panel { servers.panel().egg(egg) } }
    @RequestMapping(RequestMethod.POST, "/admin/templates") fun createTemplate(@RequestBody body: SaveTemplate, request: RestRequest): RestResponse {
        administrator(request); request.audit("Gameserver-Vorlage erstellt", body.name); return RestResponse(201, save(UUID.randomUUID().toString(), body))
    }
    @RequestMapping(RequestMethod.PUT, "/admin/templates/{template}") fun changeTemplate(@PathParam("template") template: String, @RequestBody body: SaveTemplate, request: RestRequest): Any {
        administrator(request); servers.template(template); request.audit("Gameserver-Vorlage geändert", body.name); return save(template, body)
    }
    private fun save(id: String, body: SaveTemplate): Any = panel { servers.save(Template(id, body.name, body.description.trim(), body.egg, "", body.image, body.memory, body.cpu, body.disk, body.backups,
        body.ports, body.tags, body.offered, body.variables.map { TemplateVariable(it.key, "", "", emptyList(), it.value, it.editable) })) }
    @RequestMapping(RequestMethod.DELETE, "/admin/templates/{template}") fun removeTemplate(@PathParam("template") template: String, request: RestRequest) {
        administrator(request); request.audit("Gameserver-Vorlage gelöscht", servers.removeTemplate(template))
    }
    @RequestMapping(RequestMethod.PUT, "/admin/accounts/{account}") fun grant(@PathParam("account") account: String, @RequestBody body: SaveGrant, request: RestRequest) {
        administrator(request)
        request.audit("Gameserver-Freischaltung geändert", "${servers.grant(account, Grant(body.maxServers, body.maxMemory))}: ${body.maxServers} Server, ${GameServers.gigabytes(body.maxMemory)} RAM")
    }
    @RequestMapping(RequestMethod.DELETE, "/admin/accounts/{account}") fun revoke(@PathParam("account") account: String, request: RestRequest) {
        administrator(request); request.audit("Gameserver-Freischaltung entzogen", servers.grant(account, null))
    }
    @RequestMapping(RequestMethod.DELETE, "/admin/entries/{key}") fun forget(@PathParam("key") key: String, request: RestRequest) { administrator(request); panel { servers.forget(key) } }

    // ---- Input

    private fun parameter(request: RestRequest, name: String) = request.queryParameters[name]?.singleOrNull() ?: throw RestException(400, "Angabe fehlt: $name")
    private fun attachment(name: String, open: () -> Download): RestResponse {
        if (!transfers.tryAcquire()) throw RestException(503, "Gerade laufen zu viele Übertragungen. Versuche es gleich noch einmal.")
        val download = try { open() } catch (e: Throwable) { transfers.release(); throw e }
        val body = object : java.io.FilterInputStream(download.input) {
            private val held = java.util.concurrent.atomic.AtomicBoolean(true)
            override fun close() { if (held.compareAndSet(true, false)) try { super.close() } finally { transfers.release() } }
        }
        // Always a download, never shown: a page from a game server must not run with the rights of this interface.
        return RestResponse(body = StreamBody(download.length, body), contentType = "application/octet-stream",
            headers = mapOf("Content-Disposition" to "attachment; filename*=UTF-8''${Panel.encode(name).replace("*", "%2A")}", "Content-Security-Policy" to "default-src 'none'; sandbox"))
    }

    internal companion object {
        const val MAXIMUM_UPLOAD = 8L * 1024 * 1024 * 1024
        const val MAXIMUM_EDIT = 4L * 1024 * 1024
        /** @return the path from the server's root, starting with a slash */
        fun path(value: String): String {
            val parts = value.split('/').filter(String::isNotEmpty)
            if (value.length > 4096 || parts.any { it == "." || it == ".." || it.any(Char::isISOControl) }) throw RestException(400, "Ungültiger Pfad.")
            return "/" + parts.joinToString("/")
        }
        private fun target(value: String) = path(value).also { if (it == "/") throw RestException(400, "Ungültiger Pfad.") }
        fun entry(value: String): String {
            if (value.isBlank() || value.length > 255 || '/' in value || value == "." || value == ".." || value.any(Char::isISOControl)) throw RestException(400, "Dieser Name ist nicht möglich.")
            return value
        }
        private fun entries(values: List<String>): List<String> { if (values.isEmpty() || values.size > 1000) throw RestException(400, "Bis zu 1000 Einträge auswählen."); return values.map(::entry) }
    }
}
