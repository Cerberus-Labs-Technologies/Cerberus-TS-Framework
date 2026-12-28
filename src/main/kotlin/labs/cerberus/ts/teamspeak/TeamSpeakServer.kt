package labs.cerberus.ts.teamspeak

import labs.cerberus.ts.event.*
import labs.cerberus.ts.query.*
import java.net.InetSocketAddress
import java.net.Socket
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class Client(val id: Int, val channelId: Int, val databaseId: Int?, val uniqueId: String?,
    val nickname: String, val isQueryClient: Boolean, val properties: QueryRow) {
    companion object {
        fun from(row: QueryRow) = Client(row.getValue("clid").toInt(), row["cid"]?.toIntOrNull() ?: 0,
            row["client_database_id"]?.toIntOrNull(), row["client_unique_identifier"], row["client_nickname"].orEmpty(),
            row["client_type"] == "1", row)
    }
}
data class Channel(val id: Int, val parentId: Int, val name: String, val properties: QueryRow) {
    companion object {
        fun from(row: QueryRow) = Channel(row.getValue("cid").toInt(), row["pid"]?.toIntOrNull() ?: 0,
            row["channel_name"].orEmpty(), row)
    }
}
data class ClientIdentity(val uniqueId: String, val serverGroups: Set<Int>, val nickname: String)

