package labs.cerberus.ts.query

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Marks the commands of the current thread as awaited by a person in the TeamSpeak chat. */
internal object ChatPriority {
    private val active = ThreadLocal.withInitial { false }
    val isActive: Boolean get() = active.get()
    fun <T> run(action: () -> T): T {
        val previous = active.get()
        active.set(true)
        try { return action() } finally { active.set(previous) }
    }
}

/**
 * Keeps below TeamSpeak's flood limit without a fixed pause. By default the server accepts ten commands within any
 * three seconds, counted per address, and locks the address out for ten minutes if refusals are ignored.
 * [interval] is the average distance: 350 ms allow nine commands per [window], and none of them has to wait for another.
 */
internal class CommandBudget(interval: Duration, chat: Boolean = true, window: Duration = WINDOW,
    private val clock: () -> Long = System::nanoTime) {
    internal class Use(val chat: Boolean) { internal var at = 0L }

    private val pace = interval.toNanos()
    private val commands = if (pace == 0L) Int.MAX_VALUE else (window.toNanos() / pace).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    private val window = maxOf(window.toNanos(), pace)
    /** Places that background commands may take at once; the others stay free for chat commands. */
    private val share = if (chat) commands - (commands * 4L / 9).toInt() else commands
    private val used = ArrayDeque<Use>()
    private var lastBackground = 0L
    private var pausedUntil: Long? = null
    /** After this time a waiting background command is treated like a chat command, so that it is never starved. */
    val patience: Long get() = window

    /** Takes a place, or returns null while [delay] is positive. The caller reports the answer to [end]. */
    @Synchronized fun tryBegin(chat: Boolean, urgent: Boolean): Use? {
        if (delay(chat, urgent) > 0) return null
        val now = clock()
        if (!chat) lastBackground = now
        return Use(chat).also { it.at = now; if (pace > 0) used.addLast(it) }
    }

    /** The server received the command at some time before its answer, so only the answer starts the window. */
    @Synchronized fun end(use: Use) { if (used.remove(use)) { use.at = clock(); used.addLast(use) } }

    @Synchronized fun refused() { pausedUntil = clock() + window }

    /** Nanoseconds until the next command may be sent. */
    @Synchronized fun delay(chat: Boolean, urgent: Boolean): Long {
        val now = clock()
        while (used.isNotEmpty() && now - used.first().at >= window * SUSTAINED_WINDOWS * 21 / 20) used.removeFirst()
        val recent = used.filter { now - it.at < window }
        fun free(uses: List<Use>, limit: Int) = if (uses.size < limit) 0L else uses[uses.size - limit].at + window - now
        val total = maxOf(0L, pausedUntil?.minus(now) ?: 0L, free(recent, commands))
        if (chat || urgent) return total
        var background = free(recent.filter { !it.chat }, share)
        // A long import may use everything, but evenly spaced: a chat command then finds a place soon.
        if (background > 0 && used.count { !it.chat } >= share * SUSTAINED_WINDOWS) background = lastBackground + pace - now
        return maxOf(total, background)
    }

    companion object {
        /** Slightly more than the three seconds of the server. */
        private val WINDOW: Duration = Duration.ofMillis(3150)
        private const val SUSTAINED_WINDOWS = 6
        private val shared = ConcurrentHashMap<Triple<String, Duration, Boolean>, CommandBudget>()
        /** The server counts per address, so a reconnect or a second connection does not start from zero. */
        fun of(host: String, interval: Duration, chat: Boolean = true): CommandBudget =
            shared.computeIfAbsent(Triple(host.lowercase(java.util.Locale.ROOT), interval, chat)) { CommandBudget(interval, chat) }
    }
}

/** Orders the commands of one connection: one at a time, chat commands first, never more than [budget] allows. */
internal class CommandQueue(private val budget: CommandBudget) : AutoCloseable {
    private class Ticket(val chat: Boolean) { val since = System.nanoTime() }
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val tickets = ArrayDeque<Ticket>()
    private var busy = false
    private var closed = false
    internal val waiting: Int get() = lock.withLock { tickets.size }

    /** A command refused for flooding was not executed and is therefore repeated once. */
    fun <T> run(action: () -> T): T {
        try { return pass(action) } catch (e: QueryException) { if (e.error.id != FLOODING) throw e }
        return pass(action)
    }

    private fun <T> pass(action: () -> T): T {
        val use = enter()
        try { return action() } catch (e: QueryException) {
            if (e.error.id == FLOODING) {
                budget.refused()
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "TeamSpeak refused a command because of its flood limit " +
                    "(${e.error.details["extra_msg"] ?: e.error.message}); pausing. Raise command.interval.ms or add this address to the query allowlist.")
            }
            throw e
        } finally { if (use != null) leave(use) }
    }

    /** Returns null once closed: the connection then refuses the command itself. */
    private fun enter(): CommandBudget.Use? {
        lock.lockInterruptibly()
        try {
            val ticket = Ticket(ChatPriority.isActive)
            tickets.addLast(ticket)
            try {
                while (!closed) {
                    val now = System.nanoTime()
                    fun urgent(ticket: Ticket) = ticket.chat || now - ticket.since >= budget.patience
                    // Waiting without a limit is safe: whoever is next waits for its own time, everyone else for a signal.
                    var pause = Long.MAX_VALUE
                    if (!busy && (tickets.firstOrNull(::urgent) ?: tickets.first()) === ticket) {
                        budget.tryBegin(ticket.chat, urgent(ticket))?.let { busy = true; return it }
                        pause = budget.delay(ticket.chat, urgent(ticket))
                    }
                    if (!urgent(ticket)) pause = minOf(pause, ticket.since + budget.patience - now)
                    changed.awaitNanos(maxOf(pause, 1))
                }
                return null
            } finally { tickets.remove(ticket); if (!busy) changed.signalAll() }
        } finally { lock.unlock() }
    }

    private fun leave(use: CommandBudget.Use) = lock.withLock { budget.end(use); busy = false; changed.signalAll() }

    override fun close() = lock.withLock { closed = true; changed.signalAll() }

    private companion object { const val FLOODING = 524 }
}
