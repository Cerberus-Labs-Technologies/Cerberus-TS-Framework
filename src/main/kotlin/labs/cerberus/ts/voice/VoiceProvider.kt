package labs.cerberus.ts.voice

/** Voice/audio uses a separate client protocol, never the ServerQuery connection. */
interface VoiceProvider {
    val id: String
    /** Server password is plain text; the provider performs the required protocol encoding. */
    fun connect(host: String, port: Int, identity: String, nickname: String, password: String? = null): VoiceConnection
}
interface VoiceConnection : AutoCloseable {
    val isConnected: Boolean
    val clientId: Int
    var paused: Boolean
    fun move(channelId: Int, password: String? = null)
    /** One 20 ms stereo Opus frame at 48 kHz. Applies backpressure when the bounded buffer fills. */
    fun sendOpus(packet: ByteArray)
    /** Maximum encoded payload for this transport. Pass to the encoder; never truncate Opus. */
    val maxOpusPacketSize: Int get() = 1275
    fun clearAudio()
    val bufferedPackets: Int
    val supportsPresentation: Boolean get() = false
    /** Optional own-nickname updates and names visible to this ordinary voice client. */
    val supportsSpeakerNames: Boolean get() = false
    fun participantNames(): Map<Int, String> = emptyMap()
    fun setNickname(nickname: String) { throw UnsupportedOperationException("Nickname updates not supported by this voice provider") }
    fun onOpus(listener: (clientId: Int, packet: ByteArray) -> Unit): AutoCloseable
    fun privateMessage(clientId: Int, message: String)
    /** Read the visible server tree and groups through this ordinary client connection. */
    fun readServerStructure(): VoiceServerStructure { throw UnsupportedOperationException("Server inspection not supported by this voice provider") }
    fun setDescription(description: String) { throw UnsupportedOperationException("Descriptions not supported by this voice provider") }
    /** Upload own avatar and publish its MD5 flag. Encoded image must fit the server's avatar size limit. */
    fun setAvatar(image: ByteArray) { throw UnsupportedOperationException("Avatars not supported by this voice provider") }
}

class VoiceService {
    private val providers = java.util.concurrent.ConcurrentHashMap<String, VoiceProvider>()
    fun register(provider: VoiceProvider): AutoCloseable {
        check(providers.putIfAbsent(provider.id, provider) == null)
        return AutoCloseable { providers.remove(provider.id, provider) }
    }
    fun provider(id: String): VoiceProvider = providers[id] ?: throw UnsupportedOperationException(
        "No voice provider '$id' installed.")
}
