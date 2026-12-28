package labs.cerberus.ts.web

import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.query.*
import labs.cerberus.ts.rest.*
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.Client
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import java.util.concurrent.ConcurrentHashMap

/**
 * Who may use which chat command. These permissions belong to the framework, not to TeamSpeak.
 * Identities and names travel in bodies and queries: Base64 contains slashes, which paths refuse.
 */
class WebPermissionApi(server: TeamSpeakServer, private val permissions: PermissionService, private val commands: CommandService,
    /** Receives full access at every start, so taking it away here would not last. */
    private val admin: String?, rest: RestService) : TeamSpeakWebApi(server), AutoCloseable {
    data class PersonPermission(val uniqueId: String, val permission: String)
    data class PersonGrant(val uniqueId: String, val permission: String, val value: Int)
    data class GroupPermission(val group: String, val permission: String)
    data class GroupGrant(val group: String, val permission: String, val value: Int)
    data class Membership(val uniqueId: String, val group: String)
    data class Inheritance(val group: String, val parent: String)
    data class GroupLink(val group: String, val serverGroup: Int?)
    data class GroupName(val group: String)

    /** Last known nicknames; empty for identities the server does not know. */
    private val names = ConcurrentHashMap<String, String>()
    private val registration = rest.registerController(Controller())

    private fun online(): List<Client> = server.clients().filterNot { it.isQueryClient }
        .onEach { client -> client.uniqueId?.let { names[it] = client.nickname } }
    private fun lookUp(uniqueId: String): QueryRow? =
        try { run("clientgetnamefromuid", mapOf("cluid" to uniqueId)).rows.firstOrNull() } catch (e: QueryException) { if (e.error.id == 512) null else throw e }
            .also { names[uniqueId] = it?.get("name").orEmpty() }
    private fun name(uniqueId: String) = names[uniqueId]?.takeIf(String::isNotEmpty)
    private fun label(uniqueId: String) = name(uniqueId) ?: uniqueId
    private fun unknown() = RestException(404, "Diese Identität ist dem TeamSpeak-Server nicht bekannt. Eindeutige ID prüfen.")

    /** A mistyped identity would be stored and then never match anybody. */
    private fun person(uniqueId: String) {
        if (permissions.findSubject(uniqueId) != null) return
        if (uniqueId.isBlank()) throw unknown()
        query { if (online().none { it.uniqueId == uniqueId } && lookUp(uniqueId) == null) throw unknown() }
    }
    private fun group(id: String) = permissions.findGroup(id) ?: throw RestException(404, "Die Gruppe „$id“ existiert nicht mehr.")
    private fun permission(name: String) {
        if (!PermissionService.validPermission(name))
            throw RestException(400, "Ein Recht besteht aus Buchstaben, Ziffern, _ und -, getrennt durch Punkte, zum Beispiel cerberus.music.control oder cerberus.*")
    }
    private fun changeable(uniqueId: String, permission: String) {
        if (uniqueId == admin && permission == "*")
            throw RestException(409, "Dieser Vollzugriff steht in der Bot-Konfiguration und wird bei jedem Start neu gesetzt. Er lässt sich nur dort ändern.")
    }
    private fun verdict(value: Int) = if (value <= 0) "verboten" else "erlaubt" + if (value == 1) "" else ", Wert $value"
    private fun notSet() = RestException(404, "Dieses Recht ist nicht mehr gesetzt.")
    /** The checks above give the reasons; this remains if a chat command changes something in between. */
    private fun change(action: () -> Unit) = try { action() }
        catch (_: NoSuchElementException) { throw changedMeanwhile() }
        catch (_: IllegalArgumentException) { throw changedMeanwhile() }
    private fun changedMeanwhile() = RestException(409, "Die Rechte wurden gerade an anderer Stelle geändert. Bitte noch einmal versuchen.")
    private fun entries(values: Map<String, Int>) = values.toSortedMap().map { (name, value) -> mapOf("name" to name, "value" to value) }

    @RestController("/api/web/bot-permissions")
    inner class Controller {
        @RequestMapping(RequestMethod.GET, "")
        fun overview(): Map<String, Any?> {
            val people = permissions.subjects().filter { it.permissions.isNotEmpty() || it.groups.isNotEmpty() }
            if (server.isConnected) try {
                online()
                // The rest follows with the next requests, so that many entries do not fill the command budget at once.
                people.map { it.id }.filterNot(names::containsKey).take(5).forEach(::lookUp)
            } catch (_: QueryException) { } catch (_: QueryDisconnectedException) { }
            return mapOf("prefix" to commands.prefix, "commands" to commands.requirements(),
                "people" to people.map { mapOf("uniqueId" to it.id, "nickname" to name(it.id), "fixed" to (it.id == admin),
                    "permissions" to entries(it.permissions), "groups" to it.groups.sorted()) },
                "groups" to permissions.groups().map { group -> mapOf("id" to group.id, "permissions" to entries(group.permissions),
                    "parents" to group.parents.sorted(), "serverGroup" to group.serverGroup, "members" to people.filter { group.id in it.groups }.map { it.id }) })
        }
        /** The same decision as in chat, including groups the person has through TeamSpeak server groups. */
        @RequestMapping(RequestMethod.GET, "/access")
        fun access(@RequestParam("uniqueId") uniqueId: String): Map<String, Any?> {
            val stored = permissions.findSubject(uniqueId) != null
            val complete = server.isConnected
            val serverGroups = if (!complete && stored) emptySet() else query {
                val present = online().find { it.uniqueId == uniqueId }
                if (present != null) present.properties["client_servergroups"].orEmpty().split(',').mapNotNull(String::toIntOrNull).toSet()
                else {
                    val known = lookUp(uniqueId)
                    if (known == null && !stored) throw unknown()
                    known?.get("cldbid")?.let { id -> rows("servergroupsbyclientid", mapOf("cldbid" to id)).mapNotNull { it["sgid"]?.toIntOrNull() }.toSet() }.orEmpty()
                }
            }
            val direct = permissions.findSubject(uniqueId)?.groups.orEmpty()
            return mapOf("nickname" to name(uniqueId), "complete" to complete,
                "groups" to permissions.memberships(uniqueId, serverGroups).sorted().map { mapOf("id" to it, "direct" to (it in direct)) },
                "commands" to commands.requirements().map { command ->
                    val decision = command.permission?.let { permissions.decide(uniqueId, it, serverGroups) }
                    mapOf("name" to command.name, "allowed" to (command.permission == null || (decision?.value ?: 0) >= command.minimum),
                        "value" to decision?.value, "entry" to decision?.entry, "groups" to decision?.groups.orEmpty())
                })
        }
        @RequestMapping(RequestMethod.PUT, "/people/permissions")
        fun grantPerson(@RequestBody body: PersonGrant, request: RestRequest) {
            permission(body.permission); person(body.uniqueId); changeable(body.uniqueId, body.permission)
            request.auditDetail = "${label(body.uniqueId)}: ${body.permission} ${verdict(body.value)}"
            permissions.grantUser(body.uniqueId, body.permission, body.value)
        }
        @RequestMapping(RequestMethod.DELETE, "/people/permissions")
        fun revokePerson(@RequestBody body: PersonPermission, request: RestRequest) {
            changeable(body.uniqueId, body.permission)
            if (permissions.findSubject(body.uniqueId)?.permissions?.containsKey(body.permission) != true) throw notSet()
            request.auditDetail = "${label(body.uniqueId)}: ${body.permission}"
            permissions.removeUserPermission(body.uniqueId, body.permission)
        }
        @RequestMapping(RequestMethod.PUT, "/people/groups")
        fun join(@RequestBody body: Membership, request: RestRequest) {
            group(body.group); person(body.uniqueId)
            request.auditDetail = "${label(body.uniqueId)} in ${body.group}"
            change { permissions.addMember(body.uniqueId, body.group) }
        }
        @RequestMapping(RequestMethod.DELETE, "/people/groups")
        fun leave(@RequestBody body: Membership, request: RestRequest) {
            if (permissions.findSubject(body.uniqueId)?.groups?.contains(body.group) != true) throw RestException(404, "Diese Person ist nicht mehr in der Gruppe.")
            request.auditDetail = "${label(body.uniqueId)} aus ${body.group}"
            permissions.removeMember(body.uniqueId, body.group)
        }
        @RequestMapping(RequestMethod.POST, "/groups")
        fun create(@RequestBody body: GroupName, request: RestRequest) {
            if (!PermissionService.validGroupName(body.group))
                throw RestException(400, "Gruppenname: 1 bis 40 Buchstaben, Ziffern, Leerzeichen, Punkt, _ oder -. Er beginnt mit einem Buchstaben oder einer Ziffer.")
            permissions.groups().find { it.id.equals(body.group, ignoreCase = true) }?.let { throw RestException(409, "Die Gruppe „${it.id}“ gibt es bereits.") }
            request.auditDetail = body.group
            change { permissions.createGroup(body.group) }
        }
        @RequestMapping(RequestMethod.DELETE, "/groups")
        fun delete(@RequestBody body: GroupName, request: RestRequest) {
            group(body.group)
            request.auditDetail = body.group
            change { permissions.deleteGroup(body.group) }
        }
        @RequestMapping(RequestMethod.PUT, "/groups/permissions")
        fun grantGroup(@RequestBody body: GroupGrant, request: RestRequest) {
            permission(body.permission); group(body.group)
            request.auditDetail = "Gruppe ${body.group}: ${body.permission} ${verdict(body.value)}"
            change { permissions.grantGroup(body.group, body.permission, body.value) }
        }
        @RequestMapping(RequestMethod.DELETE, "/groups/permissions")
        fun revokeGroup(@RequestBody body: GroupPermission, request: RestRequest) {
            if (body.permission !in group(body.group).permissions) throw notSet()
            request.auditDetail = "Gruppe ${body.group}: ${body.permission}"
            change { permissions.removeGroupPermission(body.group, body.permission) }
        }
        @RequestMapping(RequestMethod.PUT, "/groups/parents")
        fun inherit(@RequestBody body: Inheritance, request: RestRequest) {
            group(body.group); group(body.parent)
            if (body.group == body.parent) throw RestException(409, "Eine Gruppe kann keine Rechte von sich selbst übernehmen.")
            if (reaches(body.parent, body.group)) throw RestException(409, "„${body.parent}“ übernimmt selbst schon Rechte von „${body.group}“.")
            request.auditDetail = "${body.group} übernimmt Rechte von ${body.parent}"
            change { permissions.inherit(body.group, body.parent) }
        }
        @RequestMapping(RequestMethod.DELETE, "/groups/parents")
        fun disinherit(@RequestBody body: Inheritance, request: RestRequest) {
            if (body.parent !in group(body.group).parents) throw RestException(404, "Diese Übernahme besteht nicht mehr.")
            request.auditDetail = "${body.group} übernimmt keine Rechte mehr von ${body.parent}"
            change { permissions.removeInheritance(body.group, body.parent) }
        }
        @RequestMapping(RequestMethod.PUT, "/groups/server-group")
        fun link(@RequestBody body: GroupLink, request: RestRequest) {
            group(body.group)
            request.auditDetail = if (body.serverGroup == null) "${body.group} gilt für keine Servergruppe mehr" else {
                val target = query { run("servergrouplist").rows.find { it["sgid"] == "${body.serverGroup}" } } ?: throw RestException(404, "Diese Servergruppe existiert nicht mehr.")
                if (target["type"] != "1") throw RestException(400, "In Vorlagen- und Query-Gruppen ist niemand Mitglied. Eine normale Servergruppe wählen.")
                "${body.group} gilt für die Servergruppe ${target["name"].orEmpty()}"
            }
            change { permissions.linkServerGroup(body.group, body.serverGroup) }
        }
        private fun reaches(from: String, target: String): Boolean = permissions.findGroup(from)?.parents.orEmpty().any { it == target || reaches(it, target) }
    }
    override fun close() = registration.close()
}
