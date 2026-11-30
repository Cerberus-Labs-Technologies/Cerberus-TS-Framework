package labs.cerberus.ts.event

import labs.cerberus.ts.query.*
import labs.cerberus.ts.teamspeak.*
import java.util.Collections

/** Decodes notifications without additional Query requests. All snapshots are replaced, never edited. */
internal class TeamSpeakEventDispatcher(private val server: TeamSpeakServer) {
    private val clients = mutableMapOf<Int, Client>()
    private val channels = mutableMapOf<Int, Channel>()
    private var observed: Map<Int, Client>? = null

    @Synchronized fun reset() { clients.clear(); channels.clear(); observed = null }
    @Synchronized fun rememberClients(values: List<Client>) {
        clients.clear(); values.forEach { clients[it.id] = it.copy(properties = frozen(it.properties)) }
    }
    @Synchronized fun rememberChannels(values: List<Channel>) {
        channels.clear(); values.forEach { channels[it.id] = it.copy(properties = frozen(it.properties)) }
    }

    @Synchronized fun decode(notification: QueryNotification): List<TeamSpeakEvent> = buildList {
        notification.rows.forEach { fields ->
            val context = TeamSpeakEventContext(server, EventSource.NOTIFICATION, fields)
            val row = context.properties
            val id = row.positive("clid")
            val previous = clients[id]
            val from = row.nonnegative("cfid") ?: previous?.channelId?.takeIf { it > 0 }
            when (notification.name) {
                "notifycliententerview" -> {
                    if (id == null) return@forEach
                    val to = row.positive("ctid") ?: row.positive("cid") ?: return@forEach
                    val client = client(row, id, to)
                    clients[id] = client
                    add(ClientEnterViewEvent(context, client, row.nonnegative("cfid"), to))
                    // Subscription changes (reason 2), or entering from another channel, are not joins.
                    if (row.nonnegative("cfid") == 0 && row["reasonid"]?.toIntOrNull() != 2)
                        add(ClientJoinEvent(context, client))
                }
                "notifyclientleftview" -> {
                    if (id == null) return@forEach
                    val to = row.nonnegative("ctid")
                    clients.remove(id)
                    observed = observed?.minus(id)
                    add(ClientLeaveViewEvent(context, id, previous, from, to))
                    val reason = row["reasonid"]?.toIntOrNull()
                    if (reason != 2 && (to == 0 || to == null && reason !in setOf(0, 1, 4, 9))) {
                        add(ClientQuitEvent(context, id, previous, from))
                        if (reason == 5) add(ClientKickEvent(context, id, previous, true, from, to))
                        if (reason == 6) add(ClientBanEvent(context, id, previous, row["bantime"]?.toLongOrNull()?.takeIf { it >= 0 }))
                    }
                }
                "notifyclientmoved" -> {
                    if (id == null) return@forEach
                    val to = row.positive("ctid") ?: return@forEach
                    val next = previous?.let { client(it.properties, id, to) }
                    if (next != null) clients[id] = next
                    add(ClientMoveEvent(context, id, next, from, to))
                    if (row["reasonid"] == "4") add(ClientKickEvent(context, id, next, false, from, to))
                }
                "notifytextmessage" -> {
                    val sender = row.positive("invokerid") ?: return@forEach
                    if (sender == server.ownClientId) return@forEach
                    val mode = row["targetmode"]?.toIntOrNull()?.takeIf { it in 1..3 } ?: return@forEach
                    add(ClientTextMessageEvent(context, sender, clients[sender], row["invokeruid"],
                        row["invokername"].orEmpty(), mode, row.nonnegative("target"), row["msg"].orEmpty()))
                }
                "notifyclientpoke" -> {
                    val sender = row.positive("invokerid") ?: return@forEach
                    add(ClientPokeEvent(context, sender, clients[sender], row["msg"].orEmpty()))
                }
                "notifyclientupdated" -> {
                    if (id == null) return@forEach
                    val changes = frozen(row.filter { (key, value) -> key.startsWith("client_") && previous?.properties?.get(key) != value &&
                        (key != "client_servergroups" || groups(previous?.properties?.get(key)) != groups(value)) })
                    val next = previous?.let { client(it.properties + changes, id, it.channelId) }
                    if (next != null) clients[id] = next
                    addAll(changes(context, id, previous, next, changes))
                }
                "notifyclientchannelgroupchanged" -> {
                    if (id == null) return@forEach
                    val cid = row.positive("cid") ?: return@forEach
                    val group = row.positive("cgid") ?: return@forEach
                    val next = previous?.takeIf { it.channelId == cid }?.let {
                        client(it.properties + mapOf("client_channel_group_id" to "$group") +
                            row["cgi"]?.let { inherited -> mapOf("client_channel_group_inherited_channel_id" to inherited) }.orEmpty(), id, cid)
                    }
                    if (next != null) clients[id] = next
                    add(ClientChannelGroupChangeEvent(context, id, next ?: previous, cid,
                        previous?.takeIf { it.channelId == cid }?.properties?.positive("client_channel_group_id"), group, row.nonnegative("cgi")))
                }
                "notifyservergroupclientadded", "notifyservergroupclientdeleted" -> {
                    if (id == null || previous == null) return@forEach
                    val group = row.positive("sgid") ?: return@forEach
                    val old = groups(previous.properties["client_servergroups"]) ?: return@forEach
                    val groups = if (notification.name.endsWith("added")) old + group else old - group
                    val next = client(previous.properties + mapOf("client_servergroups" to groups.sorted().joinToString(",")), id, previous.channelId)
                    clients[id] = next
                    if (old != groups) add(ClientServerGroupsChangeEvent(context, id, next, old, immutableSet(groups)))
                }
                "notifychannelcreated", "notifychanneledited", "notifychannelmoved", "notifychanneldeleted",
                "notifychanneldescriptionchanged", "notifychannelpasswordchanged" -> {
                    val cid = row.positive("cid") ?: return@forEach
                    val old = channels[cid]
                    val changes = frozen(row.filterKeys { it.startsWith("channel_") })
                    val parent = row.nonnegative("cpid") ?: row.nonnegative("pid") ?: old?.parentId ?: 0
                    val next = when (notification.name) {
                        "notifychanneldeleted" -> null
                        else -> Channel.from(frozen(old?.properties.orEmpty() + changes + mapOf("cid" to "$cid", "pid" to "$parent")))
                    }
                    if (next == null) channels.remove(cid) else channels[cid] = next
                    when (notification.name) {
                        "notifychannelcreated" -> add(ChannelCreateEvent(context, cid, next))
                        "notifychanneledited" -> if (row["reasonid"] != "9" || context.invoker != null)
                            add(ChannelEditEvent(context, cid, next, changes))
                        "notifychannelmoved" -> {
                            val actualParent = row.nonnegative("cpid") ?: row.nonnegative("pid") ?: return@forEach
                            add(ChannelMoveEvent(context, cid, next, old?.parentId, actualParent, row.nonnegative("order")))
                        }
                        "notifychanneldeleted" -> add(ChannelDeleteEvent(context, cid, old))
                        "notifychanneldescriptionchanged" -> add(ChannelDescriptionChangeEvent(context, cid, next))
                        "notifychannelpasswordchanged" -> add(ChannelPasswordChangeEvent(context, cid, next))
                    }
                }
                "notifyserveredited" -> add(ServerEditEvent(context, server.selectedServerId, frozen(row.filterKeys { it.startsWith("virtualserver_") })))
                "notifybanupdate" -> add(BanUpdateEvent(context, row["op"], row.positive("banid")))
            }
        }
    }

