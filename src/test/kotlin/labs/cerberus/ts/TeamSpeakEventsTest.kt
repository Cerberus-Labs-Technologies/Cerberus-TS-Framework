package labs.cerberus.ts

import labs.cerberus.ts.event.*
import labs.cerberus.ts.query.*
import labs.cerberus.ts.teamspeak.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import labs.cerberus.ts.plugin.*
import labs.cerberus.ts.service.*
import labs.cerberus.ts.command.CommandService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

internal class EventQuery : QueryConnection {
    override val supportsNotifications = true
    override var isOpen = true
    val requests = mutableListOf<QueryCommand>()
    val notifications = mutableListOf<(QueryNotification) -> Unit>()
    val disconnects = mutableListOf<(Throwable?) -> Unit>()
    var rows = listOf(clientRow())
    var banError: Int? = null
    var duringList: (() -> Unit)? = null
    var duringRegistration: (() -> Unit)? = null
    override fun execute(command: QueryCommand): QueryResponse {
        check(isOpen)
        requests += command
        if (command.name == "servernotifyregister" && command.parameters["event"] == "bans")
            banError?.let { throw QueryException(QueryError(it, "refused")) }
        if (command.name == "servernotifyregister") duringRegistration?.invoke()
        val result = when (command.name) {
            "version" -> listOf(mapOf("version" to "6.0.0-beta14"))
            "whoami" -> listOf(mapOf("client_id" to "99", "virtualserver_id" to "7"))
            "clientlist" -> rows.also { duringList?.invoke() }
            "channellist" -> listOf(mapOf("cid" to "3", "pid" to "0", "channel_name" to "Old"))
            else -> emptyList()
        }
        return QueryResponse(result, QueryError(0, "ok"))
    }
    override fun onNotification(listener: (QueryNotification) -> Unit): AutoCloseable {
        notifications += listener
        return AutoCloseable { notifications -= listener }
    }
    override fun onDisconnect(listener: (Throwable?) -> Unit): AutoCloseable {
        disconnects += listener
        return AutoCloseable { disconnects -= listener }
    }
    fun emit(name: String, fields: String) = notifications.toList().forEach { it(QueryNotification(name, QueryCodec.rows(fields))) }
    fun drop() { isOpen = false; disconnects.toList().forEach { it(QueryDisconnectedException()) } }
    override fun close() { isOpen = false }
    companion object {
        fun clientRow(uid: String = "alice", extra: Map<String, String> = emptyMap()) = mapOf(
            "clid" to "2", "cid" to "3", "client_nickname" to "Alice", "client_unique_identifier" to uid,
            "client_database_id" to "20", "client_type" to "0", "client_servergroups" to "6,7",
            "client_channel_group_id" to "8", "client_channel_group_inherited_channel_id" to "3",
            "client_away" to "0", "client_away_message" to "", "client_input_muted" to "0", "client_output_muted" to "0") + extra
    }
}

class TeamSpeakEventsTest {
    @TempDir lateinit var directory: Path
    private fun fixture(action: (TeamSpeakServer, EventQuery, MutableList<Any>) -> Unit) {
        val events = EventBus { throw AssertionError("Event listener failed", it) }
        val received = mutableListOf<Any>()
        events.subscribe<Any> { received += it }
        val query = EventQuery()
        TeamSpeakServer(ConnectionConfig(password = "test"), events) { query }.use { server ->
            server.connect(); action(server, query, received)
        }
    }

    @Test fun `join uses ctid retains escaped names and exposes immutable snapshots without extra queries`() = fixture { server, query, received ->
        val before = query.requests.size
        query.emit("notifycliententerview", "clid=2 cfid=0 ctid=3 reasonid=0 client_nickname=Änne\\s\\p\\sTest client_unique_identifier=uid client_type=0 client_database_id=20")
        val join = received.filterIsInstance<ClientJoinEvent>().single()
        assertEquals("Änne | Test", join.client.nickname)
        assertEquals(3, join.client.channelId)
        assertEquals(20, join.client.databaseId)
        assertSame(server, join.server)
        assertEquals(EventSource.NOTIFICATION, join.source)
        assertNull(join.invoker)
        assertEquals(before, query.requests.size)
        assertEquals(1, received.filterIsInstance<QueryEvent>().size)
        assertEquals(1, received.filterIsInstance<ClientEnterViewEvent>().size)
        assertFailsWith<UnsupportedOperationException> { (join.properties as MutableMap)["clid"] = "7" }
        assertFailsWith<UnsupportedOperationException> { (join.client.properties as MutableMap)["cid"] = "7" }
    }

