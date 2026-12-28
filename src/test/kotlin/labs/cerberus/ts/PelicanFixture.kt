package labs.cerberus.ts

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.*
import java.io.*
import java.net.*
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.*
import java.util.concurrent.*

/**
 * A panel and its node in one: keeps servers, files and backups, checks keys, rights and owners the way Pelican does, and
 * speaks the node's console protocol. Everything runs on loopback with invented keys.
 */
class PelicanFixture @JvmOverloads constructor(private val startMillis: Long = 60, private val installMillis: Long = 0) : AutoCloseable {
    class Account(val id: Int, val uuid: String, val name: String, val admin: Boolean, val key: String)
    class Backup(val uuid: String, val name: String, val files: Map<String, ByteArray?>, var locked: Boolean, val createdAt: String, var completedAt: String?)
    class Server(val id: Int, val uuid: String, val externalId: String?, val owner: Int, var name: String, val egg: Int, var image: String, val environment: MutableMap<String, String>,
        val memory: Int, val cpu: Int, val disk: Int, val backupLimit: Int, val port: Int?) {
        /** Directories have no content. */
        val files = ConcurrentSkipListMap<String, Optional<ByteArray>>()
        val backups = CopyOnWriteArrayList<Backup>()
        @Volatile var status: String? = null
        @Volatile var state = "offline"
        @Volatile var since = System.currentTimeMillis()
        val log = CopyOnWriteArrayList<String>()
        val commands = CopyOnWriteArrayList<String>()
    }
    private val mapper = jacksonObjectMapper()
    /** Platform threads: the real panel is another computer and does not compete with the framework for the carriers of virtual ones. */
    private val workers = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "pelican-fixture").apply { isDaemon = true } }
    val technical = Account(7, UUID.randomUUID().toString(), "cerberus-ts", false, "pacc_technical0000")
    val owner = Account(1, UUID.randomUUID().toString(), "betreiber", true, "pacc_owner00000000")
    val stranger = Account(8, UUID.randomUUID().toString(), "fremd", false, "pacc_stranger00000")
    private val accounts = listOf(technical, owner, stranger)
    val applicationKey = "papp_application00"
    /** Rights of the application key; removing one makes the panel answer 403. */
    val rights: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(listOf("users", "eggs", "servers", "servers+")) }
    val servers = ConcurrentSkipListMap<Int, Server>()
    /** Every request as "METHOD path key", so that tests can see what the plugin sent and with which key. */
    val requests = CopyOnWriteArrayList<String>()
    val created = CopyOnWriteArrayList<JsonNode>()
    /** What happens to the next requests to create a server: "", "refuse", "lost answer", "lost request" or "silent". */
    @Volatile var creating = ""
    @Volatile var down = false
    /** While this is set, the panel takes requests but answers none of them. */
    @Volatile var held: java.util.concurrent.CountDownLatch? = null
    @Volatile var backupsFinish = true
    @Volatile var uploadLimit = 256L * 1024 * 1024
    @Volatile var freePorts = 100
    private val tickets = ConcurrentHashMap<String, String>()
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val sockets = ConcurrentHashMap<Socket, String>()
    val origins = CopyOnWriteArrayList<String>()
    val consoleTickets = java.util.concurrent.atomic.AtomicInteger()
    /** What consoles asked their node for, as "server event", once it has been answered. */
    val asked = CopyOnWriteArrayList<String>()

    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = workers
        createContext("/") { exchange -> exchange.use { runCatching { handle(it) }.onFailure { error -> if (error !is IOException) error.printStackTrace() } } }
        start()
    }
    private val node = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val url = "http://127.0.0.1:${http.address.port}"
    init { workers.execute { while (!node.isClosed) try { node.accept().let { socket -> workers.execute { console(socket) } } } catch (_: IOException) {} } }

    /** Everything a person would copy out of the panel. */
    fun access() = mapOf("url" to url, "applicationKey" to applicationKey, "clientKey" to technical.key, "adminKey" to owner.key)
    /** Lets a browser check play the part of the panel's operator. */
    private fun operate(path: String, query: Map<String, String>): Any {
        when (path.removePrefix("/fixture/")) {
            "down" -> down = true
            "up" -> down = false
            "add" -> add(query.getValue("name"))
            "remove" -> servers.values.removeIf { it.name == query["name"] }
            "status" -> servers.values.first { it.name == query["name"] }.status = query["status"]?.ifEmpty { null }
            "print" -> print(servers.values.first { it.name == query["name"] }, query.getValue("line"))
        }
        return servers.values.map { server -> mapOf("name" to server.name, "state" to server.state, "commands" to server.commands, "environment" to server.environment,
            "files" to server.files.mapValues { (_, data) -> data.orElse(null)?.let { String(it.copyOf(minOf(it.size, 2000))) } }, "backups" to server.backups.map(Backup::name)) }
    }

    // ---- Eggs

    private fun variable(key: String, name: String, description: String, value: String, rules: List<String>, viewable: Boolean = true, editable: Boolean = true) = mapOf(
        "env_variable" to key, "name" to name, "description" to description, "default_value" to value, "rules" to rules, "user_viewable" to viewable, "user_editable" to editable)
    private class Egg(val id: Int, val name: String, val description: String, val images: Map<String, String>, val features: List<String>, val variables: List<Map<String, Any>>)
    private val eggs = listOf(
        Egg(1, "Paper", "Minecraft-Server mit Plugins.", linkedMapOf("Java 21" to "ghcr.io/example/java:21", "Java 17" to "ghcr.io/example/java:17"), listOf("eula"), listOf(
            variable("MINECRAFT_VERSION", "Minecraft-Version", "Zum Beispiel 1.21.4 oder latest.", "latest", listOf("required", "string", "max:20")),
            variable("MAX_PLAYERS", "Spielerlimit", "So viele Personen dürfen gleichzeitig spielen.", "20", listOf("required", "integer", "min:1", "max:100")),
            variable("GAMEMODE", "Spielmodus", "", "survival", listOf("required", "string", "in:survival,creative,adventure")),
            variable("ONLINE_MODE", "Nur gekaufte Accounts", "", "1", listOf("required", "boolean")),
            variable("BUILD_NUMBER", "Build", "Von der Vorlage bestimmt.", "latest", listOf("required", "string"), editable = false),
            variable("DL_PATH", "Download-Pfad", "", "", listOf("nullable", "string"), viewable = false, editable = false))),
        Egg(2, "Terraria", "tShock-Server für Terraria.", mapOf("Mono" to "ghcr.io/example/mono:latest"), emptyList(), listOf(
            variable("WORLD_NAME", "Weltname", "", "Welt", listOf("required", "string", "max:40")))))

    // ---- Panel

    private class Refusal(val status: Int, val code: String, val detail: String) : RuntimeException()
    private fun refuse(status: Int, code: String, detail: String): Nothing = throw Refusal(status, code, detail)
    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.rawPath; val query = exchange.requestURI.rawQuery.orEmpty().split('&').filter(String::isNotEmpty)
            .associate { URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('=', ""), Charsets.UTF_8) }
        val key = exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ").orEmpty()
        requests += "${exchange.requestMethod} ${exchange.requestURI} $key".trim()
        if (path.startsWith("/fixture/")) { answer(exchange, 200, mapper.writeValueAsBytes(operate(path, query)), "application/json"); return }
        held?.await()
        if (down) { answer(exchange, 503, "<html>Service Unavailable</html>".toByteArray(), "text/html"); return }
        if (path.startsWith("/node/")) { nodeRequest(exchange, path, query); return }
        val raw = exchange.requestBody.readAllBytes()
        fun body(): JsonNode = if (raw.isEmpty()) mapper.createObjectNode() else mapper.readTree(raw)
        try {
            val parts = path.trim('/').split('/')
            val result = when {
                path.startsWith("/api/application/") -> { if (key != applicationKey) refuse(401, "AuthenticationException", "Unauthenticated."); application(exchange, parts.drop(2), query, ::body) }
                path.startsWith("/api/client") -> client(accounts.firstOrNull { it.key == key } ?: refuse(401, "AuthenticationException", "Unauthenticated."), exchange.requestMethod, parts.drop(2), query, raw, ::body)
                else -> refuse(404, "NotFoundHttpException", "The requested resource does not exist on this server.")
            }
            when (result) { Unit -> answer(exchange, 204, null, null); is ByteArray -> answer(exchange, 200, result, "text/plain"); else -> answer(exchange, if (path.endsWith("/servers") && exchange.requestMethod == "POST") 201 else 200, mapper.writeValueAsBytes(result), "application/json") }
        } catch (e: Refusal) {
            answer(exchange, e.status, mapper.writeValueAsBytes(mapOf("errors" to listOf(mapOf("code" to e.code, "status" to "${e.status}", "detail" to e.detail)))), "application/json")
        }
    }
    private fun answer(exchange: HttpExchange, status: Int, body: ByteArray?, type: String?) {
        type?.let { exchange.responseHeaders.set("Content-Type", it) }
        exchange.sendResponseHeaders(status, body?.size?.toLong()?.takeIf { it > 0 } ?: -1)
        body?.takeIf { it.isNotEmpty() }?.let(exchange.responseBody::write)
    }
    private fun right(name: String) { if (name !in rights) refuse(403, "AccessDeniedHttpException", "This action is unauthorized.") }
    private fun item(attributes: Map<String, Any?>) = mapOf("object" to "item", "attributes" to attributes)
    private fun list(values: List<Map<String, Any?>>) = mapOf("object" to "list", "data" to values.map(::item))
    private fun application(exchange: HttpExchange, path: List<String>, query: Map<String, String>, body: () -> JsonNode): Any {
        val method = exchange.requestMethod
        return when {
            path[0] == "users" -> { right("users"); list(accounts.filter { it.uuid == query["filter[uuid]"] }.map { mapOf("id" to it.id, "uuid" to it.uuid, "username" to it.name) }) }
            path == listOf("eggs") -> { right("eggs"); list(eggs.map { egg(it, false) }) }
            path[0] == "eggs" -> { right("eggs"); item(egg(eggs.firstOrNull { "${it.id}" == path[1] } ?: refuse(404, "NotFoundHttpException", ""), true)) }
            path == listOf("servers") && method == "POST" -> { right("servers+"); create(body()) }
            path == listOf("servers") -> { right("servers"); list(servers.values.map(::administrated)) }
            path[1] == "external" -> { right("servers"); item(administrated(servers.values.firstOrNull { it.externalId == path[2] } ?: refuse(404, "NotFoundHttpException", ""))) }
            else -> {
                val server = servers[path[1].toInt()] ?: refuse(404, "NotFoundHttpException", "")
                if (path.getOrNull(2) == "reinstall") { right("servers+"); stop(server); server.status = null; install(server, false); Unit }
                else if (method == "DELETE") { right("servers+"); servers -= server.id; drop(server.uuid); Unit } else { right("servers"); item(administrated(server)) }
            }
        }
    }
    private fun egg(egg: Egg, variables: Boolean) = mapOf("id" to egg.id, "name" to egg.name, "description" to egg.description, "docker_images" to egg.images) +
        if (variables) mapOf("relationships" to mapOf("variables" to list(egg.variables))) else emptyMap()
    private fun administrated(server: Server) = mapOf("id" to server.id, "external_id" to server.externalId, "uuid" to server.uuid, "name" to server.name, "user" to server.owner, "status" to server.status)
    private fun create(body: JsonNode): Any {
        if (body.isEmpty) refuse(422, "ValidationException", "The name field is required.")
        created.add(body)
        if (creating == "lost request") refuse(502, "HttpException", "Bad Gateway")
        if (creating == "refuse") refuse(400, "NoViableNodeException", "No nodes satisfying the requirements specified for automatic deployment could be found.")
        if (servers.values.any { it.externalId == body["external_id"].asText() }) refuse(422, "ValidationException", "The external id has already been taken.")
        val egg = eggs.first { it.id == body["egg"].asInt() }
        egg.variables.forEach { check(body["environment"].has(it["env_variable"].toString())) { "Variable fehlt: ${it["env_variable"]}" } }
        val range = body["deploy"]["port_range"].map { it.asText() }
        if (range.isNotEmpty() && freePorts-- <= 0) refuse(400, "NoViableAllocationException", "No allocations satisfying the requirements for automatic deployment were found.")
        val server = add(body["name"].asText(), body["user"].asInt(), body["external_id"].asText(), egg.id, body["docker_image"].asText(),
            body["environment"].properties().associate { it.key to it.value.asText() }, body["limits"]["memory"].asInt(), body["limits"]["cpu"].asInt(), body["limits"]["disk"].asInt(),
            body["feature_limits"]["backups"].asInt(), range.firstOrNull()?.substringBefore('-')?.toInt()?.plus(servers.size), body["start_on_completion"].asBoolean())
        if (creating == "lost answer") refuse(502, "HttpException", "Bad Gateway")
        if (creating == "silent") { rights -= "servers"; refuse(502, "HttpException", "Bad Gateway") }
        return item(administrated(server))
    }
    @JvmOverloads fun add(name: String, owner: Int = technical.id, externalId: String? = null, egg: Int = 1, image: String = "ghcr.io/example/java:21", environment: Map<String, String> = emptyMap(),
        memory: Int = 2048, cpu: Int = 200, disk: Int = 10240, backups: Int = 2, port: Int? = 25565, start: Boolean = false): Server {
        val id = (servers.keys.maxOrNull() ?: 40) + 1
        val server = Server(id, UUID.randomUUID().toString(), externalId, owner, name, egg, image,
            (eggs.first { it.id == egg }.variables.associate { it["env_variable"].toString() to it["default_value"].toString() } + environment).toMutableMap(), memory, cpu, disk, backups, port)
        server.files["/plugins"] = Optional.empty(); server.files["/server.properties"] = Optional.of("motd=Willkommen\nmax-players=20\n".toByteArray())
        servers[id] = server
        install(server, start)
        return server
    }
    private fun install(server: Server, start: Boolean) {
        if (installMillis <= 0) { if (start) power(server, "start"); return }
        server.status = "installing"
        later(installMillis) { server.status = null; if (start) power(server, "start") }
    }
    private fun finish(backup: Backup) { if (backupsFinish) backup.completedAt = OffsetDateTime.now().toString() else later(startMillis) { finish(backup) } }
    private fun later(millis: Long, action: () -> Unit) { try { timer.schedule({ runCatching(action) }, millis, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) {} }

    private fun client(account: Account, method: String, path: List<String>, query: Map<String, String>, raw: ByteArray, body: () -> JsonNode): Any {
        if (path.firstOrNull() == "account") return mapOf("object" to "user", "attributes" to mapOf("uuid" to account.uuid, "username" to account.name, "root_admin" to account.admin))
        if (path.isEmpty()) {
            val own = servers.values.filter { it.owner == account.id }; val size = query["per_page"]?.toInt() ?: 50; val page = query["page"]?.toInt() ?: 1
            return list(own.drop((page - 1) * size).take(size).map(::visible)) + mapOf("meta" to mapOf("pagination" to mapOf("total_pages" to maxOf(1, (own.size + size - 1) / size))))
        }
        val server = servers.values.firstOrNull { it.uuid == path[1] && (it.owner == account.id || account.admin) } ?: refuse(404, "NotFoundHttpException", "The requested resource does not exist on this server.")
        val action = path.drop(2).joinToString("/")
        if (server.status != null && action !in setOf("", "resources")) refuse(409, "ServerStateConflictException", "This server has not yet completed its installation process, please try again later.")
        return when ("$method $action") {
            "GET " -> item(visible(server))
            "GET resources" -> item(mapOf("current_state" to server.state, "is_suspended" to false, "resources" to usage(server) + mapOf("network_rx_bytes" to 0)))
            "POST power" -> power(server, body()["signal"].asText())
            "POST command" -> { if (server.state == "offline") refuse(502, "HttpException", "Server must be online in order to send commands."); command(server, body()["command"].asText()) }
            "GET websocket" -> { consoleTickets.incrementAndGet(); val token = UUID.randomUUID().toString(); tickets[token] = server.uuid; mapOf("data" to mapOf("token" to token, "socket" to "ws://127.0.0.1:${node.localPort}/api/servers/${server.uuid}/ws")) }
            "GET startup" -> list(egg(server).variables.filter { it["user_viewable"] == true }.map { it - "user_viewable" - "user_editable" + mapOf("server_value" to server.environment[it["env_variable"]], "is_editable" to it["user_editable"]) }) +
                mapOf("meta" to mapOf("startup_command" to "java -jar server.jar", "docker_images" to egg(server).images))
            "PUT startup/variable" -> change(server, body()["key"].asText(), body()["value"].asText())
            "POST settings/rename" -> { server.name = body()["name"].asText(); Unit }
            "POST settings/reinstall" -> { stop(server); install(server, false); Unit }
            "PUT settings/docker-image" -> { val image = body()["docker_image"].asText(); if (image !in egg(server).images.values) refuse(422, "ValidationException", "The selected docker image is invalid."); server.image = image; Unit }
            "GET files/list" -> list(children(server, query["directory"] ?: "/"))
            "GET files/contents" -> content(server, query.getValue("file")).also { if (it.size > 4 * 1024 * 1024) refuse(400, "FileSizeTooLargeException", "") }
            "POST files/write" -> { put(server, query.getValue("file"), raw); Unit }
            "POST files/create-folder" -> { server.files[join(body()["root"].asText(), body()["name"].asText())] = Optional.empty(); Unit }
            "PUT files/rename" -> body().let { change -> change["files"].forEach { move(server, join(change["root"].asText(), it["from"].asText()), join(change["root"].asText(), it["to"].asText())) } }
            "POST files/delete" -> body().let { selected -> selected["files"].forEach { name -> val gone = join(selected["root"].asText(), name.asText()); server.files.keys.removeIf { it == gone || it.startsWith("$gone/") } } }
            "POST files/compress" -> { val name = "archive-2026-12-28.tar.gz"; put(server, join(body()["root"].asText(), name), ByteArray(300) { 1 }); item(mapOf("name" to name)) }
            "POST files/decompress" -> { val folder = join(body()["root"].asText(), "entpackt"); put(server, "$folder/inhalt.txt", "ausgepackt".toByteArray()); Unit }
            // The panel decodes the address and then this parameter once more.
            "GET files/download" -> signed("download/file", content(server, URLDecoder.decode(query.getValue("file").replace("+", "%2B"), Charsets.UTF_8)))
            "GET files/upload" -> { val token = UUID.randomUUID().toString(); tickets[token] = server.uuid; item(mapOf("url" to "$url/node/upload/file?token=$token")) }
            "GET backups" -> list(server.backups.map(::described))
            "POST backups" -> {
                if (server.backups.size >= server.backupLimit) refuse(400, "TooManyBackupsException", "Cannot create a new backup, this server has reached its limit of ${server.backupLimit} backups.")
                val backup = Backup(UUID.randomUUID().toString(), body()["name"].asText().ifEmpty { "Backup vom 28.12.2026" }, server.files.mapValues { it.value.orElse(null) }, false, OffsetDateTime.now().withNano(0).toString(), null)
                server.backups += backup; later(startMillis) { finish(backup) }; item(described(backup))
            }
            else -> {
                val backup = server.backups.firstOrNull { path[2] == "backups" && it.uuid == path[3] } ?: refuse(404, "NotFoundHttpException", "")
                when ("$method ${path.drop(4).joinToString("/")}") {
                    "DELETE " -> { if (backup.locked) refuse(400, "BackupLockedException", "Cannot delete a backup that is marked as locked."); server.backups -= backup; Unit }
                    "GET download" -> signed("download/backup", ByteArray(5000) { 7 })
                    "POST restore" -> { if (body()["truncate"].asBoolean()) server.files.clear(); backup.files.forEach { (name, data) -> server.files[name] = Optional.ofNullable(data) }; Unit }
                    else -> refuse(404, "NotFoundHttpException", "")
                }
            }
        }
    }
    private fun egg(server: Server) = eggs.first { it.id == server.egg }
    private fun visible(server: Server) = mapOf("server_owner" to true, "identifier" to server.uuid.take(8), "internal_id" to server.id, "uuid" to server.uuid, "name" to server.name, "node" to "Node 1",
        "is_node_under_maintenance" to false, "sftp_details" to mapOf("ip" to "spiele.example.org", "alias" to null, "port" to 2022), "limits" to mapOf("memory" to server.memory, "cpu" to server.cpu, "disk" to server.disk),
        "docker_image" to server.image, "egg_features" to egg(server).features.ifEmpty { null }, "feature_limits" to mapOf("databases" to 0, "allocations" to 0, "backups" to server.backupLimit), "status" to server.status,
        "is_suspended" to (server.status == "suspended"), "is_installing" to (server.status == "installing"), "is_transferring" to false,
        "relationships" to mapOf("allocations" to list(listOfNotNull(server.port).map { mapOf("id" to it, "ip" to "0.0.0.0", "ip_alias" to null, "port" to it, "is_default" to true) })))
    private fun usage(server: Server): Map<String, Any> = if (server.state == "offline") mapOf("memory_bytes" to 0, "cpu_absolute" to 0, "disk_bytes" to 734003200L, "uptime" to 0)
        else mapOf("memory_bytes" to server.memory * 1024L * 1024 * 5 / 8, "cpu_absolute" to 37.512, "disk_bytes" to 734003200L, "uptime" to System.currentTimeMillis() - server.since)
    private fun described(backup: Backup) = mapOf("uuid" to backup.uuid, "is_successful" to (backup.completedAt != null), "is_locked" to backup.locked, "name" to backup.name, "bytes" to 5000,
        "created_at" to backup.createdAt, "completed_at" to backup.completedAt)
    private fun change(server: Server, key: String, value: String) {
        val variable = egg(server).variables.firstOrNull { it["env_variable"] == key } ?: refuse(400, "BadRequestHttpException", "The environment variable you are trying to edit does not exist.")
        if (variable["user_editable"] != true) refuse(400, "BadRequestHttpException", "The environment variable you are trying to edit is read-only.")
        val rules = variable["rules"].toString()
        if ("integer" in rules && value.toIntOrNull()?.let { it in 1..100 } != true) refuse(422, "ValidationException", "The value must be an integer between 1 and 100.")
        server.environment[key] = value
    }

    // ---- Files

    private fun join(root: String, name: String) = "/" + "$root/$name".split('/').filter(String::isNotEmpty).joinToString("/")
    private fun put(server: Server, path: String, data: ByteArray) {
        val full = join("/", path); var parent = full.substringBeforeLast('/')
        while (parent.isNotEmpty()) { server.files.putIfAbsent(parent, Optional.empty()); parent = parent.substringBeforeLast('/') }
        server.files[full] = Optional.of(data)
    }
    private fun content(server: Server, path: String): ByteArray = server.files[join("/", path)]?.orElse(null) ?: refuse(404, "NotFoundHttpException", "The requested file does not exist.")
    private fun children(server: Server, directory: String): List<Map<String, Any?>> {
        val root = join("/", directory).trimEnd('/')
        if (root.isNotEmpty() && server.files[root]?.isPresent != false) refuse(404, "NotFoundHttpException", "")
        return server.files.entries.filter { it.key.substringBeforeLast('/') == root }.map { (path, data) -> mapOf("name" to path.substringAfterLast('/'), "size" to if (data.isPresent) data.get().size else 4096,
            "is_file" to data.isPresent, "is_symlink" to false, "mimetype" to if (!data.isPresent) "inode/directory" else if (path.endsWith(".gz")) "application/gzip" else if (path.endsWith(".jar")) "application/jar" else "text/plain; charset=utf-8",
            "modified_at" to "2026-12-28T18:30:00+00:00") }
    }
    private fun move(server: Server, from: String, to: String) {
        if (server.files.containsKey(to)) refuse(422, "DaemonConnectionException", "Cannot move or rename file, destination already exists.")
        server.files.entries.filter { it.key == from || it.key.startsWith("$from/") }.ifEmpty { refuse(404, "NotFoundHttpException", "") }.map { it.key to it.value }
            .forEach { (path, data) -> server.files -= path; server.files[to + path.removePrefix(from)] = data }
    }

    // ---- Node: signed downloads and uploads

    private fun signed(path: String, data: ByteArray): Any { val token = UUID.randomUUID().toString(); files[token] = data; return item(mapOf("url" to "$url/node/$path?token=$token")) }
    private fun nodeRequest(exchange: HttpExchange, path: String, query: Map<String, String>) {
        if (path.startsWith("/node/download/")) { val data = files.remove(query["token"]); answer(exchange, if (data == null) 404 else 200, data, "application/octet-stream"); return }
        val server = servers.values.firstOrNull { it.uuid == tickets.remove(query["token"]) }
        val raw = exchange.requestBody.readAllBytes()
        if (server == null) { answer(exchange, 403, null, null); return }
        val boundary = exchange.requestHeaders.getFirst("Content-Type").substringAfter("boundary="); val text = String(raw, Charsets.ISO_8859_1)
        val head = text.substringBefore("\r\n\r\n")
        val data = text.substring(head.length + 4, text.lastIndexOf("\r\n--$boundary--")).toByteArray(Charsets.ISO_8859_1)
        check("name=\"files\"" in head && head.startsWith("--$boundary\r\n"))
        if (data.size > uploadLimit) { answer(exchange, 400, """{"error":"File ${"x"} is larger than the maximum file upload size of ${uploadLimit / 1024 / 1024} MB."}""".toByteArray(), "application/json"); return }
        val name = Regex("filename=\"((?:\\\\.|[^\"])*)\"").find(head)!!.groupValues[1].replace(Regex("\\\\(.)"), "$1")
        put(server, join(query["directory"] ?: "/", String(name.toByteArray(Charsets.ISO_8859_1))), data)
        answer(exchange, 200, null, null)
    }

    // ---- Node: console

    fun power(server: Server, signal: String) {
        when (signal) {
            "start" -> start(server)
            "restart" -> { stop(server); start(server) }
            else -> stop(server)
        }
    }
    private fun start(server: Server) {
        if (server.state != "offline") return
        server.log.clear(); server.since = System.currentTimeMillis(); state(server, "starting")
        print(server, "\u001B[33m\u001B[1mcontainer@pelican~ \u001B[0mjava -Xmx${server.memory}M -jar server.jar")
        later(startMillis) {
            if (server.state != "starting") return@later
            val agreed = "eula" !in egg(server).features || server.files["/eula.txt"]?.orElse(null)?.let { "eula=true" in String(it) } == true
            if (!agreed) {
                print(server, "[18:30:02 INFO]: You need to agree to the EULA in order to run the server. Go to eula.txt for more info."); state(server, "offline")
            } else {
                print(server, "[18:30:02 INFO]: Starting minecraft server version ${server.environment["MINECRAFT_VERSION"] ?: "1"}")
                print(server, "[18:30:04 INFO]: Preparing level \"world\""); print(server, "[18:30:09 INFO]: \u001B[32mDone (7.214s)!\u001B[0m For help, type \"help\""); state(server, "running")
            }
        }
    }
    private fun stop(server: Server) { if (server.state == "offline") return; print(server, "[18:41:12 INFO]: Stopping the server"); state(server, "offline") }
    private fun command(server: Server, command: String) { server.commands += command; print(server, "[18:32:40 INFO]: $command") }
    private fun state(server: Server, state: String) { server.state = state; broadcast(server.uuid, "status", state); broadcast(server.uuid, "stats", statistics(server)) }
    fun print(server: Server, line: String) { server.log += line; broadcast(server.uuid, "console output", line) }
    private fun statistics(server: Server) = mapper.writeValueAsString(usage(server) + mapOf("state" to server.state))
    /** Ends every console connection, like a node that restarts. */
    fun drop(uuid: String) { sockets.filterValues { it == uuid }.keys.forEach { runCatching { it.close() } } }
    fun expire(uuid: String) = broadcast(uuid, "token expiring")
    fun watchers(uuid: String) = sockets.values.count { it == uuid }
    private fun broadcast(uuid: String, event: String, vararg arguments: String) { sockets.filterValues { it == uuid }.keys.forEach { runCatching { frame(it, event, *arguments) } } }
    private fun frame(socket: Socket, event: String, vararg arguments: String) {
        val data = mapper.writeValueAsBytes(mapOf("event" to event, "args" to arguments.toList().ifEmpty { null })); val output = ByteArrayOutputStream()
        output.write(0x81); if (data.size < 126) output.write(data.size) else { output.write(126); output.write(data.size shr 8); output.write(data.size and 255) }
        output.write(data); synchronized(socket) { socket.getOutputStream().write(output.toByteArray()); socket.getOutputStream().flush() }
    }
    private fun console(socket: Socket) {
        socket.use {
            try {
                val input = DataInputStream(BufferedInputStream(socket.getInputStream())); val headers = mutableMapOf<String, String>(); var first: String? = null
                while (true) { @Suppress("DEPRECATION") val line = input.readLine() ?: return; if (line.isEmpty()) break; if (first == null) first = line else headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim() }
                val origin = headers["origin"].orEmpty(); origins += origin
                if (origin != url) { socket.getOutputStream().write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
                val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
                socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                val uuid = first!!.split(' ')[1].split('/')[3]; val server = servers.values.first { it.uuid == uuid }
                while (true) {
                    val kind = input.readUnsignedByte() and 15; var size = input.readUnsignedByte() and 127
                    if (size == 126) size = input.readUnsignedShort()
                    val mask = ByteArray(4).also(input::readFully); val data = ByteArray(size).also(input::readFully); data.indices.forEach { data[it] = (data[it].toInt() xor mask[it % 4].toInt()).toByte() }
                    if (kind == 8) return
                    if (kind == 9) { synchronized(socket) { socket.getOutputStream().write(byteArrayOf(0x8A.toByte(), 0)) }; continue }
                    if (kind != 1) continue
                    val message = mapper.readTree(data)
                    when (message["event"].asText()) {
                        "auth" -> if (tickets.remove(message["args"][0].asText()) == uuid) { sockets[socket] = uuid; frame(socket, "auth success"); frame(socket, "status", server.state) } else frame(socket, "jwt error", "jwt: token invalid")
                        "send logs" -> server.log.forEach { frame(socket, "console output", it) }
                        "send stats" -> frame(socket, "stats", statistics(server))
                    }
                    asked += "$uuid ${message["event"].asText()}"
                }
            } catch (_: IOException) {} finally { sockets.remove(socket) }
        }
    }
    override fun close() { http.stop(0); node.close(); sockets.keys.forEach { runCatching { it.close() } }; timer.shutdownNow(); workers.shutdownNow() }
}
