package no.aura.amp.desktop.core

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Authorized per-peer local track HTTP Range streamer for Desktop/TV AuraConnect P2P sessions.
 * Issues 256-bit random tokens restricted to the paired peer host and TTL; rejects unauthorized callers with 404.
 */
class DesktopLocalMediaStreamer {
    private data class Offer(val file: File, val clientHost: String, @Volatile var expiresAt: Long)

    private val offers = ConcurrentHashMap<String, Offer>()
    private val workers = Executors.newCachedThreadPool { r ->
        Thread(r, "auraamp-desktop-media").apply { isDaemon = true }
    }
    private val random = SecureRandom()
    @Volatile private var server: ServerSocket? = null

    @Synchronized
    fun offer(file: File, clientHost: String, ttlMs: Long = DEFAULT_TTL_MS): String? {
        if (!file.isFile) return null
        val normalizedHost = normalizeHost(clientHost)
        if (normalizedHost.isBlank()) return null
        val localHost = localAddressToward(normalizedHost) ?: if (normalizedHost == "127.0.0.1") "127.0.0.1" else return null
        val socket = server?.takeIf { !it.isClosed && it.isBound } ?: start() ?: return null
        val now = System.currentTimeMillis()
        offers.entries.removeAll { it.value.expiresAt < now }
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        offers[token] = Offer(file, normalizedHost, now + ttlMs)
        return "http://$localHost:${socket.localPort}/auraplay/$token"
    }

    @Synchronized
    fun stop() {
        offers.clear()
        runCatching { server?.close() }
        server = null
    }

    private fun start(): ServerSocket? = runCatching {
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(0), 32)
        }
    }.getOrNull()?.also { socket ->
        server = socket
        Thread({
            try {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    workers.execute { runCatching { client.use(::handle) } }
                }
            } finally {
                synchronized(this@DesktopLocalMediaStreamer) {
                    if (server === socket) server = null
                }
            }
        }, "auraamp-desktop-media-accept").apply { isDaemon = true }.start()
    }

    private fun handle(client: Socket) {
        client.tcpNoDelay = true
        client.keepAlive = true
        client.soTimeout = HEADER_TIMEOUT_MS
        val input = client.getInputStream()
        val out = client.getOutputStream()
        val requestLine = readLine(input) ?: return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && headers.size < 64) {
                headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
            }
        }
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val path = parts.getOrNull(1).orEmpty()
        val token = path.removePrefix("/auraplay/")
            .takeIf { path.startsWith("/auraplay/") && it.matches(Regex("[0-9a-f]{64}")) }
        val offer = token?.let { offers[it] }
        val clientHost = normalizeHost(client.inetAddress?.hostAddress.orEmpty())
        val now = System.currentTimeMillis()
        if (method !in setOf("GET", "HEAD") || offer == null || offer.expiresAt < now ||
            offer.clientHost != clientHost || !offer.file.isFile
        ) {
            respond(out, "404 Not Found", emptyMap())
            return
        }
        offer.expiresAt = now + DEFAULT_TTL_MS
        client.soTimeout = STREAM_TIMEOUT_MS

        val length = offer.file.length()
        val range = headers["range"]?.let { parseRange(it, length) }
        if (headers.containsKey("range") && range == null) {
            respond(out, "416 Range Not Satisfiable", mapOf("Content-Range" to "bytes */$length"))
            return
        }
        val start = range?.first ?: 0L
        val end = range?.second ?: (length - 1)
        val count = (end - start + 1).coerceAtLeast(0)
        val common = mapOf(
            "Content-Type" to mimeType(offer.file),
            "Accept-Ranges" to "bytes",
            "Content-Length" to count.toString(),
            "Cache-Control" to "no-store",
        )
        if (range != null) respond(out, "206 Partial Content", common + ("Content-Range" to "bytes $start-$end/$length"))
        else respond(out, "200 OK", common)
        if (method == "HEAD") return

        RandomAccessFile(offer.file, "r").use { raf ->
            raf.seek(start)
            val buffer = ByteArray(64 * 1024)
            var remaining = count
            while (remaining > 0) {
                val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
        out.flush()
    }

    private fun parseRange(value: String, length: Long): Pair<Long, Long>? {
        val m = Regex("""^bytes=(\d*)-(\d*)$""").find(value.trim()) ?: return null
        val (a, b) = m.destructured
        if (length <= 0) return null
        return when {
            a.isEmpty() && b.isEmpty() -> null
            a.isEmpty() -> {
                val n = b.toLongOrNull() ?: return null
                (length - n).coerceAtLeast(0) to length - 1
            }
            else -> {
                val s = a.toLongOrNull() ?: return null
                val e = b.toLongOrNull()?.coerceAtMost(length - 1) ?: (length - 1)
                if (s >= length || e < s) null else s to e
            }
        }
    }

    private fun respond(out: OutputStream, status: String, headers: Map<String, String>) {
        val text = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            if (!headers.containsKey("Content-Length")) append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(text.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    private fun mimeType(file: File) = when (file.extension.lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4" -> "audio/mp4"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "aac" -> "audio/aac"
        else -> "application/octet-stream"
    }

    private fun normalizeHost(host: String): String =
        host.trim().trim('[', ']').substringBefore('%').removePrefix("::ffff:")

    private fun localAddressToward(host: String): String? = runCatching {
        DatagramSocket().use { s ->
            s.connect(InetAddress.getByName(host), 9)
            (s.localAddress as? Inet4Address)?.hostAddress?.takeIf { it != "0.0.0.0" }
        }
    }.getOrNull()

    companion object {
        private const val DEFAULT_TTL_MS = 12 * 60 * 60_000L
        private const val HEADER_TIMEOUT_MS = 15_000
        private const val STREAM_TIMEOUT_MS = 60_000
    }
}
