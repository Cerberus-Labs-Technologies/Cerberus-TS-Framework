package labs.cerberus.ts

import com.fasterxml.jackson.databind.JsonNode
import labs.cerberus.ts.command.CommandService
import labs.cerberus.ts.command.Commands.commandSpec
import labs.cerberus.ts.service.PermissionService
import labs.cerberus.ts.web.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.*

class WebPermissionTest {
    @TempDir lateinit var directory: Path
    private val root = "/api/web/bot-permissions"
    private val alice = "fixture-alice"
    private val gone = "fixture-gone"
    // Real identities are Base64 and may contain characters that no path can carry.
    private val owner = "Ow/ner+Fixture/0123456789abc="
    private val permissions by lazy { PermissionService(directory.resolve("permissions.json")) }

    private fun fixture() = WebFixture(directory) { server, rest ->
        permissions.grantUser(owner, "*", 1)
        val commands = CommandService(server, permissions, "#").apply {
            installBuiltins()
            registerCommand(commandSpec("play", "p").description("Titel abspielen").permission("music.play").executor { }.build())
            registerCommand(commandSpec("wipe").description("Alles leeren").permission("music.wipe", 4).executor { }.build())
        }
        listOf(WebPermissionApi(server, permissions, commands, owner, rest))
    }
    private fun WebFixture.overview() = expect(200, "GET", root)
    private fun WebFixture.person(uniqueId: String): JsonNode? = overview()["people"].find { it["uniqueId"].asText() == uniqueId }
    private fun WebFixture.group(name: String): JsonNode = overview()["groups"].single { it["id"].asText() == name }
    private fun WebFixture.access(uniqueId: String) = expect(200, "GET", "$root/access?uniqueId=${java.net.URLEncoder.encode(uniqueId, "UTF-8")}")
    private fun WebFixture.command(uniqueId: String, name: String) = access(uniqueId)["commands"].single { it["name"].asText() == name }
    private fun WebFixture.last() = audit().first().let { it["action"].asText() to it["detail"].asText() }
    private fun error(node: JsonNode) = node["error"].asText()

