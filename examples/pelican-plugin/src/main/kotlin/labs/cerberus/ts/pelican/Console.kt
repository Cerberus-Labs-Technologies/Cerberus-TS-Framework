package labs.cerberus.ts.pelican

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

internal data class ConsoleLine(val number: Long, val text: String)
/** [epoch] changes when the lines start over; a browser that knows an older one replaces what it shows. */
internal data class ConsoleView(val epoch: Int, val lines: List<ConsoleLine>, val connected: Boolean, val state: String?, val usage: Usage?, val eula: Boolean, val problem: String?)

/**
 * One connection per server to its node, shared by everyone who is watching and closed when nobody has asked for a minute.
 * The panel hands out at most five console tickets per server and minute, so a lost connection waits before it tries again.
 * Java 21 sometimes keeps quiet about a connection that ends right after a message. Then only the third [ping] fails.
 */
internal class Consoles(private val http: HttpClient, private val panel: () -> Panel, private val changed: () -> Unit,
    private val idle: Duration = Duration.ofSeconds(60), private val pause: Duration = Duration.ofSeconds(15),
    private val ping: Duration = Duration.ofSeconds(5)) : AutoCloseable {
    private val links = ConcurrentHashMap<String, Link>()
    private val worker = Executors.newVirtualThreadPerTaskExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("cerberus-pelican-console").factory())
    init { timer.scheduleWithFixedDelay({ runCatching { links.values.forEach(Link::maintain) } }, 1, 1, TimeUnit.SECONDS) }

    /** Keeps the connection open for another while, opening it if needed. */
    fun watch(uuid: String) { links.computeIfAbsent(uuid, ::Link).watch() }
    fun view(uuid: String, epoch: Int, after: Long): ConsoleView = links.computeIfAbsent(uuid, ::Link).let { it.watch(); it.view(epoch, after) }
    /** State and usage of servers that are being watched right now; fresher than what the panel caches. */
    fun live(uuid: String): Pair<String, Usage?>? = links[uuid]?.live()
    fun close(uuid: String) { links.remove(uuid)?.close() }
    fun closeAll() { links.keys.toList().forEach(::close) }
    override fun close() { timer.shutdownNow(); closeAll(); worker.shutdownNow() }

    private inner class Link(private val uuid: String) : WebSocket.Listener {
        private val mapper = jacksonObjectMapper()
        private val lines = ArrayDeque<ConsoleLine>()
        private val connecting = AtomicBoolean()
        private val partial = StringBuilder()
        private var number = 0L
        private var epoch = 1
        private var socket: WebSocket? = null
        private var sending: CompletableFuture<*> = CompletableFuture.completedFuture(null)
        private var ready = false
        private var state: String? = null
        private var usage: Usage? = null
        private var eula = false
        private var problem: String? = null
        private var closed = false
        @Volatile private var watched = System.nanoTime()
        private var attempted = 0L
        private var pinged = System.nanoTime()

        fun watch() { watched = System.nanoTime(); connect() }
        @Synchronized fun live() = state?.takeIf { ready }?.let { it to usage }
        @Synchronized fun view(knownEpoch: Int, after: Long) = ConsoleView(epoch, if (knownEpoch == epoch) lines.filter { it.number > after } else lines.toList(),
            ready, state, usage, eula, problem)
        fun maintain() {
            val now = System.nanoTime()
            if (now - watched > idle.toNanos()) { if (links.remove(uuid, this)) close(); return }
            val open = synchronized(this) { socket?.takeIf { ready && now - pinged > ping.toNanos() }?.also { pinged = now } }
            if (open != null) open.sendPing(ByteBuffer.allocate(0)).whenComplete { _, error -> if (error != null) lost(open, null) }
            connect()
        }
        private fun connect() {
            synchronized(this) {
                val now = System.nanoTime()
                if (closed || socket != null || attempted != 0L && now - attempted < pause.toNanos() || !connecting.compareAndSet(false, true)) return
                attempted = now
            }
            try { worker.execute {
                try {
                    val current = panel(); val ticket = current.console(uuid)
                    // The node accepts only connections that come from the panel's own page.
                    val opened = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).header("Origin", current.origin).buildAsync(URI(ticket.socket), this).get(15, TimeUnit.SECONDS)
                    val keep = synchronized(this) { if (closed) false else { socket = opened; sending = CompletableFuture.completedFuture(null); ready = false; partial.clear(); true } }
                    if (keep) send(opened, "auth", ticket.token) else opened.abort()
                } catch (e: PanelException) { fail(e.message) }
                catch (_: Exception) { fail("Die Konsole des Server-Nodes ist nicht erreichbar.") }
                finally { connecting.set(false) }
            } } catch (_: RejectedExecutionException) { connecting.set(false) }
        }
        /** One after the other: the socket refuses a message while the one before still counts as being sent, even if the node has already answered it. */
        private fun send(target: WebSocket, event: String, vararg arguments: String) {
            val message = mapper.writeValueAsString(mapOf("event" to event, "args" to arguments.toList()))
            synchronized(this) {
                sending = sending.handle { _, _ -> }.thenCompose { target.sendText(message, true) }.whenComplete { _, error -> if (error != null) lost(target, null) }
            }
        }
        @Synchronized private fun fail(message: String?) { problem = message }
        private fun lost(target: WebSocket, message: String?) {
            synchronized(this) { if (socket !== target) return; socket = null; ready = false; if (!closed) problem = message ?: "Die Verbindung zur Konsole ist abgebrochen und wird neu aufgebaut." }
            target.abort()
        }
        override fun onText(target: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            val message = synchronized(this) {
                if (socket != null && socket !== target) return null
                if (partial.length + data.length > MAXIMUM_MESSAGE) partial.clear() else partial.append(data)
                if (!last) null else partial.toString().also { partial.clear() }
            }
            if (message != null) runCatching { receive(target, message) }
            target.request(1)
            return null
        }
        private fun receive(target: WebSocket, message: String) {
            val node = mapper.readTree(message); val arguments = node.path("args").map { it.asText() }
            when (node.path("event").asText()) {
                "auth success" -> {
                    // A renewed ticket is answered the same way, but the lines simply continue.
                    val first = synchronized(this) { val fresh = !ready; if (fresh) { lines.clear(); epoch++; eula = false }; ready = true; problem = null; fresh }
                    if (first) { send(target, "send logs"); send(target, "send stats") }
                }
                "console output", "install output" -> add(arguments, false)
                "daemon message", "daemon error" -> add(arguments, true)
                "status" -> { synchronized(this) { state = arguments.firstOrNull(); if (state == "running") eula = false; if (state == "offline") usage = usage?.copy(state = "offline", memory = 0, cpu = 0.0, uptime = 0) }; changed() }
                "stats" -> mapper.readTree(arguments.firstOrNull() ?: return).let { synchronized(this) {
                    usage = Usage(it.path("state").asText(state ?: "offline"), it.path("memory_bytes").asLong(), it.path("cpu_absolute").asDouble(), it.path("disk_bytes").asLong(), it.path("uptime").asLong())
                } }
                "token expiring", "token expired" -> try { worker.execute {
                    try { send(target, "auth", panel().console(uuid).token) } catch (e: PanelException) { lost(target, e.message) }
                } } catch (_: RejectedExecutionException) {}
                "jwt error" -> lost(target, null)
                "install completed", "backup completed", "backup restore completed", "deleted" -> changed()
            }
        }
        @Synchronized private fun add(arguments: List<String>, fromNode: Boolean) {
            for (line in arguments.flatMap { it.split('\n') }) {
                val text = plain(line).take(4096)
                if (fromNode && text.isBlank()) continue
                if (state != "running" && text.contains(EULA, ignoreCase = true)) eula = true
                lines.addLast(ConsoleLine(++number, text))
                while (lines.size > KEPT_LINES) lines.removeFirst()
            }
        }
        @Synchronized fun eulaAccepted() { eula = false }
        override fun onClose(target: WebSocket, status: Int, reason: String): CompletionStage<*>? { lost(target, null); return null }
        override fun onError(target: WebSocket, error: Throwable) = lost(target, null)
        fun close() { val open = synchronized(this) { closed = true; ready = false; socket.also { socket = null } }; open?.abort() }
    }
    fun eulaAccepted(uuid: String) { links[uuid]?.eulaAccepted() }

    companion object {
        const val KEPT_LINES = 500
        private const val MAXIMUM_MESSAGE = 1024 * 1024
        private const val EULA = "you need to agree to the eula"
        private val ESCAPES = Regex("\u001B(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)?|[@-Z\\\\^_])")
        /** Terminal colours and cursor movement mean nothing in a browser. */
        fun plain(line: String) = line.replace(ESCAPES, "").filter { it == '\t' || !it.isISOControl() }
    }
}
