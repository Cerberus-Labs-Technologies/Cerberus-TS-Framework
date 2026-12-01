package labs.cerberus.ts

import labs.cerberus.ts.voice.ClientStructureReader
import org.junit.jupiter.api.Test
import kotlin.test.*

class ClientStructureReaderTest {
    @Test fun `bootstrap channels and notification responses are combined and credentials never leave the reader`() {
        val reader=ClientStructureReader {}
        reader.observe("initserver",mapOf("virtualserver_name" to "Source","virtualserver_password" to "private"))
        reader.observe("channellist",mapOf("cid" to "20","pid" to "0","channel_order" to "0","channel_name" to "First","channel_password" to "private"))
        @Suppress("UNCHECKED_CAST")
        val valueless=mapOf("channel_name_phonetic" to null) as Map<String,String>
        val structure=reader.capture { name,values ->
            when(name) {
                "channelinfo" -> listOf(mapOf("channel_topic" to "Topic","channel_password" to "private")+valueless)
                "channelgetdescription" -> { reader.observe("notifychanneldescriptionchanged",mapOf("cid" to "999","channel_description" to "Unrelated channel")); reader.observe("notifychanneldescriptionchanged",mapOf("cid" to values.getValue("cid"),"channel_description" to "[b]Description[/b]"));emptyList() }
                "servergrouplist" -> { reader.observe("notifyservergrouplist",mapOf("sgid" to "7","name" to "Member","type" to "1"));reader.observe("notifyservergrouplist",mapOf("sgid" to "1","name" to "Template","type" to "0"));emptyList() }
                "channelgrouplist" -> listOf(mapOf("cgid" to "5","name" to "Guest","type" to "1"))
                "permissionlist" -> { reader.observe("notifypermissionlist",mapOf("permid" to "123","permname" to "i_group_sort_id"));emptyList() }
                "servergrouppermlist","channelgrouppermlist" -> { reader.observe("notify$name",mapOf("permid" to "123","permvalue" to "50","permskip" to "0","permnegated" to "0"));emptyList() }
                else -> error(name)
            }
        }
        assertEquals("Source",structure.server["virtualserver_name"])
        assertEquals("[b]Description[/b]",structure.channels.single()["channel_description"])
        assertEquals("Topic",structure.channels.single()["channel_topic"])
        assertEquals("",structure.channels.single()["channel_name_phonetic"])
        assertEquals(1,structure.serverGroups.size)
        assertEquals(2,structure.groupPermissions.size)
        assertTrue(structure.groupPermissions.all { it.permissions.single()["permsid"] == "i_group_sort_id" })
        assertFalse(structure.toString().contains("private"));assertTrue(structure.warnings.isEmpty())
    }
    @Test fun `denied reads retain visible names and report gaps rather than failing the whole snapshot`() {
        val reader=ClientStructureReader {};reader.observe("channellist",mapOf("cid" to "1","channel_name" to "Lobby","pid" to "0","channel_order" to "0"))
        val data=reader.capture { name,_ -> when(name) {
            "channelinfo","channelgetdescription","servergrouppermlist" -> throw IllegalStateException("credential-that-must-not-be-logged")
            "servergrouplist" -> listOf(mapOf("sgid" to "8","name" to "Guest","type" to "1"))
            else -> emptyList()
        } }
        assertEquals("Lobby",data.channels.single()["channel_name"]);assertEquals("Guest",data.serverGroups.single()["name"])
        assertEquals(3,data.warnings.size);assertFalse(data.warnings.toString().contains("credential"))
        assertTrue(data.groupPermissions.single().permissions.isEmpty())
    }
    @Test fun `unknown numeric permissions are omitted and never remapped to unrelated destination IDs`() {
        val reader=ClientStructureReader {};reader.observe("channellist",mapOf("cid" to "1","channel_name" to "Lobby","pid" to "0","channel_order" to "0"))
        val data=reader.capture { name,_ -> when(name) {
            "servergrouplist" -> listOf(mapOf("sgid" to "8","name" to "Guest","type" to "1"))
            "servergrouppermlist" -> listOf(mapOf("permid" to "999","permvalue" to "75"))
            else -> emptyList()
        } }
        assertTrue(data.groupPermissions.single().permissions.isEmpty());assertTrue(data.warnings.any { "ohne lesbaren Namen" in it })
    }
    @Test fun `injected voice provider is also exposed to plugins`() {
        val provider=object : labs.cerberus.ts.voice.VoiceProvider {
            override val id="injected"
            override fun connect(host: String,port: Int,identity: String,nickname: String,password: String?): labs.cerberus.ts.voice.VoiceConnection = error("Not used")
        }
        val data=java.nio.file.Files.createTempDirectory("voice-provider-test-")
        CerberusBot(BotConfig(labs.cerberus.ts.query.ConnectionConfig(password="fixture"),data),provider).use { bot ->
            assertSame(provider,bot.services.get(labs.cerberus.ts.voice.VoiceService::class.java).provider("injected"))
        }
    }
    @Test fun `empty bootstrap and interruption stop capture`() {
        assertFailsWith<IllegalStateException> { ClientStructureReader {}.capture { _,_ -> emptyList() } }
        val reader=ClientStructureReader {};reader.observe("channellist",mapOf("cid" to "1"))
        assertFailsWith<InterruptedException> { reader.capture { _,_ -> throw InterruptedException() } }
    }
    @Test fun `flood refusal waits retries the same read and slows subsequent requests`() {
        val waits=mutableListOf<Long>();val reader=ClientStructureReader(waits::add)
        reader.observe("channellist",mapOf("cid" to "1","channel_name" to "Lobby","pid" to "0","channel_order" to "0"))
        var attempts=0
        val result=reader.capture { name,_ ->
            if(name=="channelinfo" && attempts++==0) throw com.github.manevolent.ts3j.command.CommandException("private error details",524)
            if(name=="channelinfo") listOf(mapOf("channel_topic" to "Read after cooldown")) else emptyList()
        }
        assertEquals(2,attempts);assertEquals("Read after cooldown",result.channels.single()["channel_topic"])
        assertEquals(listOf(500L,5000L,1000L),waits.take(3))
        assertTrue(waits.drop(3).all { it==1000L });assertTrue(result.warnings.isEmpty())
    }
    @Test fun `persistent flood refusal aborts instead of hammering the rest of the server`() {
        val waits=mutableListOf<Long>();val reader=ClientStructureReader(waits::add)
        reader.observe("channellist",mapOf("cid" to "1"))
        var attempts=0
        val failure=assertFailsWith<IllegalStateException> { reader.capture { _,_ ->
            attempts++;throw com.github.manevolent.ts3j.command.CommandException("credential",524)
        } }
        assertEquals(3,attempts);assertContains(failure.message!!,"begrenzt Leseanfragen")
        assertFalse(failure.message!!.contains("credential"));assertEquals(listOf(500L,5000L,1000L,10000L,2000L),waits)
    }
    @Test fun `interruption during flood cooldown stops without another command`() {
        val reader=ClientStructureReader { delay -> if(delay>=5000) throw InterruptedException() }
        reader.observe("channellist",mapOf("cid" to "1"));var attempts=0
        assertFailsWith<InterruptedException> { reader.capture { _,_ -> attempts++;throw com.github.manevolent.ts3j.command.CommandException("flood",524) } }
        assertEquals(1,attempts)
    }

}
