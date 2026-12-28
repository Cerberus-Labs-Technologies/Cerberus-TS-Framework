package labs.cerberus.ts

import com.sun.net.httpserver.HttpServer
import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.event.TextMessage
import labs.cerberus.ts.query.*
import labs.cerberus.ts.service.PermissionService
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class CommandQueueTest {
    private val threads = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    @AfterTest fun stop() { threads.shutdownNow() }
    private fun budget(interval: Long, window: Long) = CommandBudget(Duration.ofMillis(interval), window = Duration.ofMillis(window))
    private fun awaitTrue(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) { check(System.nanoTime() < end) { "Timeout: $what" }; Thread.sleep(2) }
    }

    @Test fun `a chat command overtakes waiting background commands`() {
        val queue = CommandQueue(budget(1000, 9000)); val order = CopyOnWriteArrayList<String>()
        repeat(5) { queue.run { order += "background" } }
        val waiting = (1..3).map { threads.submit { queue.run { order += "late" } } }
        awaitTrue("three waiting commands") { queue.waiting == 3 }
        repeat(4) { ChatPriority.run { queue.run { order += "chat" } } }
        assertEquals(List(5) { "background" } + List(4) { "chat" }, order)
        queue.close(); waiting.forEach { it.get(5, TimeUnit.SECONDS) }
    }

    @Test fun `only one command is under way at a time`() {
        val queue = CommandQueue(budget(0, 100)); val active = AtomicInteger(); val most = AtomicInteger()
        (1..8).map { number -> threads.submit { repeat(20) {
            val send = { queue.run { most.accumulateAndGet(active.incrementAndGet(), ::maxOf); Thread.yield(); active.decrementAndGet() } }
            if (number % 2 == 0) ChatPriority.run(send) else send()
        } } }.forEach { it.get(5, TimeUnit.SECONDS) }
        assertEquals(1, most.get())
    }

    @Test fun `continuous chat commands cannot starve background commands`() {
        val queue = CommandQueue(budget(20, 180)); val stop = AtomicInteger()
        val chat = (1..2).map { threads.submit { ChatPriority.run { while (stop.get() == 0) queue.run { } } } }
        Thread.sleep(300)
        threads.submit { queue.run { } }.get(3, TimeUnit.SECONDS)
        stop.set(1); chat.forEach { it.get(5, TimeUnit.SECONDS) }
    }

    @Test fun `closing releases waiting commands at once`() {
        val queue = CommandQueue(budget(60_000, 60_000)); queue.run { }
        val released = threads.submit<String> { queue.run { "released" } }
        awaitTrue("a waiting command") { queue.waiting == 1 }
        queue.close()
        assertEquals("released", released.get(1, TimeUnit.SECONDS))
    }

    @Test fun `an interrupted command leaves the queue`() {
        val queue = CommandQueue(budget(100, 900)); repeat(9) { ChatPriority.run { queue.run { } } }
        val first = CompletableFuture<Throwable?>()
        val thread = Thread.ofPlatform().daemon().start { first.complete(runCatching { ChatPriority.run { queue.run { } } }.exceptionOrNull()) }
        awaitTrue("the first command") { queue.waiting == 1 }
        val second = threads.submit<Int> { ChatPriority.run { queue.run { 2 } } }
        awaitTrue("the second command") { queue.waiting == 2 }
        thread.interrupt()
        assertIs<InterruptedException>(first.get(1, TimeUnit.SECONDS))
        assertEquals(2, second.get(3, TimeUnit.SECONDS)); assertEquals(0, queue.waiting)
    }

    private fun flooding() = QueryException(QueryError(524, "client is flooding"))
    @Test fun `a command refused for flooding is repeated once after a pause`() {
        val queue = CommandQueue(budget(10, 200)); val sent = mutableListOf<Long>()
        assertEquals("ok", queue.run { sent += System.nanoTime(); if (sent.size == 1) throw flooding(); "ok" })
        assertTrue(sent[1] - sent[0] >= 200_000_000, "repeated too early")
        var attempts = 0
        assertEquals(524, assertFailsWith<QueryException> { queue.run { attempts++; throw flooding() } }.error.id)
        assertEquals(2, attempts)
        attempts = 0
        assertFailsWith<QueryException> { queue.run { attempts++; throw QueryException(QueryError(2568, "denied")) } }
        assertEquals(1, attempts)
    }

    @Test fun `raw connections count into the shared budget from the login on`() {
        val interval = Duration.ofMillis(351)
        WireFixture { socket ->
            val reader = socket.getInputStream().bufferedReader(); val out = socket.getOutputStream()
            while (reader.readLine() != null) { out.write("error id=0 msg=ok\n".toByteArray()); out.flush() }
        }.use { fixture ->
            QueryConnections.open(ConnectionConfig(transport = QueryTransport.RAW, generation = ServerGeneration.TS3, host = "localhost",
                port = fixture.port, password = "x", minimumCommandInterval = interval)).use { connection ->
                ChatPriority.run { repeat(7) { connection.execute(command("version")) } }
            }
        }
        // 3150 / 351 = 8: a reconnect right now would have to wait.
        assertNull(CommandBudget.of("localhost", interval).tryBegin(chat = true, urgent = true))
    }

    @Test fun `web requests count twice and reserve nothing`() {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange ->
            val body = """{"status":{"code":0,"message":"ok"}}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong()); exchange.responseBody.use { it.write(body) }
        }
        http.start()
        try {
            WebQueryConnection(ConnectionConfig(transport = QueryTransport.HTTP, host = "127.0.0.1", port = http.address.port,
                apiKey = "x", minimumCommandInterval = Duration.ofMillis(352))).use { connection ->
                val budget = CommandBudget.of("127.0.0.1", Duration.ofMillis(704), chat = false)
                repeat(4) { assertEquals(0, budget.delay(chat = false, urgent = false)); connection.execute(command("version")) }
                assertTrue(budget.delay(chat = false, urgent = false) > 0)
            }
        } finally { http.stop(0) }
    }

    @Test fun `a chat command is answered before queued plugin queries`() = answeredFirst("whoami")
    @Test fun `an answer from a thread of the plugin is preferred too`() = answeredFirst("later")

    private fun answeredFirst(name: String) {
        val received = CopyOnWriteArrayList<String>(); val answered = CountDownLatch(1); val outputs = CompletableFuture<java.io.OutputStream>()
        WireFixture { socket ->
            val reader = socket.getInputStream().bufferedReader(); val out = socket.getOutputStream()
            while (true) {
                val query = (reader.readLine() ?: break).substringBefore(' '); received += query
                val row = when (query) {
                    "version" -> "version=3.13.7\n"
                    "whoami" -> "client_id=1 virtualserver_id=1\n"
                    "clientinfo" -> "client_unique_identifier=uid client_nickname=Guest client_servergroups=8\n"
                    else -> ""
                }
                synchronized(out) { out.write("${row}error id=0 msg=ok\n".toByteArray()); out.flush() }
                outputs.complete(out)
                if (query == "sendtextmessage") answered.countDown()
            }
        }.use { fixture ->
            val events = EventBus(); val directory = Files.createTempDirectory("chat-latency-")
            var skipped = 0L
            val budget = CommandBudget(Duration.ofMillis(1000), window = Duration.ofMillis(9000), clock = { System.nanoTime() + skipped })
            TeamSpeakServer(ConnectionConfig(transport = QueryTransport.RAW, generation = ServerGeneration.TS3, password = "x"), events) {
                val socket = java.net.Socket("localhost", fixture.port)
                StreamQueryConnection(socket.getInputStream(), socket.getOutputStream(), Duration.ofSeconds(5), budget, socket::close)
            }.use { server ->
                // Nobody can chat before the login is complete, so it may use every place.
                assertTimeoutPreemptively(Duration.ofSeconds(3)) { server.connect() }
                skipped = TimeUnit.SECONDS.toNanos(9); received.clear()
                val commands = CommandService(server, PermissionService(directory.resolve("permissions.json"))).apply { installBuiltins() }
                commands.register("later") { context -> threads.submit { context.reply("Done") } }
                events.subscribe<TextMessage> { commands.handle(it) }
                repeat(2) { threads.submit { runCatching { repeat(5) { server.execute(command("clientlist")) } } } }
                awaitTrue("the background share is used up") { received.size == 5 }
                outputs.get().let { out -> synchronized(out) {
                    out.write("notifytextmessage targetmode=1 msg=!$name invokerid=5 invokername=Guest invokeruid=uid\n".toByteArray()); out.flush() } }
                assertTrue(answered.await(3, TimeUnit.SECONDS), "no answer while plugin queries wait: $received")
                assertEquals(List(5) { "clientlist" } + listOf("clientinfo", "clientinfo", "sendtextmessage"), received)
            }
        }
    }
}
