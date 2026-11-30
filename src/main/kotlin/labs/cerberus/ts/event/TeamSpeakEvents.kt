package labs.cerberus.ts.event

import labs.cerberus.ts.query.QueryRow
import labs.cerberus.ts.teamspeak.Channel
import labs.cerberus.ts.teamspeak.Client
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import java.util.Collections

/** Notifications describe completed actions and cannot be cancelled. */
enum class EventSource { NOTIFICATION, OBSERVATION, LIFECYCLE }
data class EventInvoker(val clientId: Int?, val uniqueId: String?, val nickname: String?)

/** A stable copy of the fields actually supplied by the server, with no invented invoker. */
class TeamSpeakEventContext(val server: TeamSpeakServer, val source: EventSource, properties: QueryRow = emptyMap()) {
    val properties: QueryRow = Collections.unmodifiableMap(LinkedHashMap(properties))
    val invoker: EventInvoker? = if (properties.keys.any { it in setOf("invokerid", "invokeruid", "invokername") })
        EventInvoker(properties["invokerid"]?.toIntOrNull(), properties["invokeruid"], properties["invokername"]) else null
}
interface TeamSpeakEvent {
    val context: TeamSpeakEventContext
    val server: TeamSpeakServer get() = context.server
    val source: EventSource get() = context.source
    val properties: QueryRow get() = context.properties
    val invoker: EventInvoker? get() = context.invoker
}
interface ClientEvent : TeamSpeakEvent {
    val clientId: Int
    /** Last observed snapshot, possibly absent for clients not yet seen. Never use this for authorization. */
    val client: Client?
}
interface ChannelEvent : TeamSpeakEvent {
    val channelId: Int
    val channel: Channel?
}
interface ReasonedEvent : TeamSpeakEvent {
    /** Retains unknown future protocol values; null means the server omitted the reason. */
    val reasonId: Int? get() = properties["reasonid"]?.toIntOrNull()
    val reasonMessage: String? get() = properties["reasonmsg"]
}

/** Includes subscription/view changes. A server join additionally emits ClientJoinEvent. */
data class ClientEnterViewEvent(override val context: TeamSpeakEventContext, override val client: Client,
    val fromChannelId: Int?, val toChannelId: Int) : ClientEvent, ReasonedEvent {
    override val clientId get() = client.id
}
data class ClientJoinEvent(override val context: TeamSpeakEventContext, override val client: Client) : ClientEvent, ReasonedEvent {
    override val clientId get() = client.id
}
data class ClientLeaveViewEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val fromChannelId: Int?, val toChannelId: Int?) : ClientEvent, ReasonedEvent
/** A quit is emitted for a server departure, including kicks, bans and timeouts, not an unsubscribe. */
data class ClientQuitEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val fromChannelId: Int?) : ClientEvent, ReasonedEvent
data class ClientMoveEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val fromChannelId: Int?, val toChannelId: Int) : ClientEvent, ReasonedEvent
data class ClientKickEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val fromServer: Boolean, val fromChannelId: Int?, val toChannelId: Int?) : ClientEvent, ReasonedEvent
data class ClientBanEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val durationSeconds: Long?) : ClientEvent, ReasonedEvent

data class ClientTextMessageEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val uniqueId: String?, val nickname: String, val targetMode: Int,
    val targetId: Int?, val message: String) : ClientEvent
data class ClientPokeEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val message: String) : ClientEvent

/** Changes contains only supplied, changed fields. Observation events have no invoker or exact action time. */
data class ClientUpdateEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val previous: Client?, val changes: QueryRow) : ClientEvent
data class ClientNicknameChangeEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val previousNickname: String?, val nickname: String) : ClientEvent
data class ClientAwayChangeEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val previousAway: Boolean?, val away: Boolean?, val message: String?) : ClientEvent
data class ClientMuteChangeEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val previousInputMuted: Boolean?, val inputMuted: Boolean?,
    val previousOutputMuted: Boolean?, val outputMuted: Boolean?) : ClientEvent
data class ClientServerGroupsChangeEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val previousGroups: Set<Int>?, val groups: Set<Int>) : ClientEvent {
    val addedGroups: Set<Int> get() = if (previousGroups == null) emptySet() else groups - previousGroups
    val removedGroups: Set<Int> get() = if (previousGroups == null) emptySet() else previousGroups - groups
}
data class ClientChannelGroupChangeEvent(override val context: TeamSpeakEventContext, override val clientId: Int,
    override val client: Client?, val channelId: Int, val previousGroupId: Int?, val groupId: Int,
    val inheritedChannelId: Int?) : ClientEvent

data class ChannelCreateEvent(override val context: TeamSpeakEventContext, override val channelId: Int,
    override val channel: Channel?) : ChannelEvent, ReasonedEvent

data class ChannelEditEvent(override val context: TeamSpeakEventContext, override val channelId: Int,
    override val channel: Channel?, val changes: QueryRow) : ChannelEvent, ReasonedEvent

data class ChannelMoveEvent(override val context: TeamSpeakEventContext, override val channelId: Int,
    override val channel: Channel?, val previousParentId: Int?, val parentId: Int, val order: Int?) : ChannelEvent, ReasonedEvent

data class ChannelDeleteEvent(override val context: TeamSpeakEventContext, override val channelId: Int,
    override val channel: Channel?) : ChannelEvent, ReasonedEvent

data class ChannelDescriptionChangeEvent(override val context: TeamSpeakEventContext, override val channelId: Int,
    override val channel: Channel?) : ChannelEvent, ReasonedEvent

data class ChannelPasswordChangeEvent(override val context: TeamSpeakEventContext, override val channelId: Int,
    override val channel: Channel?) : ChannelEvent, ReasonedEvent

data class ServerEditEvent(override val context: TeamSpeakEventContext, val serverId: Int,
    val changes: QueryRow) : TeamSpeakEvent, ReasonedEvent
/** TS6's optional bans subscription. The protocol operation and fields are retained unchanged. */
data class BanUpdateEvent(override val context: TeamSpeakEventContext, val operation: String?, val banId: Int?) : TeamSpeakEvent
/** Fired after plugins are enabled, on the first connection and on every successful reconnection. */
data class ServerConnectedEvent(override val context: TeamSpeakEventContext, val reconnect: Boolean) : TeamSpeakEvent
data class ServerDisconnectedEvent(override val context: TeamSpeakEventContext, val cause: Throwable?,
    val intentional: Boolean) : TeamSpeakEvent
