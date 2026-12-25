package labs.cerberus.ts

import labs.cerberus.ts.logging.*
import labs.cerberus.ts.query.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.*

class LogFilesTest {
    @TempDir lateinit var directory: Path
    private val logger = System.getLogger("labs.cerberus.ts.LogFilesTest")
    private fun read(index: Int = 0) = Files.readString(directory.resolve("cerberus.$index.log"))

    @Test fun `file keeps causes masks secrets and survives restarts`() {
        LogFiles.install(LogConfig(directory), listOf("pass word/1", "x")).use {
            logger.log(System.Logger.Level.DEBUG, "first run")
            logger.log(System.Logger.Level.WARNING, "lost pass word/1", IllegalStateException("outer", RuntimeException("inner pass\\sword\\/1")))
        }
        LogFiles.install(LogConfig(directory)).use { logger.log(System.Logger.Level.INFO, "second run\n2026-01-01 forged") }
        val text = read()
        assertContains(text, "first run"); assertContains(text, "Caused by: java.lang.RuntimeException: inner ***")
        assertContains(text, "lost ***"); assertFalse("word" in text)
        assertContains(text, "second run\n    2026-01-01 forged")
    }

    @Test fun `rotation bounds number and size of files`() {
        LogFiles.install(LogConfig(directory, maxFileBytes = 2048, maxFiles = 3)).use {
            repeat(200) { logger.log(System.Logger.Level.INFO, "entry $it " + "x".repeat(80)) }
            assertContains(read(), "entry 199 ")
        }
        val logs = Files.list(directory).use { it.toList() }
        assertEquals(3, logs.size)
        assertTrue(logs.all { Files.size(it) < 4096 })
    }

    @Test fun `bot records the refused step the server error and why it stopped`() {
        LogFiles.install(LogConfig(directory)).use {
            val config = BotConfig(ConnectionConfig(password = "test"), directory.resolve("data"), directory.resolve("plugins"),
                reconnectAttempts = 0, reconnectDelay = Duration.ofMillis(10), webEnabled = false)
            CerberusBot(config) { object : QueryConnection {
                override val supportsNotifications = true
                override val isOpen = true
                override fun execute(command: QueryCommand): QueryResponse = throw QueryException(QueryError(1024, "invalid serverID"))
                override fun onNotification(listener: (QueryNotification) -> Unit) = AutoCloseable {}
                override fun onDisconnect(listener: (Throwable?) -> Unit) = AutoCloseable {}
                override fun close() {}
            } }.use { bot -> bot.start(); bot.awaitShutdown() }
        }
        val text = read()
        assertContains(text, "use refused, error 1024 (invalid serverID)")
        assertContains(text, "Query connection failed (attempt 1): TeamSpeak error 1024 (invalid serverID)")
        assertContains(text, "Giving up after 1 failed connection attempts")
        assertContains(text, "State STOPPING -> STOPPED")
    }

    /** Runs the real entry point: the JDK's own shutdown hook would otherwise discard the last entries. */
    @DisabledOnOs(OS.WINDOWS)
    @Test fun `termination signal is logged up to the final state`() {
        val process = ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp", System.getProperty("java.class.path"), "labs.cerberus.ts.MainKt", "--config", "missing.properties")
            .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(directory.resolve("console.txt").toFile())
            .apply { environment().putAll(mapOf("CERBERUS_GENERATION" to "TS3", "CERBERUS_TRANSPORT" to "RAW", "CERBERUS_HOST" to "127.0.0.1",
                "CERBERUS_PORT" to "1", "CERBERUS_PASSWORD" to "test", "CERBERUS_WEB_ENABLED" to "false")) }.start()
        try {
            val log = directory.resolve("data/logs/cerberus.0.log")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!(Files.exists(log) && "attempt 1" in Files.readString(log))) {
                check(System.nanoTime() < deadline) { Files.readString(directory.resolve("console.txt")) }
                Thread.sleep(50)
            }
            process.destroy()
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))
            assertContains(Files.readString(log), "Shutdown requested by signal")
            assertContains(Files.readString(log), "State STOPPING -> STOPPED")
        } finally { process.destroyForcibly() }
    }

    @Test fun `log location follows the data directory and can be overridden`() {
        val base = mapOf("CERBERUS_PASSWORD" to "test", "CERBERUS_DATA_DIRECTORY" to "store")
        val missing = directory.resolve("missing.properties")
        assertEquals(Path.of("store/logs"), BotConfig.load(missing, base).logging.directory)
        val custom = BotConfig.load(missing, base + mapOf("CERBERUS_LOG_DIRECTORY" to "elsewhere", "CERBERUS_LOG_MAX_FILES" to "3", "CERBERUS_LOG_MAX_FILE_MB" to "2")).logging
        assertEquals(listOf(Path.of("elsewhere"), 3, 2 * 1024 * 1024), listOf(custom.directory, custom.maxFiles, custom.maxFileBytes))
        assertFailsWith<IllegalArgumentException> { BotConfig.load(missing, base + ("CERBERUS_LOG_MAX_FILES" to "0")) }
    }
}