    @Test fun `rights of a person are granted denied and removed`(): Unit = fixture().use { f ->
        assertNull(f.person(alice)); assertFalse(f.command(alice, "play")["allowed"].asBoolean())
        f.expect(204, "PUT", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.play", "value" to 1))
        assertTrue(permissions.allows(alice, "music.play"))
        assertEquals("Bot-Recht gesetzt" to "UI-Testnutzer: music.play erlaubt", f.last())
        f.person(alice)!!.let {
            assertEquals("UI-Testnutzer", it["nickname"].asText()); assertFalse(it["fixed"].asBoolean())
            assertEquals(listOf("music.play" to 1), it["permissions"].map { entry -> entry["name"].asText() to entry["value"].asInt() })
        }
        f.expect(204, "PUT", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.play", "value" to 0))
        assertFalse(permissions.allows(alice, "music.play")); assertEquals("Bot-Recht gesetzt" to "UI-Testnutzer: music.play verboten", f.last())
        f.expect(204, "PUT", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.*", "value" to 4))
        assertEquals("Bot-Recht gesetzt" to "UI-Testnutzer: music.* erlaubt, Wert 4", f.last())
        f.expect(204, "DELETE", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.play"))
        assertEquals("Bot-Recht entfernt" to "UI-Testnutzer: music.play", f.last())
        assertTrue(permissions.allows(alice, "music.play", minimum = 4))
        f.expect(404, "DELETE", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.play"))
        f.expect(204, "DELETE", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.*"))
        // Somebody without rights and groups is nobody to list.
        assertNull(f.person(alice))
    }

    @Test fun `only identities the server knows can be added`(): Unit = fixture().use { f ->
        fun grant(uniqueId: String, permission: String = "music.play") = f.send("PUT", "$root/people/permissions", mapOf("uniqueId" to uniqueId, "permission" to permission, "value" to 1)).statusCode()
        assertEquals(404, grant("quatsch")); assertEquals(404, grant("")); assertNull(permissions.findSubject("quatsch"))
        f.expect(404, "PUT", "$root/people/groups", mapOf("uniqueId" to "quatsch", "group" to "djs"))
        f.expect(404, "GET", "$root/access?uniqueId=quatsch")
        assertEquals(204, grant(gone)); assertEquals("Schon weg", f.person(gone)!!["nickname"].asText())
        for (permission in listOf("", "music..play", "music.*.x", "mu sic", "größe")) assertEquals(400, grant(alice, permission), permission)
        f.query.close()
        assertEquals(503, grant(alice)); assertEquals(204, grant(gone, "music.wipe"))
    }

    @Test fun `the configured administrator keeps full access`(): Unit = fixture().use { f ->
        assertTrue(f.person(owner)!!["fixed"].asBoolean())
        assertTrue(f.command(owner, "play")["allowed"].asBoolean())
        f.expect(409, "DELETE", "$root/people/permissions", mapOf("uniqueId" to owner, "permission" to "*")).let { assertTrue("Konfiguration" in error(it)) }
        f.expect(409, "PUT", "$root/people/permissions", mapOf("uniqueId" to owner, "permission" to "*", "value" to 0))
        assertTrue(permissions.allows(owner, "anything"))
        f.expect(204, "PUT", "$root/people/permissions", mapOf("uniqueId" to owner, "permission" to "music.play", "value" to 0))
        f.expect(204, "DELETE", "$root/people/permissions", mapOf("uniqueId" to owner, "permission" to "music.play"))
    }

    @Test fun `groups carry rights to members and heirs`(): Unit = fixture().use { f ->
        f.expect(204, "POST", "$root/groups", mapOf("group" to "Radio DJs")); assertEquals("Bot-Gruppe erstellt" to "Radio DJs", f.last())
        f.expect(409, "POST", "$root/groups", mapOf("group" to "radio djs")); f.expect(400, "POST", "$root/groups", mapOf("group" to " x"))
        f.expect(204, "POST", "$root/groups", mapOf("group" to "Basis"))
        f.expect(204, "PUT", "$root/groups/permissions", mapOf("group" to "Basis", "permission" to "music.play", "value" to 1))
        assertEquals("Bot-Recht gesetzt" to "Gruppe Basis: music.play erlaubt", f.last())
        f.expect(204, "PUT", "$root/groups/parents", mapOf("group" to "Radio DJs", "parent" to "Basis"))
        assertEquals("Bot-Gruppe geändert" to "Radio DJs übernimmt Rechte von Basis", f.last())
        f.expect(409, "PUT", "$root/groups/parents", mapOf("group" to "Basis", "parent" to "Radio DJs")).let { assertTrue("Radio DJs" in error(it) && "Basis" in error(it)) }
        f.expect(409, "PUT", "$root/groups/parents", mapOf("group" to "Basis", "parent" to "Basis"))
        f.expect(204, "PUT", "$root/people/groups", mapOf("uniqueId" to alice, "group" to "Radio DJs"))
        assertEquals("Bot-Gruppe zugewiesen" to "UI-Testnutzer in Radio DJs", f.last())
        assertEquals(listOf(alice), f.group("Radio DJs")["members"].map { it.asText() }); assertEquals(listOf("Basis"), f.group("Radio DJs")["parents"].map { it.asText() })
        f.command(alice, "play").let { assertTrue(it["allowed"].asBoolean()); assertEquals("music.play", it["entry"].asText()); assertEquals(listOf("Radio DJs", "Basis"), it["groups"].map { group -> group.asText() }) }
        f.expect(204, "DELETE", "$root/groups/parents", mapOf("group" to "Radio DJs", "parent" to "Basis"))
        assertEquals("Bot-Gruppe geändert" to "Radio DJs übernimmt keine Rechte mehr von Basis", f.last()); assertFalse(permissions.allows(alice, "music.play"))
        f.expect(204, "DELETE", "$root/people/groups", mapOf("uniqueId" to alice, "group" to "Radio DJs"))
        assertEquals("Bot-Gruppe entzogen" to "UI-Testnutzer aus Radio DJs", f.last())
        f.expect(204, "DELETE", "$root/groups/permissions", mapOf("group" to "Basis", "permission" to "music.play"))
        assertEquals("Bot-Recht entfernt" to "Gruppe Basis: music.play", f.last())
        f.expect(204, "DELETE", "$root/groups", mapOf("group" to "Radio DJs")); assertEquals("Bot-Gruppe gelöscht" to "Radio DJs", f.last())
        assertEquals(listOf("Basis"), f.overview()["groups"].map { it["id"].asText() })
        // Everything about a group that is gone, or an assignment that does not exist, is an error with a reason.
        val group = mapOf("group" to "Radio DJs"); val right = group + ("permission" to "music.play"); val heir = group + ("parent" to "Basis"); val member = group + ("uniqueId" to alice)
        for ((method, path, body) in listOf(Triple("DELETE", "groups", group), Triple("PUT", "groups/permissions", right + ("value" to 1)), Triple("DELETE", "groups/permissions", right),
            Triple("PUT", "groups/parents", heir), Triple("DELETE", "groups/parents", heir), Triple("PUT", "groups/server-group", group + ("serverGroup" to null)),
            Triple("PUT", "people/groups", member), Triple("DELETE", "people/groups", member))) assertTrue(error(f.expect(404, method, "$root/$path", body)).isNotBlank())
        f.expect(404, "PUT", "$root/groups/parents", mapOf("group" to "Basis", "parent" to "Radio DJs"))
        f.expect(404, "DELETE", "$root/groups/permissions", mapOf("group" to "Basis", "permission" to "music.play"))
        f.expect(400, "PUT", "$root/groups/permissions", mapOf("group" to "Basis", "permission" to "x y", "value" to 1))
    }

    @Test fun `a linked server group reaches people online and offline`(): Unit = fixture().use { f ->
        f.expect(204, "POST", "$root/groups", mapOf("group" to "Stamm"))
        f.expect(204, "PUT", "$root/groups/permissions", mapOf("group" to "Stamm", "permission" to "music.play", "value" to 1))
        f.expect(204, "PUT", "$root/groups/server-group", mapOf("group" to "Stamm", "serverGroup" to 7))
        assertEquals("Bot-Gruppe geändert" to "Stamm gilt für die Servergruppe Mitglied", f.last()); assertEquals(7, f.group("Stamm")["serverGroup"].asInt())
        f.access(alice).let {
            assertEquals("UI-Testnutzer", it["nickname"].asText()); assertTrue(it["complete"].asBoolean())
            assertEquals("Stamm" to false, it["groups"].single().let { group -> group["id"].asText() to group["direct"].asBoolean() })
            assertTrue(it["commands"].single { command -> command["name"].asText() == "play" }["allowed"].asBoolean())
        }
        assertFalse(f.command(gone, "play")["allowed"].asBoolean())
        f.server.execute(labs.cerberus.ts.query.QueryCommand("servergroupaddclient", mapOf("sgid" to "7", "cldbid" to "9")))
        assertTrue(f.command(gone, "play")["allowed"].asBoolean())
        // Query groups and templates never have voice clients as members.
        f.expect(400, "PUT", "$root/groups/server-group", mapOf("group" to "Stamm", "serverGroup" to 8)); f.expect(404, "PUT", "$root/groups/server-group", mapOf("group" to "Stamm", "serverGroup" to 77))
        f.expect(204, "PUT", "$root/groups/server-group", mapOf("group" to "Stamm", "serverGroup" to null))
        assertEquals("Bot-Gruppe geändert" to "Stamm gilt für keine Servergruppe mehr", f.last()); assertFalse(permissions.allows(alice, "music.play", setOf(7)))
    }

    @Test fun `the overview explains every command`(): Unit = fixture().use { f ->
        val overview = f.overview()
        assertEquals("#", overview["prefix"].asText())
        overview["commands"].single { it["name"].asText() == "wipe" }.let { assertEquals("Alles leeren", it["description"].asText()); assertEquals("music.wipe", it["permission"].asText()); assertEquals(4, it["minimum"].asInt()) }
        assertTrue(overview["commands"].single { it["name"].asText() == "help" }["permission"].isNull)
        // Full access with value 1 is not enough for a command that demands more.
        f.expect(204, "PUT", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "*", "value" to 1))
        f.command(alice, "wipe").let { assertFalse(it["allowed"].asBoolean()); assertEquals(1, it["value"].asInt()); assertEquals("*", it["entry"].asText()); assertEquals(0, it["groups"].size()) }
        assertTrue(f.command(alice, "play")["allowed"].asBoolean()); assertTrue(f.command(alice, "help")["allowed"].asBoolean())
        assertTrue(f.command(gone, "play").let { !it["allowed"].asBoolean() && it["value"].isNull && it["entry"].isNull })
    }

    @Test fun `the overview stays available without a connection`(): Unit = fixture().use { f ->
        f.expect(204, "PUT", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.play", "value" to 1))
        f.query.close()
        assertEquals("UI-Testnutzer", f.person(alice)!!["nickname"].asText())
        f.access(alice).let { assertFalse(it["complete"].asBoolean()); assertTrue(it["commands"].single { command -> command["name"].asText() == "play" }["allowed"].asBoolean()) }
        f.expect(503, "GET", "$root/access?uniqueId=$gone")
        f.expect(204, "POST", "$root/groups", mapOf("group" to "djs")); f.expect(503, "PUT", "$root/groups/server-group", mapOf("group" to "djs", "serverGroup" to 7))
        f.expect(204, "DELETE", "$root/people/permissions", mapOf("uniqueId" to alice, "permission" to "music.play"))
    }

    @Test fun `names are looked up a few at a time and only once`(): Unit = fixture().use { f ->
        repeat(12) { permissions.grantUser("unknown-$it", "music.play", 1) }
        f.overview(); assertEquals(5, f.sent("clientgetnamefromuid").size)
        repeat(4) { f.overview() }
        // Twelve strangers and the configured administrator, who has never been here either.
        assertEquals(13, f.sent("clientgetnamefromuid").size)
        assertTrue(f.person("unknown-3")!!["nickname"].isNull)
    }

    @Test fun `only administrators read and change bot permissions`(): Unit = fixture().use { f ->
        val admin = f.session("Owner", WebAccounts.Role.ADMIN)
        val grant = mapOf("uniqueId" to alice, "permission" to "*", "value" to 1)
        for (headers in listOf(f.session("Listener", WebAccounts.Role.VIEWER), f.session("Musician", WebAccounts.Role.MUSIC))) {
            f.expect(403, "GET", root, headers = headers); f.expect(403, "GET", "$root/access?uniqueId=$alice", headers = headers)
            f.expect(403, "PUT", "$root/people/permissions", grant, headers)
        }
        f.expect(401, "PUT", "$root/people/permissions", grant, mapOf("Authorization" to "Bearer ${f.read}"))
        assertFalse(permissions.allows(alice, "music.play"))
        f.expect(200, "GET", root, headers = admin); f.expect(204, "PUT", "$root/people/permissions", grant, admin)
        assertEquals("Owner", f.audit().first()["actor"].asText()); assertTrue(permissions.allows(alice, "music.play"))
    }
}
