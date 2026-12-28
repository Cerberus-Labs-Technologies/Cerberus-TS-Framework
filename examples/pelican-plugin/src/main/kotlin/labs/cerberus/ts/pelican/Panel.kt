package labs.cerberus.ts.pelican

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration
import java.util.UUID

/** [status] is what the panel answered; null means no usable answer, so nobody knows whether the request took effect. */
internal class PanelException(val status: Int?, override val message: String) : RuntimeException(message) {
    /** The panel understood the request and declined it. */
    val refused get() = status in 400..499 && status != 408
}
internal data class ServerInfo(val uuid: String, val panelId: Int, val name: String, val address: String, val memory: Int, val cpu: Int, val disk: Int,
    val backups: Int, val eula: Boolean, val status: String?)
internal data class Usage(val state: String, val memory: Long, val cpu: Double, val disk: Long, val uptime: Long)
internal data class ConsoleTicket(val token: String, val socket: String)
internal class Download(val length: Long, val input: InputStream)

/**
 * Speaks to the panel with two keys and to the nodes with the signed addresses the panel hands out. The client key belongs to
 * a user without administrator rights and therefore reaches only the servers of this plugin; everything that works with it
 * uses it. Messages never contain the panel's address, because everyone who may use a server can see them.
 */
internal class Panel(url: String, private val applicationKey: String, private val clientKey: String, private val http: HttpClient) {
    private val mapper = jacksonObjectMapper()
    val origin = origin(url)
    private val requests = Duration.ofSeconds(30)

    // ---- Setup

    /** @return id and name of the panel user behind the client key */
    fun verify(): Pair<Int, String> {
        val account = step("Client-Schlüssel") { client("GET", "/account") }["attributes"]
        if (account.path("root_admin").asBoolean() || account.path("admin").asBoolean()) throw PanelException(422,
            "Client-Schlüssel: Der Panel-Benutzer „${account["username"].asText()}“ ist Administrator. Lege einen eigenen Benutzer ohne Rolle an, sonst könnte das Framework alle Server im Panel erreichen.")
        val found = step("Application-Schlüssel, Benutzer lesen") { application("GET", "/users?filter%5Buuid%5D=${encode(account["uuid"].asText())}") }
        val user = found.path("data").map { it["attributes"] }.firstOrNull { it["uuid"].asText() == account["uuid"].asText() }
            ?: throw PanelException(422, "Die beiden Schlüssel gehören nicht zum selben Panel.")
        step("Application-Schlüssel, Eggs lesen") { application("GET", "/eggs") }
        step("Application-Schlüssel, Server lesen") { application("GET", "/servers?per_page=1") }
        // An empty request is turned down either way: 422 says the key may create servers, 403 says it may not.
        step("Application-Schlüssel, Server schreiben") {
            try { application("POST", "/servers", emptyMap<String, Any>()) } catch (e: PanelException) { if (e.status != 422) throw e }
        }
        return user["id"].asInt() to user["username"].asText()
    }
    private fun <T> step(name: String, action: () -> T): T = try { action() } catch (e: PanelException) { throw PanelException(e.status, "$name: ${e.message}") }

    fun eggs(): List<Map<String, Any?>> = application("GET", "/eggs")["data"].map { it["attributes"] }
        .map { mapOf("id" to it["id"].asInt(), "name" to it["name"].asText(), "description" to it.path("description").asText("")) }
        .sortedBy { it["name"].toString().lowercase() }
    fun egg(id: Int): Map<String, Any?> {
        val egg = application("GET", "/eggs/$id?include=variables")["attributes"]
        return mapOf("id" to id, "name" to egg["name"].asText(), "description" to egg.path("description").asText(""), "images" to images(egg["docker_images"]),
            "variables" to egg.path("relationships").path("variables").path("data").map { it["attributes"] }.sortedBy { it.path("sort").asInt() }.map { mapOf(
                "key" to it["env_variable"].asText(), "name" to it["name"].asText(), "description" to it.path("description").asText(""),
                "value" to it.path("default_value").asText(""), "rules" to rules(it["rules"]),
                // The panel lets owners change a variable only when the egg says so.
                "editable" to (it.path("user_viewable").asBoolean() && it.path("user_editable").asBoolean())) })
    }

