package labs.cerberus.ts

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import labs.cerberus.ts.voice.Ts3jVoiceProvider
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeoutException
import kotlin.test.*

class VoiceLoginTest {
    @TempDir lateinit var directory: Path
    private class Client(val fail: Exception? = null, val cleanup: Exception? = null) : LocalTeamspeakClientSocket() {
        var receivedPassword: String? = null
        var connected = false
        var closed = false
        override fun addListener(listener: TS3Listener) {}
        override fun setMicrophone(microphone: Microphone?) {}
        override fun isConnected() = connected
        override fun connect(address: InetSocketAddress, password: String?, timeout: Long) {
            receivedPassword = password; connected = true
            fail?.let { throw it }
        }
        override fun disconnect(reason: String?) { connected = false; cleanup?.let { throw it } }
        override fun close() { closed = true; connected = false }
    }
    @Test fun `provider encodes plain server passwords once for clientinit without modifying their contents`() {
        for ((plain, encoded) in listOf(
            "password" to "W6ph5Mm5Pz8GgiULbPgzG37mj9g=",
            "päss wörd!\\" to "GFSkxQpDQ9CR5pqyarbhcV+khfM="
        )) {
            val socket = Client()
            Ts3jVoiceProvider { socket }.connect("127.0.0.1", 9987, directory.resolve("identity.ini").toString(), "Login Test", plain).use {
                assertEquals(encoded, socket.receivedPassword)
            }
            assertTrue(socket.closed)
        }
    }
    @Test fun `null and empty passwords preserve unprotected server login`() {
        for (password in listOf(null, "")) {
            val socket = Client()
            Ts3jVoiceProvider { socket }.connect("127.0.0.1", 9987, directory.resolve("identity.ini").toString(), "Login Test", password).close()
            assertNull(socket.receivedPassword); assertTrue(socket.closed)
        }
    }
    @Test fun `cleanup cannot hide the original connection rejection`() {
        val rejection = IOException("fixture rejection")
        val cleanup = TimeoutException("fixture disconnect timeout")
        val socket = Client(rejection, cleanup)
        val thrown = assertFailsWith<IOException> {
            Ts3jVoiceProvider { socket }.connect("127.0.0.1", 9987, directory.resolve("identity.ini").toString(), "Login Test", "password")
        }
        assertSame(rejection, thrown); assertContentEquals(listOf(cleanup), thrown.suppressed.toList())
        assertTrue(socket.closed)
    }
}
