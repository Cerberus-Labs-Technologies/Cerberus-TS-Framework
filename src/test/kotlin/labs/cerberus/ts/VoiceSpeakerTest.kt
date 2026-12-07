package labs.cerberus.ts

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.command.Command
import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.response.CommandResponse
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import labs.cerberus.ts.voice.ClientStructureReader
import labs.cerberus.ts.voice.Ts3jVoiceConnection
import kotlin.test.*

class VoiceSpeakerTest {
    @Test fun `visible participant snapshots follow join rename and leave without retaining other fields`() {
        val reader = ClientStructureReader()
        reader.observe("notifycliententerview", mapOf("clid" to "12", "client_nickname" to "Alex", "password" to "secret"))
        val snapshot = reader.participantNames()
        assertEquals(mapOf(12 to "Alex"), snapshot)
        reader.observe("notifyclientupdated", mapOf("clid" to "12", "client_nickname" to "Kelvin"))
        reader.observe("notifyclientupdated", mapOf("clid" to "12", "client_description" to "other"))
        assertEquals("Alex", snapshot[12]); assertEquals("Kelvin", reader.participantNames()[12])
        reader.observe("clientlist", mapOf("clid" to "13", "client_nickname" to "Two"))
        reader.observe("notifyclientleftview", mapOf("clid" to "12"))
        assertEquals(mapOf(13 to "Two"), reader.participantNames())
        reader.observe("notifycliententerview", mapOf("clid" to "13", "client_nickname" to "Reused ID"))
        assertEquals("Reused ID", reader.participantNames()[13])
    }
    @Test fun `participant cache is bounded and ignores malformed or unrelated notifications`() {
        val reader = ClientStructureReader()
        repeat(4200) { reader.observe("notifycliententerview", mapOf("clid" to "${it+1}", "client_nickname" to "User $it")) }
        reader.observe("notifyclientupdated", mapOf("clid" to "-1", "client_nickname" to "Invalid"))
        reader.observe("notifyclientupdated", mapOf("clid" to "4200", "client_nickname" to "x".repeat(129)))
        reader.observe("other", mapOf("clid" to "4200", "client_nickname" to "Unrelated"))
        assertEquals(4096, reader.participantNames().size)
        assertEquals("User 4199", reader.participantNames()[4200]); assertFalse(1 in reader.participantNames())
    }
    @Test fun `nickname update affects only own client and validates before command`() {
        val commands = mutableListOf<Pair<String, Map<String, String>>>()
        val client = object : LocalTeamspeakClientSocket() {
            override fun isConnected() = true
            override fun getClientId() = 7
            override fun setMicrophone(microphone: Microphone?) {}
            override fun disconnect(reason: String?) {}
            override fun close() {}
            override fun executeCommand(command: Command): CommandResponse<Iterable<SingleCommand>> {
                commands += command.name to command.toMap()
                return object : CommandResponse<Iterable<SingleCommand>> {
                    override fun getCommand() = command
                    override fun get(): Iterable<SingleCommand> = emptyList()
                    override fun get(timeout: Long): Iterable<SingleCommand> = emptyList()
                }
            }
        }
        Ts3jVoiceConnection(client).use { voice ->
            assertTrue(voice.supportsSpeakerNames)
            voice.setNickname("Discord: Alex")
            assertEquals(listOf("clientupdate" to mapOf("client_nickname" to "Discord: Alex")), commands)
            assertFailsWith<IllegalArgumentException> { voice.setNickname("bad\nname") }
            assertFailsWith<IllegalArgumentException> { voice.setNickname("x".repeat(31)) }
            assertEquals(1, commands.size)
        }
    }
}