    // ---- Servers

    fun create(key: String, name: String, owner: Int, template: Template, environment: Map<String, String>, description: String): Pair<Int, String> {
        val created = application("POST", "/servers", mapOf("external_id" to key, "name" to name, "description" to description, "user" to owner,
            "egg" to template.egg, "docker_image" to template.image, "environment" to environment,
            "limits" to mapOf("memory" to template.memory, "swap" to 0, "disk" to template.disk, "io" to 500, "cpu" to template.cpu),
            "feature_limits" to mapOf("databases" to 0, "allocations" to 0, "backups" to template.backups),
            // Without a port range the panel would create a server that has no port at all.
            "deploy" to mapOf("tags" to template.tags, "dedicated_ip" to false, "port_range" to template.ports),
            "start_on_completion" to true), Duration.ofSeconds(120))["attributes"]
        return created["id"].asInt() to created["uuid"].asText()
    }
    /** @return id and uuid of the server created under this key, or null when there is none */
    fun find(key: String): Pair<Int, String>? = try {
        application("GET", "/servers/external/${encode(key)}")["attributes"].let { it["id"].asInt() to it["uuid"].asText() }
    } catch (e: PanelException) { if (e.status == 404) null else throw e }
    /** Deletes only what still carries our key and our owner. @return false when the panel does not know the server any more */
    fun delete(id: Int, uuid: String, key: String, owner: Int): Boolean {
        val current = try { application("GET", "/servers/$id")["attributes"] } catch (e: PanelException) { if (e.status == 404) return false; throw e }
        if (current["uuid"].asText() != uuid || current.path("external_id").asText("") != key || current["user"].asInt() != owner)
            throw PanelException(409, "Im Panel gehört dieser Server nicht mehr eindeutig zum Framework. Er lässt sich nur dort löschen.")
        application("DELETE", "/servers/$id", timeout = Duration.ofSeconds(120))
        return true
    }
    fun servers(): List<ServerInfo> {
        val result = mutableListOf<ServerInfo>()
        var page = 1
        do {
            val answer = client("GET", "?type=owner&per_page=100&page=$page")
            answer["data"].mapTo(result) { info(it["attributes"]) }
        } while (page++ < answer.path("meta").path("pagination").path("total_pages").asInt(1))
        return result
    }
    private fun info(server: JsonNode): ServerInfo {
        val allocation = server.path("relationships").path("allocations").path("data").map { it["attributes"] }.let { all -> all.firstOrNull { it.path("is_default").asBoolean() } ?: all.firstOrNull() }
        val ip = allocation?.path("ip")?.asText().orEmpty()
        val host = allocation?.path("ip_alias")?.asText("").orEmpty().ifEmpty { if (ip in setOf("", "0.0.0.0", "::")) server.path("sftp_details").path("ip").asText("") else ip }
        val limits = server["limits"]
        return ServerInfo(server["uuid"].asText(), server["internal_id"].asInt(), server["name"].asText(),
            allocation?.let { "${if (':' in host) "[$host]" else host}:${it["port"].asInt()}" }.orEmpty(), limits["memory"].asInt(), limits["cpu"].asInt(), limits["disk"].asInt(),
            server.path("feature_limits").path("backups").asInt(), server.path("egg_features").any { it.asText() == "eula" },
            when {
                server.path("is_suspended").asBoolean() -> "suspended"
                server.path("is_transferring").asBoolean() -> "transferring"
                !server.path("status").asText("").isNullOrEmpty() && !server.path("status").isNull -> server["status"].asText()
                server.path("is_node_under_maintenance").asBoolean() -> "maintenance"
                else -> null
            })
    }
    fun usage(uuid: String): Usage = client("GET", "/servers/$uuid/resources")["attributes"].let {
        val resources = it["resources"]
        Usage(it["current_state"].asText(), resources["memory_bytes"].asLong(), resources["cpu_absolute"].asDouble(), resources["disk_bytes"].asLong(), resources["uptime"].asLong())
    }
    fun power(uuid: String, signal: String) { client("POST", "/servers/$uuid/power", mapOf("signal" to signal)) }
    fun command(uuid: String, command: String) {
        try { client("POST", "/servers/$uuid/command", mapOf("command" to command)) }
        catch (e: PanelException) { if (e.status == 502) throw PanelException(409, "Der Server läuft nicht und nimmt keine Befehle an.") else throw e }
    }
    fun console(uuid: String): ConsoleTicket = client("GET", "/servers/$uuid/websocket")["data"].let { ConsoleTicket(it["token"].asText(), it["socket"].asText()) }
    fun rename(uuid: String, name: String) { client("POST", "/servers/$uuid/settings/rename", mapOf("name" to name)) }
    fun reinstall(id: Int) { application("POST", "/servers/$id/reinstall", emptyMap<String, Any>()) }
    fun reinstall(uuid: String) { client("POST", "/servers/$uuid/settings/reinstall", emptyMap<String, Any>()) }
    fun image(uuid: String, image: String) { client("PUT", "/servers/$uuid/settings/docker-image", mapOf("docker_image" to image)) }
    fun variable(uuid: String, key: String, value: String) { client("PUT", "/servers/$uuid/startup/variable", mapOf("key" to key, "value" to value)) }
    /** @return variables of the server and the images its egg offers */
    fun startup(uuid: String): Pair<List<TemplateVariable>, List<Map<String, String>>> {
        val startup = client("GET", "/servers/$uuid/startup")
        return startup["data"].map { it["attributes"] }.map { TemplateVariable(it["env_variable"].asText(), it["name"].asText(), it.path("description").asText(""),
            rules(it["rules"]), if (it.path("server_value").isNull) it.path("default_value").asText("") else it.path("server_value").asText(""), it.path("is_editable").asBoolean()) } to
            images(startup.path("meta").path("docker_images"))
    }
    fun currentImage(uuid: String): String = client("GET", "/servers/$uuid")["attributes"]["docker_image"].asText()

