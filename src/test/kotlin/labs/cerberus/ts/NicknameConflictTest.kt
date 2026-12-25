package labs.cerberus.ts

import labs.cerberus.ts.event.*
import labs.cerberus.ts.query.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

class NicknameConflictTest {
    @TempDir lateinit var directory: Path

    /** Like a real TS3 server: names held by any session, including the caller itself, are refused with 513. */
    private class NamedQuery(private val taken: MutableSet<String>, var nickname: String = "serveradmin") : QueryConnection {
        override val supportsNotifications = true
        @Volatile override var isOpen = true
        var refusal = 513
        val attempts = CopyOnWriteArrayList<String>()
        private val disconnects = CopyOnWriteArrayList<(Throwable?) -> Unit>()
        override fun execute(command: QueryCommand): QueryResponse {
            check(isOpen)
            val rows = when (command.name) {
                "clientupdate" -> {
                    val wanted = command.parameters.getValue("client_nickname")
                    attempts += wanted
                    if (wanted in taken || wanted == nickname) throw QueryException(QueryError(refusal, "refused"))
                    nickname = wanted; emptyList()
                }
                "version" -> listOf(mapOf("version" to "3.13.8"))
                "whoami" -> listOf(mapOf("client_id" to "5", "client_nickname" to nickname))
                else -> emptyList()
            }
            return QueryResponse(rows, QueryError(0, "ok"))
        }
        override fun onNotification(listener: (QueryNotification) -> Unit) = AutoCloseable {}
        override fun onDisconnect(listener: (Throwable?) -> Unit): AutoCloseable { disconnects += listener; return AutoCloseable { disconnects -= listener } }
        fun drop() { isOpen = false; disconnects.forEach { it(QueryDisconnectedException()) } }
        override fun close() { isOpen = false }
    }

    private fun server(query: QueryConnection, nickname: String = "Cerberus TS") =
        TeamSpeakServer(ConnectionConfig(password = "test", nickname = nickname), EventBus()) { query }

    @Test fun `bot reconnects while its previous session still holds the nickname`() {
        val taken = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val connections = CopyOnWriteArrayList<NamedQuery>()
        val config = BotConfig(ConnectionConfig(password = "test"), directory.resolve("data"), directory.resolve("plugins"),
            reconnectAttempts = 0, reconnectDelay = Duration.ofMillis(10), keepAlive = Duration.ofHours(1), webEnabled = false)
        CerberusBot(config) { NamedQuery(taken).also { connections += it } }.use { bot ->
            val reconnected = CountDownLatch(2)
            val first = CountDownLatch(1)
            bot.events.subscribe<ServerConnectedEvent> { first.countDown(); reconnected.countDown() }
            bot.start()
            assertTrue(first.await(5, TimeUnit.SECONDS))
            taken += "Cerberus TS" // The server has not noticed the dead session yet.
            connections.first().drop()
            assertTrue(reconnected.await(5, TimeUnit.SECONDS))
            assertEquals("Cerberus TS (2)", connections.last().nickname)
            assertFalse(bot.failed)
        }
    }

    @Test fun `several stale sessions and long names use bounded distinct fallbacks`() {
        val name = "ABCDEFGHIJKLMNOPQRSTUVWXYZ1234"
        val query = NamedQuery(mutableSetOf(name, "ABCDEFGHIJKLMNOPQRSTUVWXYZ (2)"))
        server(query, name).use { it.connect(); assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ (3)", query.nickname) }
        assertTrue(query.attempts.all { it.length <= 30 })
    }

    @Test fun `an exhausted fallback list keeps the name assigned by the server`() {
        val query = NamedQuery((listOf("Cerberus TS") + (2..9).map { "Cerberus TS ($it)" }).toMutableSet())
        server(query).use { it.connect(); assertTrue(it.isConnected); assertEquals("serveradmin", query.nickname) }
    }

    @Test fun `a session already carrying the preferred name needs no fallback`() {
        val query = NamedQuery(mutableSetOf(), nickname = "Cerberus TS")
        server(query).use { it.connect(); assertEquals("Cerberus TS", query.nickname); assertEquals(1, query.attempts.size) }
    }

    @Test fun `other nickname refusals are still reported`() {
        val query = NamedQuery(mutableSetOf("Cerberus TS")).also { it.refusal = 2568 }
        server(query).use { server ->
            assertEquals(2568, assertFailsWith<QueryException> { server.connect() }.error.id)
            assertFalse(query.isOpen)
        }
    }

    @Test fun `preferred nickname is reclaimed once with bounded retries`() {
        val taken = mutableSetOf("Cerberus TS")
        val query = NamedQuery(taken)
        var now = 0L
        server(query).use { server ->
            server.clock = { now }
            server.connect()
            val afterConnect = query.attempts.size
            server.maintainNickname()
            assertEquals(afterConnect, query.attempts.size, "no immediate retry")
            now += TimeUnit.SECONDS.toNanos(31)
            server.maintainNickname(); server.maintainNickname()
            assertEquals(afterConnect + 1, query.attempts.size, "one retry per interval")
            assertEquals("Cerberus TS (2)", server.nickname)
            taken.clear(); now += TimeUnit.SECONDS.toNanos(31)
            server.maintainNickname()
            assertEquals("Cerberus TS", query.nickname)
            assertEquals("Cerberus TS", server.nickname)
            val done = query.attempts.size
            now += TimeUnit.HOURS.toNanos(1); server.maintainNickname()
            assertEquals(done, query.attempts.size)
        }
    }
}
