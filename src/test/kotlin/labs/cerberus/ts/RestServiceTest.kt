package labs.cerberus.ts

import labs.cerberus.ts.service.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.net.URI
import java.net.InetSocketAddress
import java.net.http.*
import java.time.Duration
import java.util.concurrent.*
import kotlin.test.*

class RestServiceTest {
    @TempDir lateinit var directory: Path
    @Test fun `REST requires scoped bearer tokens and unregisters plugin routes`() {
        val tokens = TokenService(directory.resolve("tokens.json"))
        val token = tokens.generate(setOf("GET /hello", "POST /hello"))
        RestService(tokens).use { rest ->
            val handle = rest.route("GET", "/hello") { RestResponse(body = mapOf("hello" to "world")) }
            rest.start(InetSocketAddress("127.0.0.1", 0))
            HttpClient.newHttpClient().use { client ->
                val uri = URI("http://127.0.0.1:${rest.port}/hello")
                fun get(key: String?) = client.send(HttpRequest.newBuilder(uri).apply {
                    key?.let { header("Authorization", "Bearer $it") }
                }.build(), HttpResponse.BodyHandlers.ofString())
                assertEquals(401, get(null).statusCode())
                assertEquals(401, get("invalid").statusCode())
                assertEquals(200, get(token).statusCode())
                assertEquals("{\"hello\":\"world\"}", get(token).body())
                handle.close()
                assertEquals(404, get(token).statusCode())
                tokens.revoke(token)
                assertEquals(401, get(token).statusCode())
            }
        }
    }
    @Test fun `requests that wait while holding a lock leave room for all others`() {
        val answer = CountDownLatch(1); val waiting = Semaphore(0)
        RestService(TokenService(directory.resolve("tokens.json"))).use { rest ->
            // What plugins and libraries do. On Java 21 such a wait occupies the thread that carries a virtual one, and there is only one per core.
            rest.publicRoute("GET", "/wait") { synchronized(Any()) { waiting.release(); answer.await() }; RestResponse(body = "done", contentType = "text/plain") }
            rest.publicRoute("GET", "/other") { RestResponse(body = "here", contentType = "text/plain") }
            rest.start(InetSocketAddress("127.0.0.1", 0))
            HttpClient.newHttpClient().use { client ->
                fun request(path: String) = HttpRequest.newBuilder(URI("http://127.0.0.1:${rest.port}$path")).timeout(Duration.ofSeconds(30)).build()
                fun send(path: String) = client.sendAsync(request(path), HttpResponse.BodyHandlers.ofString())
                fun get(path: String) = send(path).get().let { it.statusCode() to it.body() }
                try {
                    val people = MutableList(63) { send("/wait") }
                    assertTrue(waiting.tryAcquire(63, 10, TimeUnit.SECONDS), "Nur ${waiting.availablePermits()} von 63 Anfragen wurden angenommen")
                    assertEquals(200 to "here", get("/other"))
                    people += send("/wait"); assertTrue(waiting.tryAcquire(10, TimeUnit.SECONDS))
                    assertEquals(503 to """{"error":"Busy"}""", get("/other"))
                    answer.countDown(); people.forEach { assertEquals("done", it.get().body()) }
                    // The place is given back just after the answer has left.
                    assertTrue((1..100).any { get("/other").first == 200 || run { Thread.sleep(20); false } })
                } finally { answer.countDown() }
            }
        }
    }
}
