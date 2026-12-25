package labs.cerberus.ts.logging

import labs.cerberus.ts.query.QueryCodec
import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.logging.ConsoleHandler
import java.util.logging.FileHandler
import java.util.logging.Formatter
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogManager
import java.util.logging.LogRecord
import java.util.logging.Logger

class LogConfig(val directory: Path, val maxFileBytes: Int = 10 * 1024 * 1024, val maxFiles: Int = 10) {
    init { require(maxFileBytes >= 1024 && maxFiles in 1..1000) { "Invalid log file limits" } }
}

/**
 * The JDK resets all handlers in a shutdown hook running in parallel with ours. Without this manager,
 * the log would lose exactly the entries that tell an orderly stop from a crash.
 */
class CerberusLogManager : LogManager() {
    @Volatile internal var keepHandlers = false
    override fun reset() { if (!keepHandlers) super.reset() }
}

/**
 * Effective only before the JVM initializes LogManager. Deliberately not a member of [CerberusLogManager]:
 * calling it there would initialize that class, and with it LogManager, first. An operator's own choice wins.
 */
fun selectLogManager() {
    if (System.getProperty("java.util.logging.manager") == null)
        System.setProperty("java.util.logging.manager", CerberusLogManager::class.java.name)
}

/** Rotating files behind the existing System.Logger/java.util.logging calls; cerberus.0.log is the newest. */
class LogFiles private constructor(private val handler: Handler, private val console: List<Pair<Handler, Formatter>>) : AutoCloseable {
    override fun close() {
        console.forEach { (target, formatter) -> target.formatter = formatter }
        root.removeHandler(handler)
        handler.close()
    }

    companion object {
        private val root: Logger = Logger.getLogger("")
        // Strong reference: the JDK otherwise discards a configured logger together with its level.
        private val framework: Logger = Logger.getLogger("labs.cerberus")

        /** Secrets are masked in messages and stack traces, in plain and in query-escaped form. */
        fun install(config: LogConfig, secrets: Collection<String> = emptyList()): LogFiles {
            Files.createDirectories(config.directory)
            val masked = secrets.flatMap { listOf(it, QueryCodec.encode(it)) }.filter { it.length >= 4 }
                .distinct().sortedByDescending(String::length)
            val pattern = config.directory.toString().replace("%", "%%") + "/cerberus.%g.log"
            val handler = FileHandler(pattern, config.maxFileBytes, config.maxFiles, true)
            handler.encoding = "UTF-8"
            handler.level = Level.ALL
            handler.formatter = LineFormatter(masked, details = true)
            // The console stays short; causes and stack traces are in the file.
            val console = root.handlers.filterIsInstance<ConsoleHandler>().map { it to it.formatter }
            console.forEach { (target, _) -> target.formatter = LineFormatter(masked, details = false) }
            root.addHandler(handler)
            framework.level = Level.FINE
            (LogManager.getLogManager() as? CerberusLogManager)?.keepHandlers = true
            return LogFiles(handler, console)
        }
    }
}

internal class LineFormatter(private val secrets: List<String>, private val details: Boolean) : Formatter() {
    override fun format(record: LogRecord): String {
        val text = buildString {
            append(time.format(record.instant)).append(' ').append(level(record.level).padEnd(7)).append(' ')
            if (details) append('[').append(Thread.currentThread().name).append("] ").append(record.loggerName ?: "-").append(": ")
            append(formatMessage(record))
            if (details) record.thrown?.let { append('\n').append(it.stackTraceToString().trimEnd()) }
        }
        // Continuation lines are indented, so remote text cannot imitate a separate log entry.
        return secrets.fold(text) { value, secret -> value.replace(secret, "***") }
            .replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\n    ") + "\n"
    }
    private fun level(level: Level) = when (level) { Level.SEVERE -> "ERROR"; Level.FINE -> "DEBUG"; else -> level.name }
    private companion object {
        val time: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSxxx").withZone(ZoneId.systemDefault())
    }
}