    // ---- Files

    fun files(uuid: String, directory: String): List<Map<String, Any?>> = client("GET", "/servers/$uuid/files/list?directory=${encode(directory)}")["data"].map { it["attributes"] }.map {
        mapOf("name" to it["name"].asText(), "file" to it["is_file"].asBoolean(), "size" to it["size"].asLong(), "type" to it["mimetype"].asText(), "modified" to it["modified_at"].asText())
    }
    fun read(uuid: String, file: String): ByteArray = request(clientKey, "GET", "/api/client/servers/$uuid/files/contents?file=${encode(file)}", BodyPublishers.noBody(), null, requests)
    fun write(uuid: String, file: String, content: ByteArray) {
        request(clientKey, "POST", "/api/client/servers/$uuid/files/write?file=${encode(file)}", BodyPublishers.ofByteArray(content), "text/plain", Duration.ofSeconds(60))
    }
    fun rename(uuid: String, from: String, to: String) { client("PUT", "/servers/$uuid/files/rename", mapOf("root" to "/", "files" to listOf(mapOf("from" to from, "to" to to)))) }
    fun folder(uuid: String, directory: String, name: String) { client("POST", "/servers/$uuid/files/create-folder", mapOf("root" to directory, "name" to name)) }
    fun remove(uuid: String, directory: String, names: List<String>) { client("POST", "/servers/$uuid/files/delete", mapOf("root" to directory, "files" to names)) }
    fun compress(uuid: String, directory: String, names: List<String>): String =
        client("POST", "/servers/$uuid/files/compress", mapOf("root" to directory, "files" to names), Duration.ofMinutes(10))["attributes"]["name"].asText()
    fun decompress(uuid: String, directory: String, name: String) {
        client("POST", "/servers/$uuid/files/decompress", mapOf("root" to directory, "file" to name), Duration.ofMinutes(10))
    }
    /** The panel decodes this one address twice, so a literal percent sign needs a second round of encoding. */
    fun download(uuid: String, file: String): Download = fetch(client("GET", "/servers/$uuid/files/download?file=${encode(file.replace("%", "%25"))}"))
    fun upload(uuid: String, directory: String, name: String, length: Long, input: InputStream) {
        val address = client("GET", "/servers/$uuid/files/upload")["attributes"]["url"].asText() + "&directory=" + encode(directory)
        val boundary = "cerberus-${UUID.randomUUID()}"
        val quoted = name.replace("\\", "\\\\").replace("\"", "\\\"")
        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\"$quoted\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray()
        val body = BodyPublishers.concat(BodyPublishers.ofByteArray(head), if (length == 0L) BodyPublishers.noBody() else BodyPublishers.fromPublisher(BodyPublishers.ofInputStream { input }, length),
            BodyPublishers.ofByteArray("\r\n--$boundary--\r\n".toByteArray()))
        val response = exchange("Der Server-Node", HttpRequest.newBuilder(URI(address)).timeout(Duration.ofHours(1)).header("Content-Type", "multipart/form-data; boundary=$boundary").POST(body).build()) { http.send(it, BodyHandlers.ofString()) }
        if (response.statusCode() !in 200..299) throw if ("larger than the maximum" in response.body())
            PanelException(413, "Die Datei ist größer, als der Server-Node erlaubt${Regex("(\\d+) MB").find(response.body())?.let { " (${it.groupValues[1]} MB)" }.orEmpty()}.")
            else PanelException(response.statusCode(), "Der Server-Node hat den Upload abgelehnt (HTTP ${response.statusCode()}). Vielleicht ist der Speicherplatz des Servers voll.")
    }