    @Test fun `subscription and channel view changes are not server joins or quits`() = fixture { _, query, received ->
        query.emit("notifycliententerview", "clid=2 cfid=0 ctid=3 reasonid=2 client_nickname=Alice")
        query.emit("notifyclientleftview", "clid=2 cfid=3 ctid=0 reasonid=2")
        query.emit("notifycliententerview", "clid=2 cfid=3 ctid=4 reasonid=0 client_nickname=Alice")
        query.emit("notifyclientleftview", "clid=2 cfid=4 ctid=5 reasonid=0")
        assertEquals(2, received.filterIsInstance<ClientEnterViewEvent>().size)
        assertEquals(2, received.filterIsInstance<ClientLeaveViewEvent>().size)
        assertTrue(received.none { it is ClientJoinEvent || it is ClientQuitEvent })
    }

    @Test fun `TS3 move falls back to remembered channel and TS6 cfid takes precedence`() = fixture { server, query, received ->
        server.clients()
        query.emit("notifyclientmoved", "clid=2 ctid=4 reasonid=0")
        query.emit("notifyclientmoved", "clid=2 cfid=8 ctid=5 reasonid=1 invokerid=9 invokeruid=admin invokername=Admin")
        val moves = received.filterIsInstance<ClientMoveEvent>()
        assertEquals(listOf(3, 8), moves.map { it.fromChannelId })
        assertEquals(listOf(4, 5), moves.map { it.toChannelId })
        assertEquals(4, moves[0].client?.channelId)
        assertNull(moves[0].invoker)
        assertEquals("admin", moves[1].invoker?.uniqueId)
        assertEquals(1, query.requests.count { it.name == "clientlist" })
    }

    @Test fun `channel kick moves but server kick quits and bans retain permanent duration`() = fixture { server, query, received ->
        server.clients()
        query.emit("notifyclientmoved", "clid=2 ctid=1 reasonid=4 reasonmsg=Bitte\\sgehen invokerid=9")
        query.emit("notifyclientleftview", "clid=2 cfid=1 ctid=0 reasonid=5 reasonmsg=Bye invokerid=9")
        val kicks = received.filterIsInstance<ClientKickEvent>()
        assertEquals(listOf(false, true), kicks.map { it.fromServer })
        assertEquals("Bitte gehen", kicks.first().reasonMessage)
        assertEquals(1, received.filterIsInstance<ClientQuitEvent>().size)
        query.emit("notifyclientleftview", "clid=3 cfid=3 ctid=0 reasonid=6 bantime=0 invokerid=9")
        query.emit("notifyclientleftview", "clid=4 cfid=3 ctid=0 reasonid=6 bantime=60 invokerid=9")
        assertEquals(listOf(0L, 60L), received.filterIsInstance<ClientBanEvent>().map { it.durationSeconds })
        assertEquals(3, received.filterIsInstance<ClientQuitEvent>().size)
        assertNull(received.filterIsInstance<ClientBanEvent>().first().client)
    }

    @Test fun `ordinary disconnect without reason or cached identity still emits quit`() = fixture { _, query, received ->
        query.emit("notifyclientleftview", "clid=20 cfid=3 ctid=0")
        val quit = received.filterIsInstance<ClientQuitEvent>().single()
        assertEquals(20, quit.clientId)
        assertNull(quit.client)
        assertNull(quit.reasonId)
    }