class TeamSpeakServer(val config: ConnectionConfig, private val events: EventBus,
    private val connector: (ConnectionConfig) -> QueryConnection = QueryConnections::open) : AutoCloseable {
    private val connection = AtomicReference<QueryConnection?>()
    private val generation = AtomicLong()
    /** Only for commands that change or use the channel of the Query client; the connection orders all others itself. */
    private val ownChannel = ReentrantLock(true)
    private val queryHomeRequested = AtomicBoolean(true)
    @Volatile private var nextQueryHomeAttempt = 0L
    @Volatile var queryHomeError: String? = null; private set
    /** Name of the current Query session; differs from the configuration while that name is occupied. */
    @Volatile var nickname: String? = null; private set
    @Volatile private var nextNicknameAttempt = 0L
    internal var clock: () -> Long = System::nanoTime
    private val log = System.getLogger(javaClass.name)
    private val eventDispatcher = TeamSpeakEventDispatcher(this)
    private val eventLock = Any()
    @Volatile var supportsBanNotifications: Boolean = false; private set
    private val transferIds = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var clientSnapshot: Snapshot<Client>? = null
    @Volatile private var channelSnapshot: Snapshot<Channel>? = null
    @Volatile var version: QueryRow = emptyMap(); private set
    @Volatile var ownClientId: Int? = null; private set
    @Volatile var selectedServerId: Int = config.serverId; private set
    private data class Snapshot<T>(val generation: Long, val time: Long, val values: List<T>)
    val isConnected get() = connection.get()?.isOpen == true
    val supportsNotifications get() = connection.get()?.supportsNotifications == true

    /** Nobody can use the chat before the login is complete, so it does not have to leave places for chat commands. */
    @Synchronized fun connect() = ChatPriority.run { establish() }

    private fun establish() {
        check(connection.get() == null) { "Already connected" }
        val candidate = connector(config)
        queryHomeRequested.set(true); queryHomeError = null; nextQueryHomeAttempt = 0
        val pending = ArrayDeque<QueryNotification>()
        var initializing = true
        var overflow = false
        fun dispatch(event: QueryNotification) {
            val decoded = synchronized(eventLock) {
                if (connection.get() !== candidate) return
                invalidate()
                if (event.name in setOf("notifyserveredited", "notifychanneledited") ||
                    event.name == "notifyclientmoved" && event.rows.any { it["clid"]?.toIntOrNull() == ownClientId })
                    queryHomeRequested.set(true)
                eventDispatcher.decode(event)
            }
            // Preserve the existing raw and command events alongside the new typed API.
            events.publish(QueryEvent(event))
            decoded.forEach { typed ->
                events.publish(typed)
                if (typed is ClientTextMessageEvent) events.publish(TextMessage(typed.clientId, typed.uniqueId,
                    typed.nickname, typed.targetMode, typed.message))
            }
        }
        try {
            if (candidate.supportsNotifications) {
                initialize(candidate, config.voicePort?.let { command("use", "port" to it) }
                    ?: command("use", "sid" to config.serverId))
                assignNickname(candidate)
            }
            version = initialize(candidate, QueryCommand("version", scope = QueryScope.INSTANCE)).single()
            val who = initialize(candidate, command("whoami")).single()
            ownClientId = who["client_id"]?.toIntOrNull()
            selectedServerId = who["virtualserver_id"]?.toIntOrNull() ?: config.serverId
            if (candidate.supportsNotifications) candidate.onNotification { event ->
                val queued = synchronized(eventLock) {
                    if (initializing) {
                        if (pending.size < 1024) pending.addLast(event) else overflow = true
                        true
                    } else false
                }
                if (!queued) dispatch(event)
            }
            if (candidate.supportsNotifications) {
                listOf("server", "channel", "textserver", "textchannel", "textprivate").forEach { event ->
                    initialize(candidate, if (event == "channel") command("servernotifyregister", "event" to event, "id" to 0)
                        else command("servernotifyregister", "event" to event))
                }
            }
            if (candidate.supportsNotifications && config.generation == ServerGeneration.TS6) {
                supportsBanNotifications = try {
                    candidate.execute(command("servernotifyregister", "event" to "bans")); true
                } catch (error: QueryException) {
                    // Optional category: older servers and restricted accounts may refuse it.
                    if (error.error.id !in setOf(256, 1539, 2568, 5120)) throw error
                    false
                }
            }
            check(candidate.isOpen) { "Disconnected during initialization" }
            synchronized(eventLock) {
                check(!overflow) { "Too many notifications during initialization" }
                eventDispatcher.reset(); connection.set(candidate)
            }
            candidate.onDisconnect {
                if (connection.compareAndSet(candidate, null)) {
                    synchronized(eventLock) { invalidate(); eventDispatcher.reset(); supportsBanNotifications = false }
                    events.publish(ConnectionLost(it))
                    events.publish(ServerDisconnectedEvent(TeamSpeakEventContext(this, EventSource.LIFECYCLE), it, false))
                }
            }
            check(connection.get() === candidate && candidate.isOpen) { "Disconnected during initialization" }
            // Preserve notifications received while registrations were still in flight, in wire order.
            while (true) {
                val event = synchronized(eventLock) {
                    check(!overflow) { "Too many notifications during initialization" }
                    if (pending.isEmpty()) { initializing = false; null } else pending.removeFirst()
                } ?: break
                dispatch(event)
            }
            check(connection.get() === candidate && candidate.isOpen) { "Disconnected during initialization" }
            if (who["client_channel_id"]?.toIntOrNull() != null) returnQueryToDefaultChannel()
        } catch (e: Exception) {
            connection.compareAndSet(candidate, null)
            synchronized(eventLock) {
                initializing = false; pending.clear()
                invalidate(); eventDispatcher.reset(); supportsBanNotifications = false
            }
            candidate.close(); throw e
        }
    }

    /** Names the refused step: a bare error ID does not tell which part of the login failed. */
    private fun initialize(candidate: QueryConnection, command: QueryCommand): QueryResponse =
        try { candidate.execute(command) } catch (e: QueryException) {
            log.log(System.Logger.Level.WARNING, "Query initialization: ${command.name} refused, error ${e.error.id} (${e.error.message})")
            throw e
        }

    /**
     * After a connection loss the server may keep the dead session, and its nickname, until query_timeout
     * (300 s by default). Query clients cannot be kicked (error 516), so continue under another name.
     */
    private fun assignNickname(candidate: QueryConnection) {
        nickname = null
        nextNicknameAttempt = clock() + NICKNAME_RETRY_NANOS
        fun attempt(name: String): Boolean = try {
            candidate.execute(command("clientupdate", "client_nickname" to name)); true
        } catch (e: QueryException) { if (e.error.id != NICKNAME_IN_USE) throw e; false }
        val preferred = try { attempt(config.nickname) } catch (e: QueryException) {
            log.log(System.Logger.Level.WARNING, "Query nickname refused, error ${e.error.id} (${e.error.message})")
            throw e
        }
        if (preferred) { nickname = config.nickname; return }
        // The server also reports "in use" for the name this very session already has.
        val assigned = candidate.execute(command("whoami")).single()["client_nickname"]
        if (assigned == config.nickname) { nickname = assigned; return }
        nickname = try {
            (2..9).map { " ($it)" }.map { config.nickname.take(30 - it.length).trimEnd() + it }.firstOrNull(::attempt)
        } catch (e: QueryException) {
            log.log(System.Logger.Level.WARNING, "Fallback nickname refused, error ${e.error.id} (${e.error.message})"); null
        } ?: assigned
        log.log(System.Logger.Level.WARNING, "Query nickname '${config.nickname}' is in use, probably by a previous session; " +
            "continuing as '$nickname' and retrying every ${NICKNAME_RETRY_NANOS / 1_000_000_000} seconds")
    }

    /** Called by the scheduler: take the configured name back once the server has dropped the old session. */
    internal fun maintainNickname() {
        val current = connection.get() ?: return
        if (!current.supportsNotifications || nickname == config.nickname || clock() < nextNicknameAttempt) return
        nextNicknameAttempt = clock() + NICKNAME_RETRY_NANOS
        try {
            current.execute(command("clientupdate", "client_nickname" to config.nickname))
            if (connection.get() !== current) return
            nickname = config.nickname
            log.log(System.Logger.Level.INFO, "Query nickname '${config.nickname}' is available again and has been restored")
        } catch (e: QueryException) {
            log.log(System.Logger.Level.DEBUG, "Query nickname still unavailable, error ${e.error.id} (${e.error.message})")
        } catch (e: Exception) {
            // The disconnect callback reports the cause; the next connection assigns a name itself.
            log.log(System.Logger.Level.DEBUG, "Restoring the Query nickname was interrupted: ${e.javaClass.simpleName}")
        }
    }

    fun execute(command: QueryCommand): QueryResponse {
        val creation = command.name == "channelcreate"
        if (!creation && !(command.name == "sendtextmessage" && command.parameters["targetmode"] == "2")) return send(command)
        return ownChannel.withLock {
            val current = connection.get()
            try { send(command) }
            finally {
                // TeamSpeak may move the creating Query client into the new channel.
                // Keep the response/exception intact: callers still need a created channel's ID.
                if (creation && current != null && connection.get() === current) returnQueryToDefaultChannel()
            }
        }
    }
    private fun send(command: QueryCommand) = (connection.get() ?: throw QueryDisconnectedException()).execute(command)

    /** Persistent Query client only; music/video voice clients are separate sessions. */
    fun returnQueryToDefaultChannel(): Boolean = ownChannel.withLock {
        val current = connection.get() ?: return false
        if (!current.supportsNotifications || !current.isOpen) return false
        queryHomeRequested.set(false)
        try {
            val who = current.execute(command("whoami")).single()
            val ownId = who["client_id"]?.toIntOrNull()?.takeIf { it > 0 } ?: return false
            val channel = who["client_channel_id"]?.toIntOrNull() ?: return false
            val defaults = current.execute(QueryCommand("channellist", options = setOf("flags"))).checked().rows
                .filter { it["channel_flag_default"] == "1" }
            check(defaults.size == 1) { "Default channel is missing or ambiguous" }
            val target = defaults.single().getValue("cid").toInt().also { require(it > 0) }
            if (connection.get() !== current || !current.isOpen) return false
            ownClientId = ownId
            if (channel != target) {
                current.execute(command("clientmove", "clid" to ownId, "cid" to target)).checked()
                invalidate()
            }
            queryHomeError = null; nextQueryHomeAttempt = 0
            true
        } catch (failure: Exception) {
            queryHomeRequested.set(true)
            nextQueryHomeAttempt = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
            val message = "Could not return Query client to default channel: ${failure.message ?: failure.javaClass.simpleName}"
            if (queryHomeError != message) System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, message)
            queryHomeError = message
            false
        }
    }

    /** Called by the scheduler, never from a notification callback waiting on Query I/O. */
    internal fun maintainQueryChannel() {
        if (queryHomeRequested.get() && System.nanoTime() >= nextQueryHomeAttempt) returnQueryToDefaultChannel()
    }

    fun clients(refresh: Boolean = false): List<Client> {
        val current = clientSnapshot
        if (!refresh && current != null && valid(current)) return current.values
        val stamp = generation.get()
        val values = execute(QueryCommand("clientlist", options = setOf("uid", "groups"))).rows.map(Client::from)
        synchronized(eventLock) {
            if (stamp == generation.get()) {
                clientSnapshot = Snapshot(stamp, System.nanoTime(), values)
                eventDispatcher.rememberClients(values)
            }
        }
        return values
    }
    fun channels(refresh: Boolean = false): List<Channel> {
        val current = channelSnapshot
        if (!refresh && current != null && valid(current)) return current.values
        val stamp = generation.get()
        val values = execute(command("channellist")).rows.map(Channel::from)
        synchronized(eventLock) {
            if (stamp == generation.get()) {
                channelSnapshot = Snapshot(stamp, System.nanoTime(), values)
                eventDispatcher.rememberChannels(values)
            }
        }
        return values
    }
    /** Optional client-property observations; no joins/quits, permissions or invokers are inferred. */
    fun observeClientChanges() {
        val current = connection.get() ?: return
        val stamp = generation.get()
        val values = current.execute(QueryCommand("clientlist", options = setOf("uid", "groups", "away", "voice"))).rows.map(Client::from)
        val changes = synchronized(eventLock) {
            // A concurrent notification, disconnect or reconnect makes this sample stale.
            if (connection.get() !== current || !current.isOpen || stamp != generation.get()) return
            clientSnapshot = Snapshot(stamp, System.nanoTime(), values)
            eventDispatcher.observe(values)
        }
        changes.forEach(events::publish)
    }

    private fun valid(snapshot: Snapshot<*>) = isConnected && snapshot.generation == generation.get() &&
        System.nanoTime() - snapshot.time < 30_000_000_000L
    fun invalidate() { generation.incrementAndGet(); clientSnapshot = null; channelSnapshot = null }

    /** Authorization uses fresh server data, never a cached, reusable client ID. */
    fun identity(clientId: Int): ClientIdentity {
        val row = execute(command("clientinfo", "clid" to clientId)).single()
        return ClientIdentity(row.getValue("client_unique_identifier"),
            row["client_servergroups"].orEmpty().split(',').mapNotNull(String::toIntOrNull).toSet(),
            row["client_nickname"].orEmpty())
    }

    fun privateMessage(clientId: Int, message: String) = execute(command("sendtextmessage", "targetmode" to 1, "target" to clientId, "msg" to message))
    fun channelMessage(message: String) = execute(command("sendtextmessage", "targetmode" to 2, "target" to 0, "msg" to message))
    fun serverMessage(message: String) = execute(command("sendtextmessage", "targetmode" to 3, "target" to selectedServerId, "msg" to message))
    fun poke(clientId: Int, message: String) = execute(command("clientpoke", "clid" to clientId, "msg" to message))
    fun move(clientId: Int, channelId: Int, password: String? = null): QueryResponse = execute(QueryCommand("clientmove",
        mapOf("clid" to "$clientId", "cid" to "$channelId") + (password?.let { mapOf("cpw" to it) } ?: emptyMap())))
    fun kick(clientId: Int, fromServer: Boolean = true, reason: String = "") = execute(command("clientkick", "clid" to clientId,
        "reasonid" to if (fromServer) 5 else 4, "reasonmsg" to reason))
    fun serverInfo() = execute(command("serverinfo")).single()
    fun user(databaseId: Int) = execute(command("clientdbinfo", "cldbid" to databaseId)).single()
    fun permissionId(name: String) = execute(command("permidgetbyname", "permsid" to name)).single().getValue("permid").toInt()
    fun permissionOverview(databaseId: Int, channelId: Int, permissionId: Int) = execute(command("permoverview",
        "cldbid" to databaseId, "cid" to channelId, "permid" to permissionId)).rows

    /** File negotiation requires a stream session. Byte streams are not query-escaped. */
    fun download(channelId: Int, name: String, destination: OutputStream, channelPassword: String = "", maxBytes: Long = 64L * 1024 * 1024): Long {
        require(supportsNotifications) { "File transfer requires SSH or TS3 raw query" }
        val row = execute(command("ftinitdownload", "clientftfid" to nextTransferId(), "name" to name, "cid" to channelId,
            "cpw" to channelPassword, "seekpos" to 0, "proto" to 0)).single()
        val size = row.getValue("size").toLong()
        require(size in 0..maxBytes) { "File exceeds configured limit" }
        fileSocket(row).use { socket ->
            val input = socket.getInputStream()
            val buffer = ByteArray(8192)
            var remaining = size
            while (remaining > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                check(n > 0) { "File transfer ended prematurely" }
                destination.write(buffer, 0, n); remaining -= n
            }
        }
        return size
    }

    fun upload(channelId: Int, name: String, source: InputStream, size: Long, channelPassword: String = "", overwrite: Boolean = false) {
        require(supportsNotifications && size >= 0) { "File transfer requires SSH or TS3 raw query and a nonnegative size" }
        val row = execute(command("ftinitupload", "clientftfid" to nextTransferId(), "name" to name, "cid" to channelId,
            "cpw" to channelPassword, "size" to size, "overwrite" to if (overwrite) 1 else 0, "resume" to 0, "proto" to 0)).single()
        require((row["seekpos"]?.toLongOrNull() ?: 0) == 0L) { "Unexpected upload offset" }
        fileSocket(row).use { socket ->
            val output = socket.getOutputStream()
            val buffer = ByteArray(8192)
            var remaining = size
            while (remaining > 0) {
                val n = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                check(n > 0) { "Source shorter than declared file size" }
                output.write(buffer, 0, n); remaining -= n
            }
            output.flush()
        }
    }

    private fun fileSocket(row: QueryRow): Socket {
        val socket = Socket()
        try {
            val port = row.getValue("port").toInt().also { require(it in 1..65535) }
            val key = row.getValue("ftkey").also { require(it.isNotEmpty() && it.all { c -> c.code in 33..126 }) }
            val host = row["ip"]?.takeIf { it.isNotBlank() } ?: config.host
            socket.connect(InetSocketAddress(host, port), config.connectTimeout.toMillis().toInt())
            socket.soTimeout = config.commandTimeout.toMillis().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            socket.getOutputStream().apply { write(key.toByteArray(Charsets.US_ASCII)); flush() }
            return socket
        } catch (e: Exception) { socket.close(); throw e }
    }

    private fun nextTransferId() = transferIds.updateAndGet { if (it >= 65535) 1 else it + 1 }

    @Synchronized override fun close() {
        val previous = connection.getAndSet(null)
        synchronized(eventLock) { invalidate(); eventDispatcher.reset(); supportsBanNotifications = false }
        ownClientId = null
        previous?.close()
        if (previous != null) events.publish(ServerDisconnectedEvent(TeamSpeakEventContext(this, EventSource.LIFECYCLE), null, true))
    }

    private companion object {
        const val NICKNAME_IN_USE = 513
        const val NICKNAME_RETRY_NANOS = 30_000_000_000L
    }
}

data class ConnectionLost(val cause: Throwable?)