    // ---- Backups

    fun backups(uuid: String): List<Map<String, Any?>> = client("GET", "/servers/$uuid/backups?per_page=50")["data"].map { it["attributes"] }.map { mapOf(
        "id" to it["uuid"].asText(), "name" to it["name"].asText(), "size" to it["bytes"].asLong(), "createdAt" to it["created_at"].asText(),
        "state" to when { it.path("completed_at").isNull || it.path("completed_at").isMissingNode -> "running"; it["is_successful"].asBoolean() -> "done"; else -> "failed" },
        "locked" to it.path("is_locked").asBoolean())
    }.sortedByDescending { it["createdAt"].toString() }
    fun backup(uuid: String, name: String) {
        try { client("POST", "/servers/$uuid/backups", mapOf("name" to name)) }
        catch (e: PanelException) { if (e.status == 429) throw PanelException(429, "So kurz hintereinander erlaubt das Panel keine weiteren Backups. Versuche es in ein paar Minuten noch einmal.") else throw e }
    }
    fun removeBackup(uuid: String, backup: String) { client("DELETE", "/servers/$uuid/backups/$backup") }
    fun restore(uuid: String, backup: String, truncate: Boolean) { client("POST", "/servers/$uuid/backups/$backup/restore", mapOf("truncate" to truncate)) }
    fun downloadBackup(uuid: String, backup: String): Download = fetch(client("GET", "/servers/$uuid/backups/$backup/download"))

    // ---- HTTP