    @Test fun `channel lifecycle and server edits preserve sparse fields and previous snapshots`() = fixture { server, query, received ->
        server.channels()
        query.emit("notifychannelcreated", "cid=4 cpid=3 channel_name=Neu invokerid=9")
        query.emit("notifychanneledited", "cid=4 channel_topic=Hallo reasonid=10 invokerid=9")
        query.emit("notifychannelmoved", "cid=4 cpid=0 order=3 invokerid=9")
        query.emit("notifychanneldescriptionchanged", "cid=4")
        query.emit("notifychannelpasswordchanged", "cid=4")
        query.emit("notifychanneldeleted", "cid=4 invokerid=9")
        query.emit("notifyserveredited", "virtualserver_name=Cerberus invokerid=9")
        val create = received.filterIsInstance<ChannelCreateEvent>().single()
        assertEquals(3, create.channel?.parentId)
        assertEquals("Neu", received.filterIsInstance<ChannelDeleteEvent>().single().channel?.name)
        assertEquals(mapOf("channel_topic" to "Hallo"), received.filterIsInstance<ChannelEditEvent>().single().changes)
        assertEquals(3, received.filterIsInstance<ChannelMoveEvent>().single().previousParentId)
        assertEquals(0, received.filterIsInstance<ChannelMoveEvent>().single().parentId)
        assertEquals(1, received.filterIsInstance<ChannelDescriptionChangeEvent>().size)
        assertEquals(1, received.filterIsInstance<ChannelPasswordChangeEvent>().size)
        assertEquals(7, received.filterIsInstance<ServerEditEvent>().single().serverId)
        assertEquals(mapOf("virtualserver_name" to "Cerberus"), received.filterIsInstance<ServerEditEvent>().single().changes)
        assertNull(received.filterIsInstance<ServerEditEvent>().single().reasonId)
    }

    @Test fun `description fetch is not reported as a channel edit`() = fixture { _, query, received ->
        query.emit("notifychanneledited", "cid=3 reasonid=9 channel_description=Read")
        assertTrue(received.none { it is ChannelEditEvent })
        assertEquals(1, received.filterIsInstance<QueryEvent>().size)
    }

    @Test fun `typed text preserves legacy command events without echoing own messages`() = fixture { _, query, received ->
        query.emit("notifytextmessage", "invokerid=2 invokeruid=alice invokername=Alice targetmode=1 target=99 msg=!hello\\sKotlin")
        query.emit("notifytextmessage", "invokerid=99 targetmode=1 target=2 msg=own")
        val typed = received.filterIsInstance<ClientTextMessageEvent>().single()
        val legacy = received.filterIsInstance<TextMessage>().single()
        assertEquals(99, typed.targetId)
        assertEquals("!hello Kotlin", typed.message)
        assertEquals(typed.message, legacy.message)
        assertEquals(2, received.filterIsInstance<QueryEvent>().size)
    }

    @Test fun `malformed and unknown notifications do not lose subsequent valid rows`() = fixture { _, query, received ->
        query.emit("notifyclientmoved", "clid=no ctid=4|clid=2 ctid=5 reasonid=42|clid=3 ctid=-5")
        query.emit("notifyfutureextension", "new_field=value")
        assertEquals(42, received.filterIsInstance<ClientMoveEvent>().single().reasonId)
        assertEquals(2, received.filterIsInstance<QueryEvent>().size)
        assertTrue(query.isOpen)
    }

    @Test fun `optional TS6 bans subscription tolerates unsupported category and missing permission`() {
        for (error in listOf(null, 1539, 2568)) {
            val query = EventQuery().also { it.banError = error }
            val events = EventBus(); val bans = mutableListOf<BanUpdateEvent>(); events.subscribe<BanUpdateEvent> { bans += it }
            TeamSpeakServer(ConnectionConfig(password = "test"), events) { query }.use { server ->
                server.connect(); assertEquals(error == null, server.supportsBanNotifications)
                assertEquals(setOf("server", "channel", "textserver", "textchannel", "textprivate", "bans"),
                    query.requests.filter { it.name == "servernotifyregister" }.map { it.parameters["event"] }.toSet())
                query.emit("notifybanupdate", "op=del banid=12")
                assertEquals(12, bans.single().banId); assertEquals("del", bans.single().operation)
            }
        }
    }

    @Test fun `notifications during initialization are delivered in order instead of lost`() {
        val query = EventQuery(); var sent = false
        query.duringRegistration = {
            if (!sent) {
                sent = true
                query.emit("notifycliententerview", "clid=2 cfid=0 ctid=3 client_nickname=Alice")
                query.emit("notifyclientmoved", "clid=2 ctid=4 reasonid=0")
            }
        }
        val events = EventBus(); val received = mutableListOf<TeamSpeakEvent>(); events.subscribe<TeamSpeakEvent> { received += it }
        TeamSpeakServer(ConnectionConfig(password = "test"), events) { query }.use { server ->
            server.connect()
            assertEquals(listOf("ClientEnterViewEvent", "ClientJoinEvent", "ClientMoveEvent"), received.map { it.javaClass.simpleName })
            assertEquals(3, received.filterIsInstance<ClientMoveEvent>().single().fromChannelId)
        }
    }