    /** First sample is a baseline. Never invent joins, kicks, action times or invokers from a snapshot. */
    @Synchronized fun observe(values: List<Client>): List<TeamSpeakEvent> {
        val previous = observed
        val current = values.associate { it.id to it.copy(properties = frozen(it.properties)) }
        observed = current
        rememberClients(current.values.toList())
        if (previous == null) return emptyList()
        return current.values.flatMap { next ->
            val old = previous[next.id] ?: return@flatMap emptyList()
            // Online IDs are recycled. Unknown or changed UIDs must never be diffed as the same client.
            if (old.uniqueId == null || old.uniqueId != next.uniqueId) return@flatMap emptyList()
            val changes = frozen(next.properties.filter { (key, value) -> key in observedFields &&
                old.properties.containsKey(key) && old.properties[key] != value &&
                (key != "client_servergroups" || groups(old.properties[key]) != groups(value)) })
            changes(TeamSpeakEventContext(server, EventSource.OBSERVATION, changes), next.id, old, next, changes)
        }
    }

    private fun changes(context: TeamSpeakEventContext, id: Int, old: Client?, next: Client?, fields: QueryRow): List<TeamSpeakEvent> = buildList {
        if (fields.isEmpty()) return@buildList
        add(ClientUpdateEvent(context, id, next, old, fields))
        fields["client_nickname"]?.let { add(ClientNicknameChangeEvent(context, id, next, old?.nickname, it)) }
        if (fields.keys.any { it in setOf("client_away", "client_away_message") })
            add(ClientAwayChangeEvent(context, id, next, old?.properties?.flag("client_away"),
                next?.properties?.flag("client_away") ?: fields.flag("client_away"), next?.properties?.get("client_away_message") ?: fields["client_away_message"]))
        if (fields.keys.any { it in setOf("client_input_muted", "client_output_muted") })
            add(ClientMuteChangeEvent(context, id, next, old?.properties?.flag("client_input_muted"),
                next?.properties?.flag("client_input_muted") ?: fields.flag("client_input_muted"), old?.properties?.flag("client_output_muted"),
                next?.properties?.flag("client_output_muted") ?: fields.flag("client_output_muted")))
        fields["client_servergroups"]?.let { value -> groups(value)?.let {
            add(ClientServerGroupsChangeEvent(context, id, next, groups(old?.properties?.get("client_servergroups")), it))
        } }
        if (fields.keys.any { it in setOf("client_channel_group_id", "client_channel_group_inherited_channel_id") })
            (next?.properties?.positive("client_channel_group_id") ?: fields.positive("client_channel_group_id"))?.let { group ->
            next?.channelId?.takeIf { it > 0 }?.let { channel ->
                // A move may change the channel group; its old group belonged to a different channel.
                add(ClientChannelGroupChangeEvent(context, id, next, channel,
                    old?.takeIf { it.channelId == channel }?.properties?.positive("client_channel_group_id"), group,
                    next.properties.nonnegative("client_channel_group_inherited_channel_id")))
            }
        }
    }