    /** The address is already signed, so it gets no key. */
    private fun fetch(answer: JsonNode): Download {
        val response = exchange("Der Server-Node", HttpRequest.newBuilder(URI(answer["attributes"]["url"].asText())).timeout(Duration.ofSeconds(60)).build()) { http.send(it, BodyHandlers.ofInputStream()) }
        val length = response.headers().firstValueAsLong("content-length")
        if (response.statusCode() != 200 || length.isEmpty) {
            response.body().close()
            throw PanelException(if (response.statusCode() == 404) 404 else 502, "Der Server-Node hat die Datei nicht herausgegeben (HTTP ${response.statusCode()}).")
        }
        return Download(length.asLong, response.body())
    }
    private fun application(method: String, path: String, body: Any? = null, timeout: Duration = requests) = json(applicationKey, method, "/api/application$path", body, timeout)
    private fun client(method: String, path: String, body: Any? = null, timeout: Duration = requests) = json(clientKey, method, "/api/client$path", body, timeout)
    private fun json(key: String, method: String, path: String, body: Any?, timeout: Duration): JsonNode {
        val bytes = request(key, method, path, body?.let { BodyPublishers.ofByteArray(mapper.writeValueAsBytes(it)) } ?: BodyPublishers.noBody(), body?.let { "application/json" }, timeout)
        return try { if (bytes.isEmpty()) mapper.nullNode() else mapper.readTree(bytes) }
        catch (_: IOException) { throw PanelException(null, "Unter der Panel-Adresse antwortet kein Pelican-Panel.") }
    }
    private fun request(key: String, method: String, path: String, body: HttpRequest.BodyPublisher, type: String?, timeout: Duration): ByteArray {
        val request = HttpRequest.newBuilder(URI("$origin$path")).timeout(timeout).header("Authorization", "Bearer $key").header("Accept", "application/json")
        type?.let { request.header("Content-Type", it) }
        val response = exchange("Das Panel", request.method(method, body).build()) { http.send(it, BodyHandlers.ofByteArray()) }
        if (response.statusCode() !in 200..299) throw refusal(response.statusCode(), response.body())
        return response.body()
    }
    private fun <T> exchange(target: String, request: HttpRequest, send: (HttpRequest) -> T): T = try { send(request) }
        catch (_: IOException) { throw PanelException(null, "$target ist gerade nicht erreichbar.") }
        catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw PanelException(null, "Die Anfrage wurde abgebrochen.") }
    private fun refusal(status: Int, body: ByteArray): PanelException {
        val errors = runCatching { mapper.readTree(body)?.path("errors")?.toList() }.getOrNull().orEmpty()
        val detail = errors.mapNotNull { it.path("detail").textValue()?.takeIf(String::isNotBlank) }.distinct().take(3).joinToString(" ")
        return PanelException(status, when (errors.firstOrNull()?.path("code")?.textValue()) {
            "NoViableNodeException" -> "Auf keiner Node ist genug Platz für diesen Server."
            "NoViableAllocationException" -> "Im Portbereich dieser Vorlage ist kein Port mehr frei."
            "TooManyBackupsException" -> "Das Backup-Limit dieses Servers ist erreicht. Lösche zuerst ein altes Backup."
            "BackupLockedException" -> "Dieses Backup ist im Panel gesperrt und lässt sich nicht löschen."
            "FileSizeTooLargeException" -> "Die Datei ist zu groß, um sie hier zu bearbeiten. Lade sie herunter."
            else -> when (status) {
                in 300..399 -> "Die Panel-Adresse leitet auf eine andere um. Trage die Adresse ein, die im Browser steht."
                401 -> "Das Panel kennt den hinterlegten Schlüssel nicht."
                403 -> "Dem hinterlegten Schlüssel fehlt im Panel ein Recht."
                404 -> "Im Panel nicht gefunden."
                409 -> "Der Server ist gerade nicht bereit: Er wird eingerichtet, ist gesperrt oder stellt ein Backup wieder her."
                429 -> "Das Panel bekommt gerade zu viele Anfragen. Versuche es in einer Minute noch einmal."
                in 400..499 -> detail.ifEmpty { "Das Panel hat die Anfrage abgelehnt (HTTP $status)." }
                else -> "Das Panel meldet einen Fehler (HTTP $status)."
            }
        })
    }
    /** Eggs list images as label → image; older ones as a plain list. */
    private fun images(node: JsonNode): List<Map<String, String>> = if (node.isObject) node.properties().map { (label, image) -> mapOf("label" to label, "image" to image.asText()) }
        else node.map { mapOf("label" to it.asText(), "image" to it.asText()) }
    private fun rules(node: JsonNode?): List<String> = when {
        node == null || node.isNull -> emptyList()
        node.isArray -> node.map { it.asText() }
        else -> node.asText().split('|').filter(String::isNotEmpty)
    }
    companion object {
        fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
        /** Keys only ever go to exactly this address. */
        fun origin(value: String): String {
            val uri = runCatching { URI(value.trim().trimEnd('/')) }.getOrNull()
            require(uri != null && uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrEmpty() && uri.userInfo == null &&
                uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null) { "Panel-Adresse ohne Pfad eingeben, zum Beispiel https://panel.example.org." }
            return "${uri.scheme.lowercase()}://${uri.rawAuthority.lowercase()}"
        }
    }
}