    @Test fun `notification client updates decode properties and group changes without requiring polling`() = fixture { server, query, received ->
        server.clients()
        query.emit("notifyclientupdated", "clid=2 client_nickname=Changed client_input_muted=1 client_servergroups=7,9 invokerid=5")
        assertEquals("Changed", received.filterIsInstance<ClientNicknameChangeEvent>().single().nickname)
        assertEquals(setOf(9), received.filterIsInstance<ClientServerGroupsChangeEvent>().single().addedGroups)
        assertEquals(5, received.filterIsInstance<ClientMuteChangeEvent>().single().invoker?.clientId)
        query.emit("notifyclientchannelgroupchanged", "clid=2 cid=3 cgid=10 cgi=1 invokerid=5")
        assertEquals(1, received.filterIsInstance<ClientChannelGroupChangeEvent>().single().inheritedChannelId)
    }

    @Test fun `reconnection forgets stale identities and ignores old connection callbacks`() {
        val events = EventBus(); val received = mutableListOf<Any>(); events.subscribe<Any> { received += it }
        val first = EventQuery(); val second = EventQuery(); var attempts = 0
        TeamSpeakServer(ConnectionConfig(password = "test"), events) { if (attempts++ == 0) first else second }.use { server ->
            server.connect(); server.clients(); first.drop()
            assertFalse(received.filterIsInstance<ServerDisconnectedEvent>().single().intentional)
            server.connect()
            val before = received.size
            first.emit("notifyclientleftview", "clid=2 ctid=0 reasonid=5")
            assertEquals(before, received.size)
            second.emit("notifyclientmoved", "clid=2 ctid=4 reasonid=0")
            val move = received.filterIsInstance<ClientMoveEvent>().single()
            assertNull(move.fromChannelId); assertNull(move.client)
        }
        assertTrue(received.filterIsInstance<ServerDisconnectedEvent>().last().intentional)
    }

    @Test fun `observation baseline is silent and changes produce explicit source without fake invoker`() = fixture { server, query, received ->
        server.observeClientChanges(); assertTrue(received.isEmpty())
        query.rows = listOf(EventQuery.clientRow(extra = mapOf("client_nickname" to "Bob", "client_away" to "1",
            "client_away_message" to "Pause", "client_input_muted" to "1", "client_servergroups" to "7,9", "client_channel_group_id" to "10")))
        server.observeClientChanges()
        assertEquals(1, received.filterIsInstance<ClientUpdateEvent>().size)
        assertEquals("Bob", received.filterIsInstance<ClientNicknameChangeEvent>().single().nickname)
        assertEquals("Bob", server.clients().single().nickname)
        assertTrue(received.filterIsInstance<ClientAwayChangeEvent>().single().away!!)
        assertTrue(received.filterIsInstance<ClientMuteChangeEvent>().single().inputMuted!!)
        val groups = received.filterIsInstance<ClientServerGroupsChangeEvent>().single()
        assertEquals(setOf(9), groups.addedGroups); assertEquals(setOf(6), groups.removedGroups)
        assertEquals(8, received.filterIsInstance<ClientChannelGroupChangeEvent>().single().previousGroupId)
        assertTrue(received.filterIsInstance<TeamSpeakEvent>().all { it.source == EventSource.OBSERVATION && it.invoker == null })
        assertTrue(received.none { it is ClientJoinEvent || it is ClientQuitEvent || it is ClientMoveEvent })
        val count = received.size
        query.rows = listOf(query.rows.single() + mapOf("client_servergroups" to "9,7", "client_idle_time" to "1000"))
        server.observeClientChanges(); assertEquals(count, received.size)
    }

    @Test fun `observation never compares recycled client IDs or stale in-flight snapshots`() = fixture { server, query, received ->
        server.observeClientChanges()
        query.rows = listOf(EventQuery.clientRow(uid = "different-user", extra = mapOf("client_nickname" to "Other")))
        server.observeClientChanges(); assertTrue(received.isEmpty())
        query.rows = listOf(EventQuery.clientRow(uid = "different-user", extra = mapOf("client_nickname" to "Changed")))
        query.duringList = { query.emit("notifyclientmoved", "clid=2 cfid=3 ctid=4 reasonid=0") }
        server.observeClientChanges()
        assertTrue(received.none { it is ClientUpdateEvent })
    }

