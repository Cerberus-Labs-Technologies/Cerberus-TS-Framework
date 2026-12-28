package labs.cerberus.ts

import labs.cerberus.ts.command.*
import labs.cerberus.ts.command.Commands.commandSpec
import labs.cerberus.ts.event.EventBus
import labs.cerberus.ts.query.ConnectionConfig
import labs.cerberus.ts.service.*
import labs.cerberus.ts.teamspeak.TeamSpeakServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.*

class PermissionServiceTest {
    @TempDir lateinit var directory: Path
    private val path get() = directory.resolve("permissions.json")

    @Test fun `subjects lists everybody with an entry`() {
        val permissions = PermissionService(path)
        assertEquals(emptyList(), permissions.subjects())
        permissions.grantUser("alice", "music.play", 1)
        permissions.createGroup("djs"); permissions.addMember("bob", "djs")
        assertEquals(listOf(PermissionSubject("alice", mapOf("music.play" to 1), emptySet()), PermissionSubject("bob", emptyMap(), setOf("djs"))),
            PermissionService(path).subjects())
    }

    @Test fun `a deleted group leaves no reference behind`() {
        val permissions = PermissionService(path)
        listOf("base", "djs", "staff").forEach(permissions::createGroup)
        permissions.grantGroup("djs", "music.play", 1)
        permissions.inherit("djs", "base"); permissions.inherit("staff", "djs"); permissions.inherit("staff", "base")
        permissions.addMember("alice", "djs"); permissions.addMember("alice", "staff"); permissions.linkServerGroup("djs", 42)
        assertTrue(permissions.allows("alice", "music.play")); assertTrue(permissions.allows("bob", "music.play", setOf(42)))
        permissions.deleteGroup("djs")
        // A dangling reference would keep the bot from starting.
        for (service in listOf(permissions, PermissionService(path))) {
            assertEquals(listOf("base", "staff"), service.groups().map { it.id })
            assertEquals(setOf("base"), service.findGroup("staff")!!.parents); assertEquals(setOf("staff"), service.findSubject("alice")!!.groups)
            assertFalse(service.allows("alice", "music.play")); assertFalse(service.allows("bob", "music.play", setOf(42)))
        }
        assertFails { permissions.deleteGroup("djs") }
    }

    @Test fun `an inheritance can be taken back`() {
        val permissions = PermissionService(path)
        permissions.createGroup("base"); permissions.createGroup("djs"); permissions.grantGroup("base", "music.play", 1)
        permissions.inherit("djs", "base"); permissions.addMember("alice", "djs")
        assertTrue(permissions.allows("alice", "music.play"))
        permissions.removeInheritance("djs", "base")
        assertFalse(permissions.allows("alice", "music.play")); assertFalse(PermissionService(path).allows("alice", "music.play"))
        permissions.inherit("base", "djs")
    }

    @Test fun `group names read like names but stay unambiguous`() {
        val permissions = PermissionService(path)
        for (name in listOf("djs", "Radio DJs", "Mädchen für alles", "1. Liga", "team-a_b", "x")) permissions.createGroup(name)
        for (name in listOf("", " ", " djs", "djs ", "-x", ".", "a\nb", "a\"b", "a/b", "x".repeat(41))) assertFails(name) { permissions.createGroup(name) }
        // Commands and people would mix up names that differ in capitals only.
        assertFails { permissions.createGroup("DJs") }; assertFails { permissions.createGroup("radio djs") }
        permissions.createGroup("y".repeat(40))
        assertEquals(7, PermissionService(path).groups().size)
    }

    @Test fun `a decision names the entry and the way it was reached`() {
        val permissions = PermissionService(path)
        listOf("base", "djs", "muted").forEach(permissions::createGroup)
        fun decide(person: String, name: String, serverGroups: Set<Int> = emptySet()) = permissions.decide(person, name, serverGroups)
        assertNull(decide("alice", "music.play"))
        permissions.grantGroup("base", "music.*", 2); permissions.inherit("djs", "base"); permissions.addMember("alice", "djs")
        assertEquals(PermissionDecision(2, "music.*", listOf("djs", "base")), decide("alice", "music.play"))
        permissions.linkServerGroup("muted", 42); permissions.grantGroup("muted", "music.play", 0)
        assertEquals(PermissionDecision(0, "music.play", listOf("muted")), decide("alice", "music.play", setOf(42)))
        assertEquals(2, decide("alice", "music.play", setOf(41))!!.value)
        permissions.grantUser("alice", "*", 1)
        assertEquals(PermissionDecision(1, "*", emptyList()), decide("alice", "music.play", setOf(42)))
        permissions.grantUser("alice", "music.play", -3)
        assertEquals(PermissionDecision(-3, "music.play", emptyList()), decide("alice", "music.play"))
        for (person in listOf("alice", "bob")) for (name in listOf("music.play", "music.stop", "other")) for (groups in listOf(emptySet(), setOf(42)))
            assertEquals(permissions.value(person, name, groups), decide(person, name, groups)?.value, "$person $name $groups")
    }

    @Test fun `memberships include linked server groups`() {
        val permissions = PermissionService(path)
        listOf("djs", "staff").forEach(permissions::createGroup)
        permissions.addMember("alice", "staff"); permissions.linkServerGroup("djs", 42)
        assertEquals(setOf("staff"), permissions.memberships("alice", emptySet())); assertEquals(setOf("staff", "djs"), permissions.memberships("alice", setOf(42)))
        assertEquals(setOf("djs"), permissions.memberships("bob", setOf(7, 42)))
    }

    @Test fun `the command list names what each command demands`(): Unit = TeamSpeakServer(ConnectionConfig(password = "test"), EventBus()) { error("offline") }.use { server ->
        val commands = CommandService(server, PermissionService(path)); commands.installBuiltins()
        var enabled = true
        commands.registerCommand(commandSpec("play", "song").description("Titel abspielen").permission("music.play", 4).executor { }.build(), available = { enabled })
        val play = CommandService.Requirement("play", "Titel abspielen", "music.play", 4)
        assertEquals(play, commands.requirements().single { "play" in it.name })
        assertEquals(CommandService.Requirement("grant", "Grant user permission: <uid> <permission> <value>", "cerberus.permissions.manage", 1),
            commands.requirements().single { it.name == "grant" })
        assertNull(commands.requirements().single { it.name == "help" }.permission)
        assertEquals(commands.requirements().map { it.name }.sorted(), commands.requirements().map { it.name })
        // No permission makes a console command work in chat.
        var replies = 0
        commands.registerConsole("web-setup", "Einrichtung", "cerberus.web.admin") { it.reply("ok") }
        assertTrue(commands.requirements().none { it.name == "web-setup" })
        commands.console("web-setup") { assertEquals("ok", it); replies++ }; assertEquals(1, replies)
        // Aliases lead to the same command, and a disabled plugin cannot run any.
        assertTrue(commands.requirements().none { it.name == "song" })
        enabled = false; assertTrue(commands.requirements().none { it.name == "play" })
    }
}
