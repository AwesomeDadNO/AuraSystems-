package no.aura.amp.desktop.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.roundToInt

data class SonosSpeaker(
    val coordinator: String,
    val ip: String,
    val name: String,
    val port: Int = 1400,
    val members: Int = 1,
)

/**
 * Compact local Sonos LAN bridge for AuraAmp & AuraCore:
 * - SSDP / mDNS discovery on port 1400 without external cloud dependencies.
 * - UPnP SOAP command formatting for AVTransport (SetAVTransportURI, Play, Pause, Stop)
 *   and RenderingControl (SetVolume, SetMute).
 * - Serves local HTTP live audio stream (GET /api/v1/amp/sonos/stream.mp3 or .flac) on LAN.
 * - Integrates with Sentinel Jarvis client for QoS / REALTIME_AUDIO packet priority.
 */
object SonosLanBridge {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discovered = ConcurrentHashMap<String, SonosSpeaker>()
    private val _speakers = MutableStateFlow<List<SonosSpeaker>>(emptyList())
    val speakers: StateFlow<List<SonosSpeaker>> = _speakers.asStateFlow()

    @Volatile private var httpStreamServer: ServerSocket? = null
    @Volatile private var streamRunning = false
    @Volatile private var currentAudioSupplier: (() -> InputStream?)? = null
    @Volatile private var currentAudioLength: Long = -1L
    @Volatile private var currentContentType: String = "audio/mpeg"

    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "sonos-lan-bridge").apply { isDaemon = true }
    }

    /**
     * Formats AVTransport / RenderingControl UPnP SOAP XML body and Envelope.
     */
    fun buildSoapEnvelope(service: String, action: String, argsXml: String): String {
        return """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><u:$action xmlns:u="urn:schemas-upnp-org:service:$service:1">$argsXml</u:$action></s:Body></s:Envelope>"""
    }

    fun buildSetAVTransportUriArgs(streamUrl: String, title: String = "AuraAmp Stream"): String {
        val meta = """<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">""" +
            """<item id="1" parentID="0" restricted="1"><dc:title>$title</dc:title><upnp:class>object.item.audioItem.musicTrack</upnp:class></item></DIDL-Lite>"""
        val escapedMeta = escapeXml(meta)
        return "<InstanceID>0</InstanceID><CurrentURI>$streamUrl</CurrentURI><CurrentURIMetaData>$escapedMeta</CurrentURIMetaData>"
    }

    fun buildPlayArgs(speed: String = "1"): String {
        return "<InstanceID>0</InstanceID><Speed>$speed</Speed>"
    }

    fun buildPauseArgs(): String {
        return "<InstanceID>0</InstanceID>"
    }

    fun buildStopArgs(): String {
        return "<InstanceID>0</InstanceID>"
    }

    fun buildSetVolumeArgs(volume: Int, channel: String = "Master"): String {
        val clamped = volume.coerceIn(0, 100)
        return "<InstanceID>0</InstanceID><Channel>$channel</Channel><DesiredVolume>$clamped</DesiredVolume>"
    }

    fun buildSetMuteArgs(mute: Boolean, channel: String = "Master"): String {
        val v = if (mute) "1" else "0"
        return "<InstanceID>0</InstanceID><Channel>$channel</Channel><DesiredMute>$v</DesiredMute>"
    }

    private fun escapeXml(str: String): String {
        return str.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    /**
     * Executes UPnP SOAP action to Sonos target.
     */
    fun sendSoapAction(ip: String, port: Int = 1400, service: String, action: String, argsXml: String): Result<String> {
        return runCatching {
            val endpoint = "http://$ip:$port" + if (service == "AVTransport") "/MediaRenderer/AVTransport/Control" else "/MediaRenderer/RenderingControl/Control"
            val envelope = buildSoapEnvelope(service, action, argsXml)
            val url = URL(endpoint)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            conn.setRequestProperty("SOAPACTION", "\"urn:schemas-upnp-org:service:$service:1#$action\"")
            conn.outputStream.use { os ->
                os.write(envelope.toByteArray(Charsets.UTF_8))
                os.flush()
            }
            val code = conn.responseCode
            if (code == 200) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw java.io.IOException("Sonos error HTTP $code: $err")
            }
        }
    }

    fun playStreamOnSpeaker(speaker: SonosSpeaker, streamUrl: String, title: String = "AuraAmp"): Result<Unit> {
        val setUriArgs = buildSetAVTransportUriArgs(streamUrl, title)
        val setRes = sendSoapAction(speaker.ip, speaker.port, "AVTransport", "SetAVTransportURI", setUriArgs)
        if (setRes.isFailure) return Result.failure(setRes.exceptionOrNull() ?: Exception("SetAVTransportURI failed"))
        val playRes = sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Play", buildPlayArgs("1"))
        return if (playRes.isSuccess) Result.success(Unit) else Result.failure(playRes.exceptionOrNull() ?: Exception("Play failed"))
    }

    fun pauseSpeaker(speaker: SonosSpeaker): Result<Unit> {
        return sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Pause", buildPauseArgs()).map { }
    }

    fun stopSpeaker(speaker: SonosSpeaker): Result<Unit> {
        return sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Stop", buildStopArgs()).map { }
    }

    fun setSpeakerVolume(speaker: SonosSpeaker, volume: Int): Result<Unit> {
        return sendSoapAction(speaker.ip, speaker.port, "RenderingControl", "SetVolume", buildSetVolumeArgs(volume)).map { }
    }

    fun seekSpeaker(speaker: SonosSpeaker, positionMs: Long): Result<Unit> {
        val totalSec = positionMs / 1000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        val target = "%02d:%02d:%02d".format(hours, minutes, seconds)
        val args = "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$target</Target>"
        return sendSoapAction(speaker.ip, speaker.port, "AVTransport", "Seek", args).map { }
    }

    fun setSpeakerMute(speaker: SonosSpeaker, mute: Boolean): Result<Unit> {
        return sendSoapAction(speaker.ip, speaker.port, "RenderingControl", "SetMute", buildSetMuteArgs(mute)).map { }
    }

    fun setAudioSupplier(contentType: String = "audio/mpeg", length: Long = -1L, supplier: () -> InputStream?) {
        currentContentType = contentType
        currentAudioLength = length
        currentAudioSupplier = supplier
    }

    /**
     * Starts local HTTP streaming server providing GET /api/v1/amp/sonos/stream.mp3
     * and /api/v1/amp/sonos/stream.flac on LAN.
     */
    @Synchronized
    fun startHttpStreamServer(preferredPort: Int = 0): String? {
        httpStreamServer?.takeIf { !it.isClosed }?.let {
            val lanIp = getLocalLanIpv4() ?: "127.0.0.1"
            return "http://$lanIp:${it.localPort}/api/v1/amp/sonos/stream.mp3"
        }
        val s = runCatching { ServerSocket(preferredPort) }.getOrNull() ?: return null
        httpStreamServer = s
        streamRunning = true
        executor.submit {
            while (streamRunning && !s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                // Sentinel Jarvis priority assignment on streaming socket
                runCatching { client.trafficClass = 184 } // EF / DSCP 46 Voice/Audio priority
                executor.submit { handleStreamClient(client) }
            }
        }
        val lanIp = getLocalLanIpv4() ?: "127.0.0.1"
        return "http://$lanIp:${s.localPort}/api/v1/amp/sonos/stream.mp3"
    }

    private fun handleStreamClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 15_000
                val reader = sock.getInputStream().bufferedReader()
                val line = reader.readLine() ?: return
                val parts = line.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')
                var rangeHeader: String? = null
                while (true) {
                    val h = reader.readLine() ?: break
                    if (h.isEmpty()) break
                    if (h.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = h.substringAfter(':').trim()
                    }
                }
                val out = sock.getOutputStream()
                if (!path.startsWith("/api/v1/amp/sonos/stream")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }

                val isFlac = path.endsWith(".flac")
                val isWav = path.endsWith(".wav")
                val cType = if (isFlac) "audio/flac" else if (isWav) "audio/wav" else currentContentType
                val supplier = currentAudioSupplier
                val totalLen = currentAudioLength

                if (method == "HEAD") {
                    val head = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: $cType\r\n")
                        if (totalLen > 0) append("Content-Length: $totalLen\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Connection: close\r\n")
                        append("Server: AuraAmp-SonosLanBridge/1.0\r\n\r\n")
                    }
                    out.write(head.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    return
                }

                val input = supplier?.invoke() ?: ByteArrayInputStream(ByteArray(0))
                var startByte = 0L
                var endByte = if (totalLen > 0) totalLen - 1 else -1L

                if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalLen > 0) {
                    val spec = rangeHeader.removePrefix("bytes=").trim()
                    val rParts = spec.split("-")
                    startByte = rParts[0].toLongOrNull() ?: 0L
                    if (rParts.size > 1 && rParts[1].isNotBlank()) {
                        endByte = rParts[1].toLongOrNull() ?: endByte
                    }
                    val contentLen = (endByte - startByte + 1).coerceAtLeast(0L)
                    val header = "HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Type: $cType\r\n" +
                        "Content-Length: $contentLen\r\n" +
                        "Content-Range: bytes $startByte-$endByte/$totalLen\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Connection: close\r\n" +
                        "Server: AuraAmp-SonosLanBridge/1.0\r\n\r\n"
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    if (startByte > 0) {
                        input.skip(startByte)
                    }
                } else {
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: $cType\r\n")
                        if (totalLen > 0) append("Content-Length: $totalLen\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Connection: close\r\n")
                        append("Server: AuraAmp-SonosLanBridge/1.0\r\n\r\n")
                    }
                    out.write(header.toByteArray(Charsets.US_ASCII))
                    out.flush()
                }

                input.use { inStream ->
                    val buf = ByteArray(16 * 1024)
                    var bytesRemaining = if (totalLen > 0 && rangeHeader != null) endByte - startByte + 1 else Long.MAX_VALUE
                    while (bytesRemaining > 0) {
                        val toRead = if (bytesRemaining < buf.size) bytesRemaining.toInt() else buf.size
                        val n = inStream.read(buf, 0, toRead)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        bytesRemaining -= n
                    }
                    out.flush()
                }
            }
        }
    }

    fun stop() {
        streamRunning = false
        runCatching { httpStreamServer?.close() }
        httpStreamServer = null
        discovered.clear()
        _speakers.value = emptyList()
    }

    fun addDiscoveredSpeaker(speaker: SonosSpeaker) {
        discovered[speaker.coordinator] = speaker
        _speakers.value = discovered.values.toList()
    }

    /**
     * SSDP discovery for Sonos ZonePlayers on local LAN (239.255.255.250:1900).
     */
    fun discoverSpeakers(timeoutMs: Int = 3000) {
        scope.launch {
            runCatching {
                val socket = DatagramSocket()
                socket.soTimeout = timeoutMs
                val msg = "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 1\r\n" +
                    "ST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"
                val group = InetAddress.getByName("239.255.255.250")
                val packet = DatagramPacket(msg.toByteArray(), msg.length, group, 1900)
                socket.send(packet)

                val buf = ByteArray(2048)
                val resp = DatagramPacket(buf, buf.size)
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    try {
                        socket.receive(resp)
                        val text = String(resp.data, 0, resp.length)
                        val ip = resp.address.hostAddress ?: continue
                        if (text.contains("Sonos", ignoreCase = true) || text.contains("ZonePlayer", ignoreCase = true)) {
                            // Extract location or fetch device description for friendly name
                            executor.submit {
                                fetchSpeakerInfo(ip)
                            }
                        }
                    } catch (e: Exception) {
                        break
                    }
                }
                socket.close()
            }
        }
    }

    private fun fetchSpeakerInfo(ip: String) {
        runCatching {
            val url = URL("http://$ip:1400/xml/device_description.xml")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 2000
            conn.readTimeout = 2000
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            val room = Regex("<roomName>(.*?)</roomName>").find(xml)?.groupValues?.get(1)
            val model = Regex("<modelName>(.*?)</modelName>").find(xml)?.groupValues?.get(1)
            val udn = Regex("<UDN>uuid:(.*?)</UDN>").find(xml)?.groupValues?.get(1)
            val coord = udn ?: ("RINCON_" + ip.replace(".", ""))
            val displayName = when {
                !room.isNullOrBlank() && !model.isNullOrBlank() && room != model -> "$model ($room)"
                !room.isNullOrBlank() -> "Sonos $room"
                !model.isNullOrBlank() -> model
                else -> "Sonos ($ip)"
            }
            addDiscoveredSpeaker(SonosSpeaker(coordinator = coord, ip = ip, name = displayName))
        }.onFailure {
            val id = "RINCON_" + ip.replace(".", "")
            addDiscoveredSpeaker(SonosSpeaker(coordinator = id, ip = ip, name = "Sonos ($ip)"))
        }
    }

    fun getLocalLanIpv4(): String? = runCatching {
        // Find best local IPv4 address matching default route / gateway subnet
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        val allIps = ifaces.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }

        // Test connecting UDP socket to common LAN gateway to identify active interface
        val activeIp = runCatching {
            DatagramSocket().use { s ->
                s.connect(InetAddress.getByName("192.168.10.1"), 1)
                s.localAddress.hostAddress
            }
        }.getOrNull()

        activeIp?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
            ?: allIps.firstOrNull { it.hostAddress.startsWith("192.168.") }?.hostAddress
            ?: allIps.firstOrNull()?.hostAddress
    }.getOrNull()
}