    @Test fun `bot lifecycle delivers connected after enable and marks reconnects`() {
        val connections = CopyOnWriteArrayList<EventQuery>(); val received = CopyOnWriteArrayList<ServerConnectedEvent>()
        val latch = CountDownLatch(2)
        val config = BotConfig(ConnectionConfig(password = "test"), directory.resolve("data"), directory.resolve("plugins"),
            reconnectDelay = Duration.ofMillis(10), keepAlive = Duration.ofHours(1))
        CerberusBot(config) { EventQuery().also { connections += it } }.use { bot ->
            bot.events.subscribe<ServerConnectedEvent> { assertEquals(BotState.CONNECTED, bot.state); received += it; latch.countDown() }
            bot.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (received.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
            assertEquals(1, received.size)
            connections.first().drop()
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf(false, true), received.map { it.reconnect })
        }
    }

    @Test fun `typed events pass through a managed Paper listener and stop after disable`() {
        val query = EventQuery(); val events = EventBus { throw AssertionError(it) }
        TeamSpeakServer(ConnectionConfig(password = "test"), events) { query }.use { server ->
            val services = Services().apply {
                register(EventBus::class.java, events)
                register(TeamSpeakServer::class.java, server)
                register(CommandService::class.java, CommandService(server, PermissionService(directory.resolve("permissions.json"))))
            }
            val jars = Files.createDirectory(directory.resolve("jars"))
            JarOutputStream(Files.newOutputStream(jars.resolve("event-probe.jar"))).use { jar ->
                jar.putNextEntry(JarEntry("plugin.yml"))
                jar.write("name: event-probe\nversion: '1.0'\nmain: labs.cerberus.ts.TypedEventPlugin\napi-version: '2.0'\n".toByteArray())
                jar.closeEntry()
            }
            TypedEventPlugin.calls.clear()
            server.connect()
            PluginManager(services, directory.resolve("plugins-data")).use { manager ->
                manager.load(jars); manager.enable()
                query.emit("notifycliententerview", "clid=2 cfid=0 ctid=3 client_nickname=Alice")
                query.emit("notifychannelcreated", "cid=5 cpid=0 channel_name=Room")
                query.emit("notifyserveredited", "virtualserver_name=Cerberus")
                assertEquals(listOf("join:Alice", "channel:5", "server:7"), TypedEventPlugin.calls)
                manager.disable("event-probe")
                query.emit("notifycliententerview", "clid=3 cfid=0 ctid=3 client_nickname=Bob")
                assertEquals(3, TypedEventPlugin.calls.size)
                manager.enable("event-probe")
                query.emit("notifycliententerview", "clid=4 cfid=0 ctid=3 client_nickname=Carol")
                assertEquals("join:Carol", TypedEventPlugin.calls.last())
                assertEquals(4, TypedEventPlugin.calls.size)
            }
        }
    }

    @Test fun `wire notifications reach typed handlers which can issue query commands without deadlock`() {
        val ready = CountDownLatch(1); val done = CountDownLatch(2)
        WireFixture { socket ->
            val input = socket.getInputStream().bufferedReader()
            val output = socket.getOutputStream()
            while (true) {
                val line = input.readLine() ?: return@WireFixture
                val data = when (line.substringBefore(' ')) {
                    "version" -> "version=6.0.0-beta14\n"
                    "whoami" -> "client_id=99 virtualserver_id=7\n"
                    else -> ""
                }
                output.write((data + "error id=0 msg=ok\n\r").toByteArray()); output.flush()
                if (line == "servernotifyregister event=bans") break
            }
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            output.write(("notifycliententerview clid=2 cfid=0 ctid=3 client_nickname=Kotlin\\sWelt client_unique_identifier=alice\n\r" +
                "notifychannelcreated cid=3 cpid=0 channel_name=Room\n\r").toByteArray()); output.flush()
            assertEquals("clientinfo clid=2", input.readLine())
            output.write("client_unique_identifier=alice client_nickname=Kotlin\\sWelt client_servergroups=6\nerror id=0 msg=ok\n".toByteArray()); output.flush()
            assertTrue(done.await(3, TimeUnit.SECONDS))
        }.use { wire ->
            val events = EventBus { throw AssertionError(it) }
            TeamSpeakServer(ConnectionConfig(password = "test"), events) { wire.connect() }.use { server ->
                events.subscribe<ClientJoinEvent> { assertEquals("Kotlin Welt", server.identity(it.clientId).nickname); done.countDown() }
                events.subscribe<ChannelCreateEvent> { assertEquals(3, it.channelId); done.countDown() }
                server.connect(); ready.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                wire.completion.get(3, TimeUnit.SECONDS)
            }
        }
    }

