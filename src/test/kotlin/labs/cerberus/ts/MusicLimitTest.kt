package labs.cerberus.ts

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import labs.cerberus.ts.music.*
import labs.cerberus.ts.service.*
import labs.cerberus.ts.voice.*
import labs.cerberus.ts.web.WebMusicApi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.*
import kotlin.test.*

class MusicLimitTest {
    @TempDir lateinit var directory: Path
    private val mapper = jacksonObjectMapper()
    private class Voice : VoiceConnection {
        override var isConnected = true
        override val clientId = 42
        override var paused = false
        override val bufferedPackets = 0
        override fun move(channelId: Int, password: String?) {}
        override fun sendOpus(packet: ByteArray) {}
        override fun clearAudio() {}
        override fun onOpus(listener: (Int, ByteArray) -> Unit) = AutoCloseable {}
        override fun privateMessage(clientId: Int, message: String) {}
        override fun close() { isConnected = false }
    }
    private val voices = CopyOnWriteArrayList<Voice>()
    private val provider = object : VoiceProvider {
        override val id = "limit-fixture"
        override fun connect(host: String, port: Int, identity: String, nickname: String, password: String?) = Voice().also { voices += it }
    }
    @Test fun `lowering keeps existing and disconnected allocations and raising permits external bots immediately`() {
        MusicService(directory, MusicConfig(maxBots = 2), provider, directory.resolve("settings.json")).use { music ->
            assertEquals(2, music.limits().maxBots)
            music.create("local", "localhost", 9987, 1)
            music.create("remote", "ts.example.org", 9999, 0)
            music.bot("local").volume(17); music.bot("local").pause()
            voices[1].isConnected = false
            assertEquals(MusicLimits(1, 2), music.setMaxBots(1))
            assertTrue(music.bot("local").status().connected)
            assertTrue(music.bot("local").status().paused)
            assertEquals(17, music.bot("local").status().volume)
            assertFailsWith<MusicBotLimitException> { music.create("blocked", "elsewhere", 9987, 0) }
            assertEquals(2, voices.size) // Rejection occurs before opening a voice connection.
            music.remove("remote")
            assertFailsWith<MusicBotLimitException> { music.create("blocked", "elsewhere", 9987, 0) }
            music.setMaxBots(3)
            music.create("new", "elsewhere", 9987, 0)
            assertEquals(2, music.limits().allocatedBots)
        }
        MusicService(directory, MusicConfig(maxBots = 1), provider, directory.resolve("settings.json")).use {
            assertEquals(MusicLimits(3, 0), it.limits()) // Saved override wins over the startup default.
        }
        // Guess the Year shares the media directory but constructs a private one-bot service.
        MusicService(directory, MusicConfig(maxBots = 1), provider).use {
            assertEquals(1, it.limits().maxBots)
            it.create("quiz", "localhost", 9987, 0)
            assertFailsWith<MusicBotLimitException> { it.create("extra", "localhost", 9987, 0) }
            it.setMaxBots(2) // Private runtime changes do not overwrite the framework's saved setting.
        }
        MusicService(directory, MusicConfig(maxBots = 1), provider, directory.resolve("settings.json")).use {
            assertEquals(3, it.limits().maxBots)
        }
    }
    @Test fun `invalid values and failed persistence leave the live limit intact`() {
        MusicService(directory, MusicConfig(maxBots = 6), provider, directory.resolve("settings.json")).use { music ->
            for (value in listOf(0, -1, 33, Int.MAX_VALUE)) assertFailsWith<IllegalArgumentException> { music.setMaxBots(value) }
            assertFalse(Files.exists(directory.resolve("settings.json")))
            Files.createDirectories(directory.resolve("settings.json")) // Cannot atomically replace a directory with a file.
            assertFailsWith<java.io.IOException> { music.setMaxBots(8) }
            assertEquals(6, music.limits().maxBots)
            Files.list(directory).use { assertEquals(listOf("settings.json"), it.map { file -> file.fileName.toString() }.toList()) }
        }
    }
    @Test fun `competing creates cannot exceed the updated limit`() {
        MusicService(directory, MusicConfig(maxBots = 6), provider, directory.resolve("settings.json")).use { music ->
            music.setMaxBots(2)
            Executors.newVirtualThreadPerTaskExecutor().use { workers ->
                val start = CountDownLatch(1)
                val attempts = (1..12).map { index -> workers.submit<Boolean> {
                    start.await()
                    try { music.create("bot$index", "localhost", 9987, 0); true } catch (_: MusicBotLimitException) { false }
                } }
                start.countDown()
                assertEquals(2, attempts.count { it.get(5, TimeUnit.SECONDS) })
                assertEquals(2, voices.size)
            }
        }
    }
    @Test fun `settings HTTP validates strict integers and respects read and music plugin token scopes`() {
        val tokens = TokenService(directory.resolve("tokens.json"))
        MusicService(directory.resolve("music"), MusicConfig(maxBots = 6), provider, directory.resolve("music/settings.json")).use { music ->
            RestService(tokens).use { rest ->
                WebMusicApi(music, rest).use {
                    rest.start(InetSocketAddress("127.0.0.1", 0))
                    val admin = tokens.generate(setOf("GET /api/web/*", "PUT /api/web/music/settings"))
                    val read = tokens.generate(setOf("GET /api/web/*"))
                    val plugin = tokens.generate(setOf("GET /api/web/*", "PUT /api/plugins/music/*"))
                    HttpClient.newHttpClient().use { client ->
                        fun request(method: String, body: String? = null, token: String? = admin) = client.send(
                            HttpRequest.newBuilder(URI("http://127.0.0.1:${rest.port}/api/web/music/settings"))
                                .apply { token?.let { header("Authorization", "Bearer $it") } }
                                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString())
                        assertEquals(401, request("GET", token = null).statusCode())
                        assertEquals(200, request("GET", token = read).statusCode())
                        for (token in listOf(null, read, plugin)) assertEquals(401, request("PUT", """{"maxBots":8}""", token).statusCode())
                        for (body in listOf("{}", "null", "[]", """{"maxBots":null}""", """{"maxBots":0}""", """{"maxBots":33}""",
                            """{"maxBots":2.5}""", """{"maxBots":2.0}""", """{"maxBots":"8"}""", """{"maxBots":true}""",
                            """{"maxBots":99999999999999999999999999}""", """{"maxBots":8,"other":1}""", """{"maxBots":8} {}""")) {
                            assertEquals(400, request("PUT", body).statusCode(), body)
                            assertEquals(6, music.limits().maxBots)
                        }
                        for (value in listOf(1, 32, 8)) {
                            val response = request("PUT", """{"maxBots":$value}""")
                            assertEquals(200, response.statusCode(), response.body())
                            assertEquals(value, mapper.readTree(response.body())["maxBots"].intValue())
                        }
                        assertTrue(request("GET").headers().firstValue("Cache-Control").orElse("").contains("no-store"))
                    }
                }
            }
        }
        MusicService(directory.resolve("music"), MusicConfig(maxBots = 4), provider, directory.resolve("music/settings.json")).use { assertEquals(8, it.limits().maxBots) }
    }
}
