package labs.cerberus.ts

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.music.*
import labs.cerberus.ts.plugin.PluginManager
import labs.cerberus.ts.query.*
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import labs.cerberus.ts.voice.*
import labs.cerberus.ts.web.WebInterfaceService
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.*
import kotlin.test.*

/** Real plugin JAR, scoped HTTP and new services/classloaders across each simulated framework restart. */
class MusicPersistenceTest {
    @TempDir lateinit var directory: Path
    private val mapper = jacksonObjectMapper()
    private val channels = ConcurrentHashMap<String, Int>()
    private val passwords = ConcurrentHashMap<String, String>()
    private data class Target(val host: String, val port: Int, val password: String?)
    private val targets = ConcurrentHashMap<String, Target>()
    private val packets = ConcurrentHashMap.newKeySet<String>()
    private val fail = ConcurrentHashMap.newKeySet<String>()
    private val block = AtomicBoolean()
    private val connecting = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        var satisfied = condition()
        while (!satisfied && System.nanoTime() < deadline) { Thread.sleep(20); satisfied = condition() }
        assertTrue(satisfied)
    }
    private fun prepare() {
        val ffmpeg = System.getenv("CERBERUS_TEST_FFMPEG")
        assumeTrue(!ffmpeg.isNullOrBlank(), "Set CERBERUS_TEST_FFMPEG for restart playback integration")
        Files.createDirectories(directory.resolve("plugins"))
        Files.copy(Path.of(System.getProperty("cerberus.music.jar")), directory.resolve("plugins/music.jar"))
        val files = Files.createDirectories(directory.resolve("music/files"))
        val pcm = ByteArray(48000 * 4 * 30)
        AudioInputStream(ByteArrayInputStream(pcm), AudioFormat(48000f, 16, 2, true, false), pcm.size.toLong() / 4).use {
            AudioSystem.write(it, AudioFileFormat.Type.WAVE, files.resolve("start.wav").toFile())
        }
    }
    private inner class Session : AutoCloseable {
        val events = EventBus()
        val server = TeamSpeakServer(ConnectionConfig(password = "fixture"), events) {
            object : QueryConnection {
                override var isOpen = true
                override val supportsNotifications = false
                override fun execute(command: QueryCommand) = QueryResponse(when (command.name) {
                    "version" -> listOf(mapOf("version" to "6.0.0-beta14"))
                    "whoami" -> listOf(mapOf("client_id" to "1", "virtualserver_id" to "1"))
                    "serverinfo" -> listOf(mapOf("virtualserver_port" to "24871"))
                    else -> emptyList()
                }, QueryError(0, "ok"))
                override fun onNotification(listener: (QueryNotification) -> Unit) = AutoCloseable {}
                override fun onDisconnect(listener: (Throwable?) -> Unit) = AutoCloseable {}
                override fun close() { isOpen = false }
            }
        }
        val music = MusicService(directory.resolve("music"), MusicConfig(ffmpeg = System.getenv("CERBERUS_TEST_FFMPEG")), object : VoiceProvider {
            override val id = "restart-fixture"
            override fun connect(host: String, port: Int, identity: String, nickname: String, password: String?): VoiceConnection {
                if (nickname == "Denied") throw java.io.IOException("VOICE_PASSWORD_REJECTED")
                check(nickname !in fail) { "Fixture connection failed" }
                targets[nickname] = Target(host, port, password)
                if (block.get()) { connecting.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
                return object : VoiceConnection {
                    override var isConnected = true
                    override val clientId = 42
                    override var paused = false
                    override val bufferedPackets = 0
                    override fun move(channelId: Int, password: String?) { channels[nickname] = channelId; passwords[nickname] = password ?: "" }
                    override fun sendOpus(packet: ByteArray) { packets += nickname; Thread.sleep(20) }
                    override fun clearAudio() {}
                    override fun onOpus(listener: (Int, ByteArray) -> Unit) = AutoCloseable {}
                    override fun privateMessage(clientId: Int, message: String) {}
                    override fun close() { isConnected = false }
                }
            }
        }, directory.resolve("music/settings.json"))
        val rest = RestService(tokenRegistry)
        val web = WebInterfaceService(rest, emptyMap())
        val services = Services().apply {
            register(EventBus::class.java, events); register(TeamSpeakServer::class.java, server)
            register(CommandService::class.java, CommandService(server, PermissionService(directory.resolve("permissions.json"))))
            register(RestService::class.java, rest); register(WebInterfaceService::class.java, web)
            register(MusicService::class.java, music)
        }
        val manager = PluginManager(services, directory.resolve("data"))
        val client = HttpClient.newHttpClient()
        private val token: String
        private val read: String
        init {
            // RestService must share the token registry used to sign these scoped requests.
            server.connect()
            manager.load(directory.resolve("plugins")); manager.enable()
            rest.start(InetSocketAddress("127.0.0.1", 0))
            token = tokenRegistry.generate(setOf("GET /api/plugins/music/*", "POST /api/plugins/music/*", "DELETE /api/plugins/music/*"))
            read = tokenRegistry.generate(setOf("GET /api/plugins/music/*"))
        }
        fun request(method: String, path: String, body: String? = null, readOnly: Boolean = false): HttpResponse<String> = client.send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:${rest.port}/api/plugins/music$path"))
                .timeout(java.time.Duration.ofSeconds(15)).header("Authorization", "Bearer ${if (readOnly) read else token}")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
        fun post(path: String, body: String) = request("POST", path, body).also { assertEquals(200, it.statusCode(), it.body()) }
        fun bots() = mapper.readTree(request("GET", "/bots").body())
        override fun close() { manager.close(); music.close(); web.close(); rest.close(); server.close(); client.close() }
    }
    // Each session installs its own registry, as a real framework instance does.
    private lateinit var tokenRegistry: TokenService
    private fun session(): Session {
        tokenRegistry = TokenService(directory.resolve("tokens.json"))
        return Session()
    }
    @Test fun `lowered limit preserves running permanent external bots and restores excess profiles with actionable errors`() {
        prepare()
        session().use { s ->
            s.post("/bots", """{"id":"local","channelId":7,"nickname":"Local","permanent":true,"startSource":"start.wav"}""")
            s.post("/bots", """{"id":"remote","channelId":0,"nickname":"Remote","externalServer":{"host":"ts.example.org"},"permanent":true,"startSource":"start.wav"}""")
            eventually { "Local" in packets && "Remote" in packets }
            s.music.setMaxBots(1)
            assertEquals(2, s.music.list().size)
            assertTrue(s.music.list().all { it.connected && it.current == "start.wav" })
            assertEquals(409, s.request("POST", "/bots/local/actions", """{"action":"connect"}""").statusCode())
            assertTrue(s.music.list().all { it.connected && it.current == "start.wav" })
            assertEquals(409, s.request("POST", "/bots", """{"id":"guest","channelId":7}""").statusCode())
        }
        session().use { s ->
            eventually { s.bots().any { it["error"].asText().contains("Musik-Bot-Anzahl (1)") } }
            assertEquals(1, s.music.list().size)
            assertEquals(2, s.bots().size())
            assertEquals(1, s.music.limits().maxBots)
            val pending = s.bots().single { !it["connected"].asBoolean() }["id"].asText()
            s.music.setMaxBots(2)
            eventually { s.request("POST", "/bots/$pending/actions", """{"action":"connect"}""").statusCode() == 200 }
            eventually { s.music.list().all { it.connected && it.current == "start.wav" } }
            assertEquals(2, s.music.list().size)
        }
    }

    @Test fun `permanent bot restores its channel credentials volume and configured source after full restart`() {
        prepare()
        session().use { s ->
            s.post("/bots", """{"id":"radio","channelId":7,"nickname":"Radio","channelPassword":"channel-secret","permanent":true,"startSource":"start.wav"}""")
            s.post("/bots", """{"id":"guest","channelId":7,"nickname":"Guest"}""")
            s.post("/bots/radio/actions", """{"action":"move","channelId":9,"channelPassword":"new-secret"}""")
            s.post("/bots/radio/actions", """{"action":"volume","volume":17}""")
            s.post("/bots/radio/actions", """{"action":"stop"}""")
            val bots = s.bots()
            assertTrue(bots.first { it["id"].asText() == "radio" }["permanent"].asBoolean())
            assertFalse(bots.toString().contains("secret"))
            val saved = mapper.readTree(Files.readString(directory.resolve("data/music/bots.json")))["bots"]
            assertEquals(listOf("radio"), saved.map { it["id"].asText() })
            packets.clear()
        }
        session().use { s ->
            eventually { s.music.list().size == 1 && s.music.bot("radio").status().current == "start.wav" && "Radio" in packets }
            assertEquals(9, channels["Radio"]); assertEquals("new-secret", passwords["Radio"])
            assertEquals(17, s.music.bot("radio").status().volume)
            assertEquals(listOf("radio"), s.bots().map { it["id"].asText() })
            eventually { s.request("DELETE", "/bots/radio").statusCode() == 204 }
        }
        session().use { s -> assertTrue(s.bots().isEmpty); assertTrue(s.music.list().isEmpty()) }
    }
    @Test fun `external bots preserve independent server credentials default channel and playback across restart`() {
        prepare()
        session().use { s ->
            s.post("/bots", """{"id":"local","channelId":7,"nickname":"Local","permanent":true}""")
            s.post("/bots", """{"id":"remote","channelId":18,"nickname":"Remote","channelPassword":"channel-secret","externalServer":{"host":"ts.example.org","port":10089,"password":"server-secret"},"permanent":true,"startSource":"start.wav","volume":19}""")
            s.post("/bots", """{"id":"lobby","channelId":0,"nickname":"Lobby","externalServer":{"host":"2001:db8::1","port":9999},"permanent":true}""")
            s.post("/bots", """{"id":"guest","channelId":0,"nickname":"Guest","externalServer":{"host":"guest.example.org"}}""")
            assertEquals(Target("localhost", 24871, System.getenv("CERBERUS_VOICE_PASSWORD")), targets["Local"])
            assertEquals(Target("ts.example.org", 10089, "server-secret"), targets["Remote"])
            assertEquals(Target("guest.example.org", 9987, null), targets["Guest"])
            assertFalse(channels.containsKey("Lobby")) // No move to channel 0, keep the login channel.
            assertFalse(channels.containsKey("Guest"))
            s.post("/bots/remote/actions", """{"action":"move","channelId":23,"channelPassword":"moved-secret"}""")
            assertEquals(400, s.request("POST", "/bots/remote/actions", """{"action":"move","channelId":0}""").statusCode())
            s.post("/bots/remote/actions", """{"action":"connect"}""")
            assertEquals(Target("ts.example.org", 10089, "server-secret"), targets["Remote"])
            val remote = s.bots().first { it["id"].asText() == "remote" }
            assertTrue(remote["external"].asBoolean())
            assertEquals("ts.example.org", remote["server"]["host"].asText())
            assertTrue(remote["server"]["passwordConfigured"].asBoolean())
            assertFalse(s.bots().toString().contains("secret"))
            val file = directory.resolve("data/music/bots.json")
            assertFalse(Files.readString(file).contains("guest.example.org"))
            if (Files.getFileStore(file).supportsFileAttributeView("posix"))
                assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
            targets.clear(); packets.clear(); channels.clear()
        }
        session().use { s ->
            eventually { s.music.list().size == 3 && "Remote" in packets }
            assertEquals(Target("ts.example.org", 10089, "server-secret"), targets["Remote"])
            assertEquals(Target("2001:db8::1", 9999, null), targets["Lobby"])
            assertEquals(Target("localhost", 24871, System.getenv("CERBERUS_VOICE_PASSWORD")), targets["Local"])
            assertFalse(targets.containsKey("Guest"))
            assertFalse(channels.containsKey("Lobby"))
            assertEquals(23, channels["Remote"]); assertEquals("moved-secret", passwords["Remote"])
            assertEquals(19, s.music.bot("remote").status().volume)
            assertEquals("start.wav", s.music.bot("remote").status().current)
            assertFalse(s.bots().toString().contains("secret"))
        }
    }
    @Test fun `external creation is validated authorized and independent of the main query connection`() {
        prepare()
        session().use { s ->
            val remote = """{"id":"remote","channelId":0,"externalServer":{"host":"ts.example.org","password":"secret"}}"""
            assertEquals(401, s.request("POST", "/bots", remote, readOnly = true).statusCode())
            for (target in listOf(
                """{"host":"https://ts.example.org"}""", """{"host":"ts.example.org:9987"}""",
                """{"host":""}""", """{"host":"ts.example.org","port":0}""",
                """{"host":"ts.example.org","port":65536}""", """{"host":"ts.example.org","password":"bad\npassword"}"""
            )) assertEquals(400, s.request("POST", "/bots", """{"id":"bad","channelId":0,"externalServer":$target}""").statusCode())
            val invalid = mapper.readTree(remote) as com.fasterxml.jackson.databind.node.ObjectNode
            invalid.put("channelId", -1)
            assertEquals(400, s.request("POST", "/bots", invalid.toString()).statusCode())
            invalid.put("channelId", 0).put("channelPassword", "secret")
            assertEquals(400, s.request("POST", "/bots", invalid.toString()).statusCode())
            assertEquals(400, s.request("POST", "/video", remote).statusCode())
            assertTrue(targets.isEmpty())
            val rejected = s.request("POST", "/bots", """{"id":"denied","nickname":"Denied","channelId":0,"externalServer":{"host":"ts.example.org","password":"private-password"}}""")
            assertEquals(502, rejected.statusCode())
            assertTrue(rejected.body().contains("Server-Passwort wurde abgelehnt"))
            assertFalse(rejected.body().contains("private-password"))
            assertTrue(s.bots().isEmpty)
            s.server.close()
            s.post("/bots", remote)
            assertEquals(Target("ts.example.org", 9987, "secret"), targets["Cerberus Music remote"])
            assertTrue(s.music.bot("remote").status().connected)
            assertFalse(s.bots().toString().contains("secret"))
        }
    }
    @Test fun `existing bots can become permanent and temporary without interrupting playback`() {
        prepare()
        session().use { s ->
            s.post("/bots", """{"id":"radio","channelId":7,"nickname":"Radio"}""")
            assertEquals(401, s.request("POST", "/bots/radio/settings", """{"permanent":true}""", readOnly = true).statusCode())
            assertEquals(400, s.request("POST", "/bots/radio/settings", """{"permanent":true,"startSource":"bad\nsource"}""").statusCode())
            s.post("/bots/radio/settings", """{"permanent":true,"startSource":"start.wav"}""")
            assertNull(s.music.bot("radio").status().current) // Saving changes the next start, not current playback.
        }
        session().use { s ->
            eventually { s.music.list().size == 1 && s.music.bot("radio").status().current == "start.wav" }
            // Wait for startup work to release the write lock.
            eventually { s.request("POST", "/bots/radio/settings", """{"permanent":false,"startSource":"start.wav"}""").statusCode() == 200 }
            assertTrue(s.music.bot("radio").status().connected)
            assertEquals("start.wav", s.music.bot("radio").status().current)
            assertTrue(mapper.readTree(Files.readString(directory.resolve("data/music/bots.json")))["bots"].isEmpty)
        }
        session().use { s -> assertTrue(s.bots().isEmpty) }
    }
    @Test fun `startup reserves the write worker until saved bots are connected`() {
        prepare()
        session().use { s -> s.post("/bots", """{"id":"radio","channelId":7,"nickname":"Radio","permanent":true}""") }
        block.set(true)
        try {
            session().use { s ->
                assertTrue(connecting.await(5, TimeUnit.SECONDS))
                assertEquals(409, s.request("POST", "/bots", """{"id":"guest","channelId":7}""").statusCode())
                release.countDown()
                eventually { s.request("POST", "/bots/radio/settings", """{"permanent":true}""").statusCode() == 200 }
                assertEquals(listOf("radio"), s.music.list().map { it.id })
            }
        } finally { release.countDown() }
    }
    @Test fun `one failed startup preserves the profile and does not block another bot or manual retry`() {
        prepare()
        session().use { s ->
            s.post("/bots", """{"id":"broken","channelId":7,"nickname":"Broken","permanent":true}""")
            s.post("/bots", """{"id":"radio","channelId":9,"nickname":"Radio","permanent":true}""")
        }
        fail += "Broken"
        session().use { s ->
            eventually { s.music.list().size == 1 && s.bots().first { it["id"].asText() == "broken" }["error"].asText().contains("fehlgeschlagen") }
            val broken = s.bots().first { it["id"].asText() == "broken" }
            assertTrue(broken["permanent"].asBoolean()); assertFalse(broken["connected"].asBoolean())
            assertEquals(409, s.request("POST", "/bots", """{"id":"broken","channelId":7}""").statusCode())
            s.post("/bots/broken/actions", """{"action":"move","channelId":11,"channelPassword":"repaired-secret"}""")
            fail.clear()
            s.post("/bots/broken/actions", """{"action":"connect"}""")
            assertEquals(2, s.music.list().size)
            assertEquals(11, channels["Broken"])
            assertEquals("repaired-secret", passwords["Broken"])
            assertTrue(s.bots().first { it["id"].asText() == "broken" }["connected"].asBoolean())
        }
    }
}