    @Test fun `TS3 does not attempt the TS6-only bans subscription`() {
        val query = EventQuery()
        TeamSpeakServer(ConnectionConfig(password = "test", generation = ServerGeneration.TS3), EventBus()) { query }.use { server ->
            server.connect()
            assertFalse(server.supportsBanNotifications)
            assertEquals(5, query.requests.count { it.name == "servernotifyregister" })
        }
    }

    @Test fun `initialization overflow fails closed instead of silently dropping notifications`() {
        val query = EventQuery(); var sent = false
        query.duringRegistration = { if (!sent) {
            sent = true
            repeat(1025) { query.emit("notifyfuture", "value=$it") }
        } }
        val events = EventBus(); val received = mutableListOf<QueryEvent>(); events.subscribe<QueryEvent> { received += it }
        TeamSpeakServer(ConnectionConfig(password = "test"), events) { query }.use { server ->
            assertFailsWith<IllegalStateException> { server.connect() }
            assertFalse(server.isConnected); assertFalse(query.isOpen); assertTrue(received.isEmpty())
        }
    }

    @Test fun `inherited channel group changes produce a group event even when group ID stays the same`() = fixture { server, query, received ->
        server.observeClientChanges()
        query.rows = listOf(EventQuery.clientRow(extra = mapOf("client_channel_group_inherited_channel_id" to "1")))
        server.observeClientChanges()
        val event = received.filterIsInstance<ClientChannelGroupChangeEvent>().single()
        assertEquals(8, event.groupId); assertEquals(8, event.previousGroupId); assertEquals(1, event.inheritedChannelId)
    }

    @Test fun `configured observation task runs and stops with the bot`() {
        val query = EventQuery(); val changed = CountDownLatch(1)
        var lists = 0
        query.duringList = { lists++; query.rows = listOf(EventQuery.clientRow(extra = mapOf("client_nickname" to "Changed"))) }
        val config = BotConfig.load(directory.resolve("missing.properties"), mapOf(
            "CERBERUS_PASSWORD" to "test", "CERBERUS_WEB_ENABLED" to "false", "CERBERUS_EVENTS_POLL_INTERVAL_MS" to "1000",
            "CERBERUS_DATA_DIRECTORY" to directory.resolve("observed-data").toString(),
            "CERBERUS_PLUGIN_DIRECTORY" to directory.resolve("observed-plugins").toString()))
        CerberusBot(config) { query }.use { bot ->
            bot.events.subscribe<ClientNicknameChangeEvent> {
                assertEquals(EventSource.OBSERVATION, it.source); assertEquals("Changed", it.nickname); changed.countDown()
            }
            bot.start(); assertTrue(changed.await(5, TimeUnit.SECONDS))
        }
        assertFalse(query.isOpen)
        assertEquals(2, lists)
    }

    @Test fun `poll interval configuration preserves default and rejects excessive frequency`() {
        fun config(value: String?) = BotConfig.load(directory.resolve("missing.properties"), mapOf("CERBERUS_PASSWORD" to "test") +
            value?.let { mapOf("CERBERUS_EVENTS_POLL_INTERVAL_MS" to it) }.orEmpty())
        assertEquals(Duration.ZERO, config(null).eventPollInterval)
        assertEquals(Duration.ofSeconds(5), config("5000").eventPollInterval)
        for (value in listOf("-1", "1", "999")) assertFailsWith<IllegalArgumentException> { config(value) }
    }
}

class TypedEventPlugin : JavaPlugin(), Listener {
    override fun onEnable() { server.pluginManager.registerEvents(this, this) }
    @EventHandler fun onJoin(event: ClientJoinEvent) { calls += "join:${event.client.nickname}" }
    @EventHandler fun onChannel(event: ChannelCreateEvent) { calls += "channel:${event.channelId}" }
    @EventHandler fun onServer(event: ServerEditEvent) { calls += "server:${event.serverId}" }
    companion object { val calls = mutableListOf<String>() }
}