    private fun client(row: QueryRow, id: Int, channel: Int) = Client.from(frozen(row + mapOf("clid" to "$id", "cid" to "$channel")))
    private fun groups(value: String?): Set<Int>? {
        if (value == null) return null
        if (value.isEmpty()) return emptySet()
        val parts = value.split(',').map { it.toIntOrNull()?.takeIf { id -> id > 0 } ?: return null }
        return immutableSet(parts.toSet())
    }
    private fun QueryRow.positive(key: String) = this[key]?.toIntOrNull()?.takeIf { it > 0 }
    private fun QueryRow.nonnegative(key: String) = this[key]?.toIntOrNull()?.takeIf { it >= 0 }
    private fun QueryRow.flag(key: String): Boolean? = when (this[key]) { "0" -> false; "1" -> true; else -> null }
    private fun frozen(row: QueryRow): QueryRow = Collections.unmodifiableMap(LinkedHashMap(row))
    private fun immutableSet(values: Set<Int>): Set<Int> = Collections.unmodifiableSet(LinkedHashSet(values))
    companion object {
        private val observedFields = setOf("client_nickname", "client_away", "client_away_message", "client_input_muted",
            "client_output_muted", "client_input_hardware", "client_output_hardware", "client_is_recording",
            "client_is_priority_speaker", "client_is_talker", "client_talk_power", "client_servergroups",
            "client_channel_group_id", "client_channel_group_inherited_channel_id")
    }
}
