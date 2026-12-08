package labs.cerberus.ts

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.enums.CodecType
import com.github.manevolent.ts3j.protocol.NetworkPacket
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.fragment.Fragments
import com.github.manevolent.ts3j.protocol.packet.transformation.PacketTransformation
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import io.github.jaredmdobson.concentus.OpusDecoder
import labs.cerberus.ts.music.MusicBot
import labs.cerberus.ts.music.PcmOpusEncoder
import labs.cerberus.ts.music.PcmSource
import labs.cerberus.ts.voice.PacketAead
import labs.cerberus.ts.voice.Ts3jVoiceConnection
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.*

class VoiceTransportTest {
    /** Real TS3J serialization/encryption and size checks, with only the final network send replaced. */
    private class Client : LocalTeamspeakClientSocket() {
        var input: Microphone? = null
        val packets = mutableListOf<NetworkPacket>()
        init { transformation = PacketAead(PacketTransformation(ByteArray(64), ByteArray(8))) }
        override fun isConnected() = true
        override fun setMicrophone(microphone: Microphone?) { input = microphone }
        override fun writeNetworkPacket(packet: NetworkPacket) { packets += packet }
        override fun disconnect(reason: String?) {}
        override fun close() {}
    }
    private fun pcm(frame: Int) = ByteArray(3840).also { bytes ->
        repeat(1920) { i ->
            // Different tones on L/R reproduce the old encoder's oversized VBR startup packet.
            val frequency = if (i % 2 == 0) 440 else 1000
            val value = (sin(2 * PI * frequency * (frame * 960 + i / 2) / 48000) * 30000).toInt()
            bytes[i * 2] = value.toByte(); bytes[i * 2 + 1] = (value shr 8).toByte()
        }
    }
    private fun body(opus: ByteArray, flagged: Boolean) = PacketBody0Voice(ProtocolRole.CLIENT).apply {
        codecType = CodecType.OPUS_MUSIC; codecData = opus
        if (flagged) serverFlag0 = 1.toByte()
    }

    @Test fun `unbounded music encoder reproduces the reported exception in real TS3J write path`() {
        val encoder = PcmOpusEncoder()
        val oversized = (0 until 10).map { encoder.encode(pcm(it), 100) }.first { it.size > 483 }
        val client = Client()
        val error = assertFailsWith<IllegalArgumentException> { client.writePacket(body(oversized, true)) }
        assertEquals("packet too large: ${oversized.size + 17}; VOICE cannot split", error.message)
        assertTrue(error.stackTrace.any { it.methodName == "writePacket" && it.className.endsWith("AbstractTeamspeakClientSocket") })
        assertTrue(client.packets.isEmpty())
    }

    @Test fun `transport budget includes the first five session flags and encodes valid stereo frames`() {
        val client = Client()
        Ts3jVoiceConnection(client).use { voice ->
            val encoder = PcmOpusEncoder(voice.maxOpusPacketSize)
            val decoder = OpusDecoder(48000, 2)
            repeat(40) { frame ->
                val opus = encoder.encode(pcm(frame), 100)
                assertTrue(opus.size in 1..483)
                client.writePacket(body(opus, frame % 10 < 5))
                val packet = client.packets.last()
                assertTrue(packet.datagram.length <= Fragments.MAXIMUM_PACKET_SIZE)
                val plaintext = client.transformation.decrypt(packet.header, packet.buffer, packet.datagram.length - packet.header.size)
                val received = PacketBody0Voice(ProtocolRole.CLIENT).apply { read(packet.header, ByteBuffer.wrap(plaintext)) }
                assertContentEquals(opus, received.codecData)
                assertEquals(960, decoder.decode(received.codecData, 0, received.codecData.size, ShortArray(1920), 0, 960, false))
            }
            // Exact worst-case datagram boundary, including the flag byte.
            client.writePacket(body(ByteArray(voice.maxOpusPacketSize), true))
            assertEquals(500, client.packets.last().datagram.length)
            assertFailsWith<IllegalArgumentException> { client.writePacket(body(ByteArray(voice.maxOpusPacketSize + 1), true)) }
        }
    }

    @Test fun `oversized payloads fail synchronously and cannot enter the microphone queue`() {
        val client = Client()
        Ts3jVoiceConnection(client).use { voice ->
            voice.startAudio()
            for (size in listOf(0, 484, 500, 1275, 1276))
                assertFailsWith<IllegalArgumentException> { voice.sendOpus(ByteArray(size)) }
            assertEquals(0, voice.bufferedPackets)
            val packet = ByteArray(483) { 7 }
            voice.sendOpus(packet); packet.fill(9)
            assertContentEquals(ByteArray(483) { 7 }, client.input!!.provide())
            voice.sendOpus(byteArrayOf(1)); voice.paused = true
            assertFalse(client.input!!.isReady)
            assertContentEquals(byteArrayOf(), client.input!!.provide())
            voice.clearAudio(); voice.paused = false
            assertFalse(client.input!!.isReady)
            assertContentEquals(byteArrayOf(), client.input!!.provide())
        }
        assertNull(client.input)
    }

    @Test fun `music worker uses the provider budget through the queue and encrypted transport`() {
        val client = Client()
        val voice = Ts3jVoiceConnection(client).apply { startAudio() }
        val decoder = OpusDecoder(48000, 2)
        var frame = 0
        val source = object : PcmSource {
            override fun readFrame(): ByteArray? = if (frame < 10) pcm(frame++) else null
            override fun close() {}
        }
        MusicBot("budget-test", voice, 2) { _, _ -> source }.use { bot ->
            bot.play("fixture")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (client.packets.size < 10 && System.nanoTime() < deadline) {
                val opus = client.input!!.provide()
                if (opus.isEmpty()) { Thread.sleep(5); continue }
                client.writePacket(body(opus, client.packets.size < 5))
                assertEquals(960, decoder.decode(opus, 0, opus.size, ShortArray(1920), 0, 960, false))
            }
            assertEquals(10, client.packets.size, bot.status().error)
            assertNull(bot.status().error)
        }
    }
}
