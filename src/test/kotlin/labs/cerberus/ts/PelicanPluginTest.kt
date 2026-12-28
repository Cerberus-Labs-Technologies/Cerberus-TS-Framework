package labs.cerberus.ts

import com.fasterxml.jackson.databind.JsonNode
import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.plugin.PluginManager
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import labs.cerberus.ts.web.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.*
import java.lang.reflect.Proxy
import java.net.URI
import java.net.URLClassLoader
import java.net.URLEncoder
import java.net.http.*
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.Optional
import java.util.concurrent.*
import kotlin.test.*

/** Loads the real plugin jar behind real HTTP and lets it talk to a panel that keeps state. Every test brings its own of everything. */
@Execution(ExecutionMode.CONCURRENT)
class PelicanPluginTest {
    @TempDir lateinit var directory: Path

    private class Setup(directory: Path, val panel: PelicanFixture = PelicanFixture(), connect: Boolean = true) : AutoCloseable {
        private lateinit var pages: WebInterfaceService
        val web = WebFixture(directory) { _, rest -> pages = WebInterfaceService(rest, emptyMap()); listOf(pages) }
        val file: Path = directory.resolve("data/pelican/servers.json")
        private val plugins = Files.createDirectory(directory.resolve("plugins")).also { Files.copy(Path.of(System.getProperty("cerberus.pelican.jar")), it.resolve("pelican.jar")) }
        private val services = Services().apply {
            register(EventBus::class.java, EventBus()); register(TeamSpeakServer::class.java, web.server); register(RestService::class.java, web.rest)
            register(CommandService::class.java, CommandService(web.server, PermissionService(directory.resolve("permissions.json"))))
            register(WebInterfaceService::class.java, pages); register(WebAccounts::class.java, web.accounts)
        }
        private val data = directory.resolve("data")
        private var manager = start()
        val admin = web.session("Owner", WebAccounts.Role.ADMIN)
        init { if (connect) connect() }
        private fun start() = PluginManager(services, data).apply { load(plugins); enable() }
        fun restart() { manager.close(); manager = start() }
        fun connect(status: Int = 200, client: String = panel.technical.key, application: String = panel.applicationKey, url: String = panel.url) =
            call(status, "PUT", "/admin/connection", mapOf("panelUrl" to url, "applicationKey" to application, "clientKey" to client))
        fun call(status: Int, method: String, path: String, body: Any? = null, login: Map<String, String> = admin): JsonNode = web.expect(status, method, "$API$path", body, login)
        fun template(name: String = "Paper", memory: Int = 2048, change: Map<String, Any?> = emptyMap(), status: Int = 201): JsonNode = call(status, "POST", "/admin/templates", mapOf("name" to name, "description" to "Survival", "egg" to 1,
            "image" to "ghcr.io/example/java:21", "memory" to memory, "cpu" to 200, "disk" to 10240, "backups" to 2, "ports" to listOf("25565-25600"), "tags" to emptyList<String>(), "offered" to true,
            "variables" to listOf(mapOf("key" to "MINECRAFT_VERSION", "value" to "1.21.4", "editable" to true), mapOf("key" to "MAX_PLAYERS", "value" to "10", "editable" to false))) + change)
        fun member(name: String, servers: Int = 1, memory: Int = 4096, role: WebAccounts.Role = WebAccounts.Role.GAMESERVER): Map<String, String> =
            web.session(name, role).also { call(204, "PUT", "/admin/accounts/${id(name)}", mapOf("maxServers" to servers, "maxMemory" to memory)) }
        fun id(name: String) = web.accounts.users().first { it.username == name }.id
        fun create(login: Map<String, String>, template: String, name: String = "Survival", status: Int = 201, variables: Map<String, String> = emptyMap()): JsonNode =
            call(status, "POST", "/servers", mapOf("template" to template, "name" to name, "variables" to variables), login)
        fun list(login: Map<String, String> = admin) = call(200, "GET", "/servers", login = login)
        fun server(uuid: String) = panel.servers.values.first { it.uuid == uuid }
        fun raw(method: String, path: String, body: ByteArray, login: Map<String, String>): HttpResponse<ByteArray> = HttpClient.newHttpClient().use { client ->
            client.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${web.rest.port}$API$path")).apply { login.forEach(::header) }
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray()) }
        override fun close() { manager.close(); web.close(); panel.close() }
    }
    private fun installed(connect: Boolean = true, action: (Setup) -> Unit) { Setup(directory, connect = connect).use(action) }
    private fun eventually(what: String, seconds: Long = 8, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (!condition()) { if (System.nanoTime() > deadline) fail("Nicht eingetreten: $what"); Thread.sleep(25) }
    }
    private fun encoded(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    // ---- Connection

    @Test fun `a connection is saved only after both keys proved to be the right kind`() = installed(connect = false) { setup ->
        val panel = setup.panel
        assertEquals(false, setup.list()["connected"].asBoolean())
        assertContains(setup.connect(422, client = panel.owner.key)["error"].asText(), "ist Administrator")
        assertContains(setup.connect(400, client = panel.applicationKey)["error"].asText(), "pacc_")
        assertContains(setup.connect(400, application = panel.technical.key)["error"].asText(), "papp_")
        // A key the panel refuses must not look like an expired session of the web interface.
        assertContains(setup.connect(502, client = "pacc_unknown")["error"].asText(), "Client-Schlüssel")
        for ((right, text) in listOf("users" to "Benutzer lesen", "eggs" to "Eggs lesen", "servers" to "Server lesen", "servers+" to "Server schreiben")) {
            panel.rights -= right; assertContains(setup.connect(502)["error"].asText(), text); panel.rights += right
        }
        for (url in listOf("ftp://x", "http://user@127.0.0.1", "${panel.url}/admin", "")) setup.connect(400, url = url)
        assertFalse(Files.exists(setup.file)); assertTrue(panel.servers.isEmpty())
        assertEquals("cerberus-ts", setup.connect()["owner"].asText())
        assertEquals(true, setup.list()["connected"].asBoolean())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(setup.file)))
    }
    @Test fun `keys are never returned and stay with the address they were entered for`() = installed { setup ->
        val shown = setup.call(200, "GET", "/admin").toString()
        assertContains(shown, setup.panel.url); assertFalse("pacc_" in shown || "papp_" in shown, shown)
        assertFalse("pacc_" in setup.web.audit().toString() || setup.panel.url in setup.web.audit().toString())
        // Without new keys the same address may be saved again, another one may not.
        setup.call(200, "PUT", "/admin/connection", mapOf("panelUrl" to setup.panel.url + "/", "applicationKey" to "", "clientKey" to null))
        PelicanFixture().use { other ->
            setup.call(400, "PUT", "/admin/connection", mapOf("panelUrl" to other.url))
            setup.call(400, "PUT", "/admin/connection", mapOf("panelUrl" to other.url, "applicationKey" to other.applicationKey))
            assertTrue(other.requests.isEmpty())
        }
    }

    // ---- Access

    @Test fun `only accounts an administrator has enabled get anywhere`() = installed { setup ->
        val template = setup.template()["id"].asText(); val own = setup.create(setup.admin, template)["id"].asText()
        val reader = setup.web.session("Reader", WebAccounts.Role.VIEWER); val player = setup.web.session("Player", WebAccounts.Role.GAMESERVER)
        fun pages(login: Map<String, String>) = setup.web.expect(200, "GET", "/api/web/pages", headers = login).map { it["plugin"].asText() }
        for (login in listOf(reader, player)) {
            assertEquals(mapOf("access" to "none"), setup.list(login).properties().associate { it.key to it.value.asText() })
            setup.create(login, template, status = 403); setup.call(403, "GET", "/servers/$own/console", login = login)
        }
        // The new role sees the page and learns there what is missing; everyone else sees it only once it is of use.
        assertEquals(listOf("pelican"), pages(player)); assertEquals(emptyList(), pages(reader)); assertEquals(listOf("pelican"), pages(setup.admin))
        setup.call(204, "PUT", "/admin/accounts/${setup.id("Reader")}", mapOf("maxServers" to 1, "maxMemory" to 4096))
        assertEquals(listOf("pelican"), pages(reader)); setup.create(reader, template)
        setup.call(204, "DELETE", "/admin/accounts/${setup.id("Reader")}")
        assertEquals("none", setup.list(reader)["access"].asText()); assertEquals(2, setup.panel.servers.size)
        // API tokens carry no account, not even those of an administrator.
        assertContains(setup.web.expect(403, "POST", "/api/plugins/pelican/servers", mapOf("template" to template, "name" to "x"))["error"].asText(), "API-Token")
        setup.web.expect(401, "GET", "/api/plugins/pelican/servers", headers = emptyMap())
    }
    @Test fun `a server of someone else answers like one that does not exist`() = installed { setup ->
        val template = setup.template()["id"].asText()
        val alice = setup.member("Alice"); val bob = setup.member("Bobby")
        val id = setup.create(alice, template)["id"].asText(); val backup = java.util.UUID.randomUUID()
        val before = setup.panel.requests.size
        val routes = listOf(Triple("DELETE", "", mapOf("expectedName" to "Survival")), Triple("POST", "/power", mapOf("signal" to "stop")), Triple("GET", "/console", null),
            Triple("POST", "/command", mapOf("command" to "op Bobby")), Triple("POST", "/eula", null), Triple("GET", "/settings", null), Triple("PUT", "/settings", mapOf("name" to "Meins")),
            Triple("POST", "/reinstall", null), Triple("GET", "/files?directory=/", null), Triple("GET", "/files/content?file=/server.properties", null), Triple("PUT", "/files/content?file=/a", "x"),
            Triple("POST", "/files/folder", mapOf("directory" to "/", "name" to "a")), Triple("POST", "/files/rename", mapOf("from" to "/a", "to" to "/b")),
            Triple("POST", "/files/delete", mapOf("directory" to "/", "names" to listOf("plugins"))), Triple("POST", "/files/compress", mapOf("directory" to "/", "names" to listOf("plugins"))),
            Triple("POST", "/files/decompress", mapOf("directory" to "/", "name" to "a.zip")), Triple("GET", "/files/download?file=/server.properties", null), Triple("POST", "/files/upload?directory=/&name=a", "x"),
            Triple("GET", "/backups", null), Triple("POST", "/backups", mapOf("name" to "")), Triple("DELETE", "/backups/$backup", mapOf("name" to "")),
            Triple("POST", "/backups/$backup/restore", mapOf("name" to "", "truncate" to true)), Triple("GET", "/backups/$backup/download", null))
        for ((method, path, body) in routes) assertEquals("Diesen Gameserver gibt es nicht.", setup.call(404, method, "/servers/$id$path", body, bob)["error"].asText(), "$method $path")
        assertEquals(before, setup.panel.requests.size, "Das Panel wurde trotzdem gefragt"); assertTrue(setup.list(bob)["servers"].isEmpty)
        for ((method, path, body) in listOf(Triple("GET", "/admin", null), Triple("PUT", "/admin/connection", mapOf("panelUrl" to "http://127.0.0.1")), Triple("GET", "/admin/eggs", null), Triple("GET", "/admin/eggs/1", null),
            Triple("POST", "/admin/templates", mapOf("name" to "a", "egg" to 1, "image" to "a", "memory" to 1, "cpu" to 1, "disk" to 1, "backups" to 1, "ports" to listOf("1"))), Triple("DELETE", "/admin/templates/$template", null),
            Triple("PUT", "/admin/accounts/${setup.id("Bobby")}", mapOf("maxServers" to 99, "maxMemory" to 99999)), Triple("DELETE", "/admin/accounts/${setup.id("Alice")}", null),
            Triple("PUT", "/servers/$id/owner", mapOf("account" to setup.id("Bobby"))), Triple("DELETE", "/admin/entries/x", null)))
            setup.call(403, method, path, body, bob)
        assertEquals("Survival", setup.list(alice)["servers"].single()["name"].asText()); assertNull(setup.list(alice)["servers"].single()["owner"])
        // An administrator helps with every server.
        setup.call(200, "GET", "/servers/$id/settings"); assertEquals("Alice", setup.list()["servers"].single()["owner"]["name"].asText())
    }

    // ---- Creating

    @Test fun `a new server follows its template and belongs to the account that asked`() = installed { setup ->
        val template = setup.template(); val alice = setup.member("Alice", 2, 4096)
        val offer = setup.list(alice)["templates"].single()
        assertEquals(listOf("MINECRAFT_VERSION"), offer["variables"].map { it["key"].asText() }); assertFalse(offer.has("egg") || offer.has("image"))
        assertContains(setup.create(alice, template["id"].asText(), status = 400, variables = mapOf("MAX_PLAYERS" to "100"))["error"].asText(), "MAX_PLAYERS")
        setup.create(alice, template["id"].asText(), "Zeile\nzwei", 400); setup.create(alice, "unbekannt", status = 404)
        assertTrue(setup.panel.created.isEmpty())
        val id = setup.create(alice, template["id"].asText(), " Survival ", variables = mapOf("MINECRAFT_VERSION" to "1.20.1"))["id"].asText()
        val sent = setup.panel.created.single()
        assertEquals("Survival", sent["name"].asText()); assertEquals(setup.panel.technical.id, sent["user"].asInt()); assertEquals("25565-25600", sent["deploy"]["port_range"].single().asText())
        assertEquals(mapOf("MINECRAFT_VERSION" to "1.20.1", "MAX_PLAYERS" to "10", "GAMEMODE" to "survival", "ONLINE_MODE" to "1", "BUILD_NUMBER" to "latest", "DL_PATH" to ""),
            sent["environment"].properties().associate { it.key to it.value.asText() })
        assertEquals(listOf(2048, 200, 10240, 2), listOf(sent["limits"]["memory"], sent["limits"]["cpu"], sent["limits"]["disk"], sent["feature_limits"]["backups"]).map { it.asInt() })
        val view = setup.list(alice); val server = view["servers"].single()
        assertEquals(id, server["id"].asText()); assertEquals("Paper", server["template"].asText()); assertContains(server["address"].asText(), "spiele.example.org:255")
        assertEquals(1, view["used"]["servers"].asInt()); assertEquals(2048, view["used"]["memory"].asInt()); assertEquals(4096, view["quota"]["maxMemory"].asInt())
        val entry = setup.web.audit().first { it["action"].asText() == "Gameserver erstellt" && it["confirmed"].asBoolean() }
        assertEquals("Alice", entry["actor"].asText()); assertContains(entry.toString(), "Survival")
        // The panel must not appear anywhere a member can look.
        assertFalse(setup.panel.url in view.toString() || "pelican" in view.toString().lowercase(), view.toString())
    }
    @Test fun `limits hold even when two requests arrive together`() = installed { setup ->
        val small = setup.template("Klein", 1024)["id"].asText(); val large = setup.template("Groß", 3072)["id"].asText()
        val alice = setup.member("Alice", 2, 4096)
        setup.create(alice, large)
        assertEquals("Diese Vorlage braucht 3 GB RAM, dir bleiben noch 1 GB.", setup.create(alice, large, status = 409)["error"].asText())
        val results = Executors.newFixedThreadPool(6).use { pool -> List(6) { pool.submit(Callable { setup.web.send("POST", "$API/servers", mapOf("template" to small, "name" to "S$it"), alice).statusCode() }) }.map { it.get() } }
        assertEquals(listOf(201, 409, 409, 409, 409, 409), results.sorted()); assertEquals(2, setup.panel.servers.size)
        assertContains(setup.create(alice, small, status = 409)["error"].asText(), "2 Server haben")
        // The administrator has no limit, and neither do servers of others count.
        setup.create(setup.admin, large); setup.create(setup.member("Bobby"), large)
    }
    @Test fun `memory changed in the panel counts for the limit`() = installed { setup ->
        val small = setup.template("Klein", 1024)["id"].asText(); val alice = setup.member("Alice", 5, 4096)
        val id = setup.create(alice, small)["id"].asText(); val old = setup.server(id)
        setup.panel.servers[old.id] = PelicanFixture.Server(old.id, old.uuid, old.externalId, old.owner, old.name, old.egg, old.image, old.environment, 4096, old.cpu, old.disk, old.backupLimit, old.port)
        eventually("RAM aus dem Panel übernommen") { setup.list(alice)["used"]["memory"].asInt() == 4096 }
        setup.create(alice, small, status = 409)
    }
    @Test fun `a refused creation frees the place again`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        setup.panel.creating = "refuse"
        assertEquals("Auf keiner Node ist genug Platz für diesen Server.", setup.create(alice, template, status = 400)["error"].asText())
        setup.panel.creating = ""; setup.panel.freePorts = 0
        assertContains(setup.create(alice, template, status = 400)["error"].asText(), "kein Port mehr frei")
        setup.panel.freePorts = 5
        setup.create(alice, template); assertEquals(1, setup.panel.servers.size)
    }
    @Test fun `a lost answer neither loses a server nor blocks the place`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        setup.panel.creating = "lost request"; setup.create(alice, template, status = 502); assertEquals(0, setup.list(alice)["used"]["servers"].asInt())
        setup.panel.creating = "lost answer"
        val id = setup.create(alice, template)["id"].asText(); assertEquals(id, setup.panel.servers.values.single().uuid); assertEquals(id, setup.list(alice)["servers"].single()["id"].asText())
    }
    @Test fun `an unresolved creation keeps its place until the panel answers, even across a restart`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        setup.panel.creating = "silent"
        assertContains(setup.create(alice, template, status = 502)["error"].asText(), "prüft das Framework weiter")
        setup.panel.creating = ""
        assertEquals("creating", setup.list(alice)["servers"].single()["state"].asText()); setup.create(alice, template, status = 409)
        setup.restart(); setup.panel.rights += "servers"
        val server = setup.list(alice)["servers"].single()
        assertEquals(setup.panel.servers.values.single().uuid, server["id"].asText()); assertEquals(1, setup.panel.servers.size)
    }

    // ---- Deleting and assigning

    @Test fun `only a confirmed name deletes, and only what the framework created`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        val id = setup.create(alice, template)["id"].asText()
        assertContains(setup.call(400, "DELETE", "/servers/$id", mapOf("expectedName" to "survival"), alice)["error"].asText(), "Survival")
        // Somebody gave the server to another panel user: it is no longer clearly ours.
        val original = setup.server(id)
        fun replace(owner: Int, key: String?) { setup.panel.servers[original.id] = PelicanFixture.Server(original.id, original.uuid, key, owner, original.name, original.egg, original.image, original.environment, 2048, 200, 10240, 2, 25565) }
        replace(setup.panel.stranger.id, original.externalId); setup.call(409, "DELETE", "/servers/$id", mapOf("expectedName" to "Survival"), alice)
        replace(setup.panel.technical.id, "anders"); setup.call(409, "DELETE", "/servers/$id", mapOf("expectedName" to "Survival"), alice)
        assertEquals(1, setup.panel.servers.size); assertTrue(setup.panel.requests.none { it.startsWith("DELETE") })
        replace(setup.panel.technical.id, original.externalId)
        setup.call(204, "DELETE", "/servers/$id", mapOf("expectedName" to "Survival"), alice)
        assertTrue(setup.panel.servers.isEmpty()); assertEquals(0, setup.list(alice)["used"]["servers"].asInt()); setup.create(alice, template)
        assertEquals("Survival", setup.web.audit().first { it["action"].asText() == "Gameserver gelöscht" && it["confirmed"].asBoolean() }["detail"].asText())
    }
    @Test fun `an administrator hands servers over, also ones made in the panel`() = installed { setup ->
        val alice = setup.member("Alice"); setup.member("Bobby")
        val old = setup.panel.add("Altbestand"); setup.panel.add("Fremd", setup.panel.stranger.id)
        assertEquals(listOf("Altbestand"), setup.list()["unassigned"].map { it["name"].asText() }); assertNull(setup.list(alice)["unassigned"])
        setup.call(404, "GET", "/servers/${old.uuid}/settings")
        setup.call(204, "PUT", "/servers/${old.uuid}/owner", mapOf("account" to setup.id("Alice")))
        assertEquals("Altbestand", setup.list(alice)["servers"].single()["name"].asText()); assertEquals(false, setup.list(alice)["servers"].single()["deletable"].asBoolean())
        assertContains(setup.call(409, "DELETE", "/servers/${old.uuid}", mapOf("expectedName" to "Altbestand"), alice)["error"].asText(), "nur im Panel")
        setup.call(204, "PUT", "/servers/${old.uuid}/owner", mapOf("account" to setup.id("Bobby"))); assertTrue(setup.list(alice)["servers"].isEmpty)
        setup.call(404, "PUT", "/servers/${old.uuid}/owner", mapOf("account" to "unbekannt"))
        // A deleted account leaves its server behind for someone else.
        setup.web.accounts.remove(setup.id("Bobby"))
        val left = setup.list()["servers"].single()["owner"]; assertEquals("Bobby", left["name"].asText()); assertEquals(true, left["deleted"].asBoolean())
        setup.call(204, "PUT", "/servers/${old.uuid}/owner", mapOf("account" to null)); assertTrue(setup.list()["servers"].single()["owner"].isNull)
        assertContains(setup.web.audit().toString(), "Altbestand an Alice")
    }
    @Test fun `a server removed in the panel frees its place and can be forgotten`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        setup.create(alice, template); val key = setup.list()["servers"].single()["key"].asText()
        assertContains(setup.call(409, "DELETE", "/admin/entries/$key")["error"].asText(), "besteht im Panel noch")
        setup.panel.servers.clear()
        eventually("Eintrag verschwindet") { setup.list(alice)["servers"].isEmpty }
        assertEquals("Survival", setup.list()["gone"].single()["name"].asText()); setup.create(alice, template)
        setup.call(204, "DELETE", "/admin/entries/$key"); assertTrue(setup.list()["gone"].isEmpty)
    }

    // ---- Operating

    @Test fun `the console shows the node's output through one shared connection`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        val id = setup.create(alice, template)["id"].asText(); val server = setup.server(id); setup.panel.power(server, "stop")
        fun view(epoch: Int = 0, after: Long = 0, login: Map<String, String> = alice) = setup.call(200, "GET", "/servers/$id/console?epoch=$epoch&after=$after", login = login)
        eventually("verbunden") { view()["connected"].asBoolean() && view(login = setup.admin)["connected"].asBoolean() }
        assertEquals(listOf(setup.panel.url), setup.panel.origins.toList()); assertEquals(1, setup.panel.watchers(id))
        val known = view(); val last = known["lines"].last()["number"].asLong(); val epoch = known["epoch"].asInt()
        assertTrue(view(epoch, last)["lines"].isEmpty)
        setup.panel.print(server, "\u001B[31mRot\u001B[0m <b>kein HTML</b>\u0007")
        eventually("neue Zeile") { view(epoch, last)["lines"].map { it["text"].asText() } == listOf("Rot <b>kein HTML</b>") }
        // An older epoch means the browser's lines belong to another run: it gets everything again.
        assertTrue(view(epoch - 1, last)["lines"].size() > 1)
        setup.call(409, "POST", "/servers/$id/command", mapOf("command" to "list"), alice)
        for (bad in listOf("", "a\nb", "x".repeat(1001))) setup.call(400, "POST", "/servers/$id/command", mapOf("command" to bad), alice)
        setup.panel.expire(id); eventually("Verbindung verlängert") { setup.panel.consoleTickets.get() == 2 }; assertEquals(epoch, view()["epoch"].asInt()); assertEquals(1, setup.panel.watchers(id))
        // Nothing may be on its way when the connection ends: Java 21 would sometimes not report the end at once.
        eventually("neues Ticket angenommen") { setup.panel.asked.count { it == "$id auth" } == 2 }; setup.panel.print(server, "Ende"); eventually("letzte Zeile") { view()["lines"].last()["text"].asText() == "Ende" }
        setup.panel.drop(id); eventually("Abbruch bemerkt") { !view()["connected"].asBoolean() }; assertContains(view()["problem"].asText(), "neu aufgebaut")
        // Reconnecting waits, because the panel hands out only five tickets a minute.
        repeat(20) { view() }; assertEquals(2, setup.panel.consoleTickets.get())
        // The list shows what the open console knows instead of the panel's older value.
        setup.call(400, "POST", "/servers/$id/power", mapOf("signal" to "explode"), alice)
    }
    /** Built by hand, because the plugin itself waits a whole minute until it closes a console. */
    private fun consoles(panel: PelicanFixture, idle: Long = 60, pause: Long = 15, ping: Long = 5, http: HttpClient = HttpClient.newHttpClient(), action: (watch: (String) -> Unit) -> Unit) {
        URLClassLoader(arrayOf(Path.of(System.getProperty("cerberus.pelican.jar")).toUri().toURL()), javaClass.classLoader).use { loader ->
            fun make(name: String, vararg arguments: Any) = loader.loadClass("labs.cerberus.ts.pelican.$name").constructors.first { it.parameterCount == arguments.size }.newInstance(*arguments)
            val client = make("Panel", panel.url, panel.applicationKey, panel.technical.key, http)
            (make("Consoles", http, { client }, {}, Duration.ofSeconds(idle), Duration.ofSeconds(pause), Duration.ofSeconds(ping)) as AutoCloseable).use { consoles ->
                action { uuid -> consoles.javaClass.getMethod("watch", String::class.java).invoke(consoles, uuid) }
            }
        }
    }
    @Test fun `a console nobody watches is closed`() = PelicanFixture().use { panel ->
        val server = panel.add("Survival")
        consoles(panel, idle = 2) { watch ->
            watch(server.uuid); eventually("verbunden") { panel.watchers(server.uuid) == 1 }; eventually("getrennt") { panel.watchers(server.uuid) == 0 }
        }
    }
    /** Its WebSockets send at once but take a moment to say so. Like Java's own, they refuse a message until then. If [silent], they do not report the end of a connection. */
    private class OddSockets(private val silent: Boolean = false, private val real: HttpClient = newHttpClient()) : HttpClient() {
        private val sockets = ConcurrentHashMap<WebSocket, WebSocket>()
        private fun <T> wrap(type: Class<T>, target: Any, call: (name: String, arguments: Array<Any?>, forward: (Array<Any?>) -> Any?) -> Any?): T =
            type.cast(Proxy.newProxyInstance(javaClass.classLoader, arrayOf(type)) { _, method, given ->
                call(method.name, given ?: emptyArray()) { method.invoke(target, *it) } })
        private fun slow(socket: WebSocket): WebSocket = sockets.computeIfAbsent(socket) { val sending = Semaphore(1)
            wrap(WebSocket::class.java, socket) { name, arguments, forward -> when {
                name != "sendText" -> forward(arguments)
                !sending.tryAcquire() -> CompletableFuture.failedFuture<WebSocket>(IllegalStateException("Send pending"))
                else -> (forward(arguments) as CompletableFuture<*>).thenApplyAsync({ sending.release(); slow(socket) }, CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS))
            } } }
        override fun newWebSocketBuilder() = object : WebSocket.Builder {
            private val builder = real.newWebSocketBuilder()
            override fun header(name: String, value: String) = apply { builder.header(name, value) }
            override fun connectTimeout(timeout: Duration) = apply { builder.connectTimeout(timeout) }
            override fun subprotocols(first: String, vararg others: String) = apply { builder.subprotocols(first, *others) }
            override fun buildAsync(uri: URI, listener: WebSocket.Listener): CompletableFuture<WebSocket> =
                builder.buildAsync(uri, wrap(WebSocket.Listener::class.java, listener) { name, arguments, forward ->
                    arguments[0] = slow(arguments[0] as WebSocket); if (silent && name in setOf("onClose", "onError")) null else forward(arguments) }).thenApply(::slow)
        }
        override fun <T> send(request: HttpRequest, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> = real.send(request, handler)
        override fun <T> sendAsync(request: HttpRequest, handler: HttpResponse.BodyHandler<T>) = real.sendAsync(request, handler)
        override fun <T> sendAsync(request: HttpRequest, handler: HttpResponse.BodyHandler<T>, push: HttpResponse.PushPromiseHandler<T>?) = real.sendAsync(request, handler, push)
        override fun cookieHandler() = real.cookieHandler()
        override fun connectTimeout() = real.connectTimeout()
        override fun followRedirects() = real.followRedirects()
        override fun proxy() = real.proxy()
        override fun sslContext() = real.sslContext()
        override fun sslParameters() = real.sslParameters()
        override fun authenticator() = real.authenticator()
        override fun version() = real.version()
        override fun executor() = real.executor()
    }
    @Test fun `a console keeps its connection when the node answers at once`() = PelicanFixture().use { panel ->
        val server = panel.add("Survival")
        consoles(panel, http = OddSockets()) { watch ->
            watch(server.uuid); eventually("fragt nach Ausgabe und Werten") { panel.asked.containsAll(listOf("send logs", "send stats").map { "${server.uuid} $it" }) }
            assertEquals(1, panel.watchers(server.uuid)); assertEquals(1, panel.consoleTickets.get())
        }
    }
    @Test fun `a console notices by itself that its connection is gone`() = PelicanFixture().use { panel ->
        val server = panel.add("Survival")
        consoles(panel, pause = 1, ping = 1, http = OddSockets(silent = true)) { watch ->
            // Only once everything has been sent, or the next message would find out.
            watch(server.uuid); eventually("verbunden") { "${server.uuid} send stats" in panel.asked }; panel.drop(server.uuid)
            eventually("neu verbunden", 15) { panel.consoleTickets.get() == 2 && panel.watchers(server.uuid) == 1 }
        }
    }
    @Test fun `starting needs the Minecraft agreement and shows progress at once`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice")
        val id = setup.create(alice, template)["id"].asText()
        fun view() = setup.call(200, "GET", "/servers/$id/console", login = alice)
        eventually("EULA erkannt") { view()["eula"].asBoolean() }; assertEquals("offline", view()["state"].asText())
        setup.call(204, "POST", "/servers/$id/eula", login = alice)
        assertEquals("eula=true\n", String(setup.server(id).files["/eula.txt"]!!.get()))
        eventually("läuft") { view()["state"].asText() == "running" && !view()["eula"].asBoolean() }
        setup.call(204, "POST", "/servers/$id/command", mapOf("command" to "say hallo"), alice); assertEquals(listOf("say hallo"), setup.server(id).commands.toList())
        eventually("Liste zeigt den Zustand der Konsole") { setup.list(alice)["servers"].single()["state"].asText() == "running" }
        assertTrue(setup.list(alice)["servers"].single()["usage"]["memory"].asLong() > 0)
        setup.call(204, "POST", "/servers/$id/power", mapOf("signal" to "stop"), alice); eventually("gestoppt") { setup.list(alice)["servers"].single()["state"].asText() == "offline" }
        // A player typing the same words must not bring the question back while the server runs.
        setup.call(204, "POST", "/servers/$id/power", mapOf("signal" to "start"), alice); eventually("läuft wieder") { view()["state"].asText() == "running" }
        setup.panel.print(setup.server(id), "<Troll> You need to agree to the EULA in order to run the server"); eventually("Zeile da") { "Troll" in view().toString() }; assertFalse(view()["eula"].asBoolean())
    }
    @Test fun `settings stay within template and egg`() = installed { setup ->
        val template = setup.template(change = mapOf("variables" to listOf(mapOf("key" to "MINECRAFT_VERSION", "value" to "1.21.4", "editable" to true), mapOf("key" to "MAX_PLAYERS", "value" to "10", "editable" to true),
            mapOf("key" to "BUILD_NUMBER", "value" to "7", "editable" to true))))["id"].asText()
        val alice = setup.member("Alice"); val id = setup.create(alice, template)["id"].asText()
        val shown = setup.call(200, "GET", "/servers/$id/settings", login = alice)
        assertEquals(listOf("MINECRAFT_VERSION", "MAX_PLAYERS"), shown["variables"].map { it["key"].asText() }); assertEquals(2, shown["images"].size())
        assertEquals("7", setup.server(id).environment["BUILD_NUMBER"], "Der Administrator darf den Wert in der Vorlage festlegen")
        for (key in listOf("BUILD_NUMBER", "GAMEMODE", "DL_PATH")) setup.call(400, "PUT", "/servers/$id/settings", mapOf("variables" to mapOf(key to "x")), alice)
        assertEquals("Spielerlimit: The value must be an integer between 1 and 100.", setup.call(422, "PUT", "/servers/$id/settings", mapOf("variables" to mapOf("MAX_PLAYERS" to "500")), alice)["error"].asText())
        setup.call(422, "PUT", "/servers/$id/settings", mapOf("image" to "böse:latest"), alice)
        val saved = setup.call(200, "PUT", "/servers/$id/settings", mapOf("name" to "Kreativ", "image" to "ghcr.io/example/java:17", "variables" to mapOf("MAX_PLAYERS" to "50", "MINECRAFT_VERSION" to "1.21.4")), alice)
        assertEquals("Kreativ", saved["name"].asText()); assertEquals("ghcr.io/example/java:17", setup.server(id).image); assertEquals("50", setup.server(id).environment["MAX_PLAYERS"])
        assertEquals("Kreativ", setup.list(alice)["servers"].single()["name"].asText())
        // The administrator sees what the template keeps closed, but the egg's own lock stays.
        val all = setup.call(200, "GET", "/servers/$id/settings")["variables"].associate { it["key"].asText() to it["editable"].asBoolean() }
        assertEquals(mapOf("MINECRAFT_VERSION" to true, "MAX_PLAYERS" to true, "GAMEMODE" to true, "ONLINE_MODE" to true, "BUILD_NUMBER" to false), all)
        setup.call(204, "POST", "/servers/$id/reinstall", login = alice); assertContains(setup.web.audit().toString(), "Gameserver neu installiert")
    }

    @Test fun `a failed installation can be repeated although the panel locks the server`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice"); val id = setup.create(alice, template)["id"].asText()
        setup.server(id).status = "install_failed"
        eventually("Fehler sichtbar") { setup.list(alice)["servers"].single()["state"].asText() == "install_failed" }
        assertContains(setup.call(409, "GET", "/servers/$id/files?directory=/", login = alice)["error"].asText(), "nicht bereit")
        setup.call(409, "POST", "/servers/$id/power", mapOf("signal" to "start"), alice)
        setup.call(204, "POST", "/servers/$id/reinstall", login = alice); assertNull(setup.server(id).status)
        setup.server(id).status = "installing"; eventually("Einrichtung sichtbar") { setup.list(alice)["servers"].single()["state"].asText() == "installing" }
        setup.call(409, "POST", "/servers/$id/reinstall", login = alice)
        // Deleting works in every state.
        setup.call(204, "DELETE", "/servers/$id", mapOf("expectedName" to "Survival"), alice); assertTrue(setup.panel.servers.isEmpty())
    }

    // ---- Files and backups

    @Test fun `files are managed with any name and never outside the server`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice"); val id = setup.create(alice, template)["id"].asText(); val files = setup.server(id).files
        fun names(directory: String) = setup.call(200, "GET", "/servers/$id/files?directory=${encoded(directory)}", login = alice).map { it["name"].asText() }
        assertEquals(listOf("plugins", "server.properties"), names("/").filter { it != "eula.txt" })
        val odd = "Welt 100% \"neu\" & grün+1.txt"; val data = ByteArray(300_000) { (it * 31).toByte() }
        assertEquals(204, setup.raw("POST", "/servers/$id/files/upload?directory=${encoded("/plugins/tief")}&name=${encoded(odd)}", data, alice).statusCode())
        assertContentEquals(data, files["/plugins/tief/$odd"]!!.get()); assertEquals(listOf(odd), names("/plugins/tief"))
        val download = setup.raw("GET", "/servers/$id/files/download?file=${encoded("/plugins/tief/$odd")}", ByteArray(0), alice)
        assertEquals(200, download.statusCode()); assertContentEquals(data, download.body())
        val disposition = download.headers().firstValue("Content-Disposition").get(); assertTrue(disposition.startsWith("attachment; filename*=UTF-8''Welt%20100%25%20%22neu%22")); assertFalse(odd in disposition)
        assertEquals("application/octet-stream", download.headers().firstValue("Content-Type").get())
        assertEquals(204, setup.raw("POST", "/servers/$id/files/upload?directory=/&name=leer", ByteArray(0), alice).statusCode()); assertEquals(0, files["/leer"]!!.get().size)
        // Editing
        assertEquals("motd=Willkommen\nmax-players=20\n", setup.call(200, "GET", "/servers/$id/files/content?file=/server.properties", login = alice)["content"].asText())
        assertEquals(204, setup.raw("PUT", "/servers/$id/files/content?file=/server.properties", "motd=Grüße\n".toByteArray(), alice).statusCode()); assertEquals("motd=Grüße\n", String(files["/server.properties"]!!.get()))
        assertContains(setup.call(415, "GET", "/servers/$id/files/content?file=${encoded("/plugins/tief/$odd")}", login = alice)["error"].asText(), "keine Textdatei")
        files["/nullen.dat"] = Optional.of("a\u0000b".toByteArray()); setup.call(415, "GET", "/servers/$id/files/content?file=/nullen.dat", login = alice)
        setup.call(204, "POST", "/servers/$id/files/delete", mapOf("directory" to "/", "names" to listOf("nullen.dat")), alice)
        // More than may run side by side: each one gives its place back, also when it fails.
        repeat(10) {
            assertEquals(204, setup.raw("POST", "/servers/$id/files/upload?directory=/&name=leer", ByteArray(3), alice).statusCode())
            assertEquals(200, setup.raw("GET", "/servers/$id/files/download?file=/leer", ByteArray(0), alice).statusCode())
            assertEquals(404, setup.raw("GET", "/servers/$id/files/download?file=/fehlt", ByteArray(0), alice).statusCode())
        }
        // Folders, moving, archives, deleting
        setup.call(204, "POST", "/servers/$id/files/folder", mapOf("directory" to "/", "name" to "alt"), alice)
        setup.call(204, "POST", "/servers/$id/files/rename", mapOf("from" to "/plugins/tief", "to" to "/alt/tief"), alice); assertEquals(listOf(odd), names("/alt/tief"))
        setup.call(422, "POST", "/servers/$id/files/rename", mapOf("from" to "/leer", "to" to "/alt"), alice)
        val archive = setup.call(200, "POST", "/servers/$id/files/compress", mapOf("directory" to "/", "names" to listOf("alt")), alice)["name"].asText()
        setup.call(204, "POST", "/servers/$id/files/decompress", mapOf("directory" to "/", "name" to archive), alice); assertEquals(listOf("inhalt.txt"), names("/entpackt"))
        setup.call(204, "POST", "/servers/$id/files/delete", mapOf("directory" to "/", "names" to listOf("alt", "leer")), alice); assertFalse("alt" in names("/") || "leer" in names("/"))
        // Paths
        val before = setup.panel.requests.size
        for (path in listOf("/../geheim", "..", "/a/./b", "/a\u0000b", "/a\nb")) {
            setup.call(400, "GET", "/servers/$id/files?directory=${encoded(path)}", login = alice); setup.call(400, "GET", "/servers/$id/files/download?file=${encoded(path)}", login = alice)
            setup.call(400, "POST", "/servers/$id/files/rename", mapOf("from" to "/server.properties", "to" to path), alice)
        }
        for (name in listOf("../x", "..", "", "a/b")) { setup.call(400, "POST", "/servers/$id/files/delete", mapOf("directory" to "/", "names" to listOf(name)), alice)
            assertEquals(400, setup.raw("POST", "/servers/$id/files/upload?directory=/&name=${encoded(name)}", ByteArray(1), alice).statusCode()) }
        setup.call(400, "POST", "/servers/$id/files/delete", mapOf("directory" to "/", "names" to emptyList<String>()), alice); setup.call(400, "POST", "/servers/$id/files/rename", mapOf("from" to "/", "to" to "/x"), alice)
        assertEquals(before, setup.panel.requests.size)
        setup.panel.uploadLimit = 1024 * 1024
        val tooLarge = setup.raw("POST", "/servers/$id/files/upload?directory=/&name=a", ByteArray(1024 * 1024 + 1), alice); assertEquals(413, tooLarge.statusCode()); assertContains(String(tooLarge.body()), "(1 MB)")
    }
    @Test fun `backups are made, restored and removed`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice"); val id = setup.create(alice, template)["id"].asText(); val server = setup.server(id)
        fun backups() = setup.call(200, "GET", "/servers/$id/backups", login = alice)
        setup.panel.backupsFinish = false; setup.call(204, "POST", "/servers/$id/backups", mapOf("name" to "Vor dem Umbau"), alice)
        assertEquals("running", backups().single()["state"].asText()); setup.panel.backupsFinish = true; eventually("fertig") { backups().single()["state"].asText() == "done" }
        val backup = backups().single(); val path = "/servers/$id/backups/${backup["id"].asText()}"
        setup.call(204, "POST", "/servers/$id/backups", mapOf("name" to ""), alice); assertContains(setup.call(400, "POST", "/servers/$id/backups", mapOf("name" to ""), alice)["error"].asText(), "Backup-Limit")
        server.files.clear(); setup.call(204, "POST", "$path/restore", mapOf("name" to "Vor dem Umbau", "truncate" to false), alice); assertTrue(server.files.containsKey("/server.properties"))
        val download = setup.raw("GET", "$path/download", ByteArray(0), alice); assertEquals(5000, download.body().size); assertContains(download.headers().firstValue("Content-Disposition").get(), "Survival-backup-")
        server.backups.first { it.uuid == backup["id"].asText() }.locked = true; assertContains(setup.call(400, "DELETE", path, mapOf("name" to "Vor dem Umbau"), alice)["error"].asText(), "gesperrt")
        server.backups.forEach { it.locked = false }; setup.call(204, "DELETE", path, mapOf("name" to "Vor dem Umbau"), alice); assertEquals(1, backups().size())
        setup.call(404, "DELETE", path, mapOf("name" to "x"), alice); setup.call(400, "GET", "/servers/$id/backups/keine-uuid/download", login = alice)
        val log = setup.web.audit().map { it["action"].asText() }; assertTrue("Backup wiederhergestellt" in log && "Backup gelöscht" in log)
    }

    // ---- Administration

    @Test fun `templates take names, rules and limits from the egg`() = installed { setup ->
        assertEquals(listOf("Paper", "Terraria"), setup.call(200, "GET", "/admin/eggs").map { it["name"].asText() })
        assertEquals("Spielerlimit", setup.call(200, "GET", "/admin/eggs/1")["variables"][1]["name"].asText())
        val saved = setup.template(change = mapOf("variables" to listOf(mapOf("key" to "BUILD_NUMBER", "value" to "5", "editable" to true), mapOf("key" to "ERFUNDEN", "value" to "x", "editable" to true))))
        val variables = saved["variables"].associateBy { it["key"].asText() }
        assertEquals(setOf("MINECRAFT_VERSION", "MAX_PLAYERS", "GAMEMODE", "ONLINE_MODE", "BUILD_NUMBER", "DL_PATH"), variables.keys)
        assertEquals("5", variables["BUILD_NUMBER"]!!["value"].asText()); assertFalse(variables["BUILD_NUMBER"]!!["editable"].asBoolean()); assertEquals("20", variables["MAX_PLAYERS"]!!["value"].asText())
        for (change in listOf(mapOf("name" to ""), mapOf("memory" to 16), mapOf("cpu" to 0), mapOf("disk" to 0), mapOf("ports" to emptyList<String>()), mapOf("ports" to listOf("80")), mapOf("ports" to listOf("30000-29000")),
            mapOf("ports" to listOf("25565,25566")), mapOf("ports" to listOf("20000-60000")), mapOf("image" to "böse:latest"), mapOf("backups" to -1))) setup.template("Neu", change = change, status = 400)
        setup.template(status = 409)
        val id = saved["id"].asText(); val body = mapOf("name" to "Paper", "egg" to 1, "image" to "ghcr.io/example/java:17", "memory" to 1024, "cpu" to 100, "disk" to 5000, "backups" to 0, "ports" to listOf("30000"), "offered" to false)
        setup.create(setup.admin, id); setup.call(200, "PUT", "/admin/templates/$id", body)
        assertTrue(setup.list()["templates"].isEmpty); setup.create(setup.admin, id, status = 404)
        assertContains(setup.call(409, "DELETE", "/admin/templates/$id")["error"].asText(), "nutzt diese Vorlage noch")
        val unused = setup.template("Andere")["id"].asText(); setup.call(204, "DELETE", "/admin/templates/$unused"); setup.call(404, "DELETE", "/admin/templates/$unused"); setup.call(404, "PUT", "/admin/templates/$unused", body)
        assertEquals(1, setup.call(200, "GET", "/admin")["templates"].single()["servers"].asInt())
        setup.restart(); assertEquals("Paper", setup.call(200, "GET", "/admin")["templates"].single()["template"]["name"].asText())
    }
    @Test fun `a template never leaves a required setting for nobody to fill in`() = installed { setup ->
        fun version(value: String, editable: Boolean) = mapOf("variables" to listOf(mapOf("key" to "MINECRAFT_VERSION", "value" to value, "editable" to editable)))
        assertEquals("„Minecraft-Version“ braucht einen Wert, sonst lässt sich aus der Vorlage kein Server erstellen.", setup.template(change = version("", false), status = 400)["error"].asText())
        setup.template(change = version("", true))
    }
    @Test fun `grants belong to accounts that need them`() = installed { setup ->
        setup.member("Alice", 2, 8192); val shown = setup.call(200, "GET", "/admin")["accounts"]
        assertEquals(listOf("Alice"), shown.map { it["name"].asText() }); assertEquals(8192, shown.single()["grant"]["maxMemory"].asInt())
        setup.call(409, "PUT", "/admin/accounts/${setup.id("Owner")}", mapOf("maxServers" to 1, "maxMemory" to 1)); setup.call(404, "PUT", "/admin/accounts/x", mapOf("maxServers" to 1, "maxMemory" to 1))
        for ((servers, memory) in listOf(-1 to 1, 101 to 1, 1 to -1, 1 to 2_000_000)) setup.call(400, "PUT", "/admin/accounts/${setup.id("Alice")}", mapOf("maxServers" to servers, "maxMemory" to memory))
        assertContains(setup.web.audit().toString(), "Alice: 2 Server, 8 GB RAM")
    }
    @Test fun `trouble with the panel is explained without giving it away`() = installed { setup ->
        val template = setup.template()["id"].asText(); val alice = setup.member("Alice"); setup.create(alice, template)
        val id = setup.list(alice)["servers"].single()["id"].asText()
        setup.server(id).name = "Im Panel umbenannt"; eventually("neuer Name") { setup.list(alice)["servers"].single()["name"].asText() == "Im Panel umbenannt" }
        setup.panel.down = true
        // The list stays, so that everybody still sees what they own and administrators can reach the settings.
        fun problem(login: Map<String, String> = alice) = setup.list(login)["problem"]?.textValue()
        eventually("Störung gemeldet") { problem() != null }; assertContains(problem()!!, "HTTP 503")
        assertEquals("Im Panel umbenannt", setup.list(alice)["servers"].single()["name"].asText())
        // What only the panel knows is missing instead of looking like zero or unlimited.
        for (unknown in listOf("address", "cpu", "disk", "backups", "usage")) assertTrue(setup.list(alice)["servers"].single()[unknown].isNull, unknown)
        assertEquals("unknown", setup.list(alice)["servers"].single()["state"].asText()); assertEquals(1, setup.list(alice)["used"]["servers"].asInt()); assertTrue(setup.list()["gone"].isEmpty)
        assertEquals("Das Panel meldet einen Fehler (HTTP 503).", setup.call(502, "POST", "/servers/$id/power", mapOf("signal" to "start"), alice)["error"].asText())
        val asked = setup.panel.requests.size; repeat(10) { setup.list(alice) }; assertTrue(setup.panel.requests.size - asked <= 1, "Eine Störung wird nicht bei jeder Anfrage neu geprüft")
        setup.panel.down = false; eventually("wieder da") { problem() == null }; setup.panel.close()
        eventually("nicht erreichbar") { problem(setup.admin)?.contains("nicht erreichbar") == true }; assertFalse("127.0.0.1" in setup.list(alice).toString())
        setup.call(200, "GET", "/admin")
    }
    @Test fun `a slow panel holds up nobody who does not need it`() = installed { setup ->
        fun listed() = setup.panel.requests.count { it.startsWith("GET /api/client?") }
        val answer = CountDownLatch(1); setup.panel.held = answer; val before = listed()
        Executors.newCachedThreadPool().use { people ->
            val first = people.submit(Callable { setup.list() })
            try {
                eventually("Panel gefragt") { listed() > before }
                // Together one more than there are processor cores, but below the limit of the web interface.
                val others = List(Runtime.getRuntime().availableProcessors().coerceAtMost(50)) { people.submit(Callable { setup.list() }) }
                repeat(20) { setup.web.expect(200, "GET", "/api/auth/session", headers = setup.admin); Thread.sleep(25) }
                assertTrue((others + first).none { it.isDone }); answer.countDown()
                for (person in others + first) assertEquals(true, person.get(10, TimeUnit.SECONDS)["connected"].asBoolean())
                // A second question is fine: on a slow computer the first answer may already be too old.
                assertTrue(listed() - before <= 2, "Alle Wartenden teilen sich eine Antwort")
            } finally { setup.panel.held = null; answer.countDown() }
        }
    }
    private companion object { const val API = "/api/plugins/pelican" }
}
