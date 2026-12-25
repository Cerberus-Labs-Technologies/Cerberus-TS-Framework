package labs.cerberus.ts

import labs.cerberus.ts.event.BotState
import labs.cerberus.ts.logging.LogFiles
import labs.cerberus.ts.logging.selectLogManager
import java.nio.file.Path
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    selectLogManager()
    if (args.contains("--help")) {
        println("Cerberus TS — Cerberus Labs\nUsage: cerberus-ts [--config <file>] [--check-config] [--console]\nSecrets: CERBERUS_PASSWORD, CERBERUS_API_KEY. Default config: config/cerberus.properties")
        return
    }
    val configIndex = args.indexOf("--config")
    val file = if (configIndex >= 0) args.getOrNull(configIndex + 1) ?: error("--config requires a file") else "config/cerberus.properties"
    val config = try { BotConfig.load(Path.of(file)) } catch (e: Exception) {
        System.err.println("Invalid Cerberus TS configuration: ${e.javaClass.simpleName}. See config/cerberus.example.properties.")
        exitProcess(2)
    }
    if ("--check-config" in args) { println("Configuration valid: ${config.connection}"); return }
    val logFiles = try {
        LogFiles.install(config.logging, listOfNotNull(config.connection.password, config.connection.apiKey, System.getenv("CERBERUS_VOICE_PASSWORD")))
    } catch (e: Exception) {
        // A full or read-only disk must not keep the bot offline.
        System.err.println("Cerberus TS log files unavailable: ${e.javaClass.simpleName}"); null
    }
    val log = System.getLogger("labs.cerberus.ts.Main")
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        log.log(System.Logger.Level.ERROR, "Uncaught ${error.javaClass.simpleName} in thread ${thread.name}", error)
    }
    log.log(System.Logger.Level.DEBUG, "Starting Cerberus TS ${CerberusBot::class.java.`package`?.implementationVersion ?: "development"}, " +
        "Java ${Runtime.version()}, PID ${ProcessHandle.current().pid()}, max heap ${Runtime.getRuntime().maxMemory() / 1024 / 1024} MiB, ${config.connection}")
    val bot = CerberusBot(config)
    val lifecycle = bot.events.subscribe<labs.cerberus.ts.event.StateChanged> {
        println("[cerberus] ${it.current}")
    }
    val shutdown = Thread({
        if (bot.state != BotState.STOPPED) log.log(System.Logger.Level.DEBUG, "Shutdown requested by signal or JVM exit")
        bot.close()
    }, "cerberus-shutdown")
    Runtime.getRuntime().addShutdownHook(shutdown)
    try {
        bot.start()
        if ("--console" in args) Thread.ofPlatform().daemon().name("cerberus-console").start {
            generateSequence(::readlnOrNull).forEach { input ->
                if (input == "stop") { log.log(System.Logger.Level.DEBUG, "Shutdown requested by console"); bot.close() }
                else bot.commands.console(input, ::println)
            }
        }
        bot.awaitShutdown()
    } catch (e: Exception) {
        System.err.println("Cerberus TS failed: ${e.javaClass.simpleName}")
        log.log(System.Logger.Level.ERROR, "Startup failed: ${e.javaClass.simpleName}", e)
        bot.close()
        exitProcess(1)
    } finally {
        lifecycle.close()
        runCatching { Runtime.getRuntime().removeShutdownHook(shutdown) }
    }
    log.log(System.Logger.Level.DEBUG, "Exiting with code ${if (bot.failed) 1 else 0}")
    logFiles?.close()
    if (bot.failed) exitProcess(1)
}
