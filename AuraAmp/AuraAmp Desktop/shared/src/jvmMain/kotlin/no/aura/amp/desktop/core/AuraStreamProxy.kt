package no.aura.amp.desktop.core

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local loopback (`127.0.0.1`) HTTP Range-206 streaming proxy solving two Desktop libVLC requirements:
 *  1. **AuraMusicEngine / AuraCore streams**: Java handles pinned self-signed HTTPS (`AuraCoreTls`),
 *     `Authorization: Bearer <token>`, and redirects, handing clean seekable HTTP bytes to `libVLC`.
 *  2. **Deezer HiFi / 320 kbps streams (`BF_CBC_STRIPE`)**: Decrypts Deezer's 2048-byte Blowfish-CBC
 *     striped CDN streams on-the-fly with Range seeking so users get genuine FLAC or 320 kbps audio
 *     matching their selected `PreferredAudioQuality` (never stuck at 128 kbps).
 */
object AuraStreamProxy {
    private sealed class Route {
        data class AuthenticatedHttp(
            val route: ((java.net.URL) -> java.net.URL?)?,
            val upstreamUrl: String,
            val bearerToken: String,
            val pin: String?,
            val expiresAtMs: Long,
        ) : Route()

        data class Guarded(
            val expiresAtMs: Long,
            val serve: (String, String?, OutputStream) -> Boolean,
        ) : Route()

        data class DeezerStriped(
            val cdnUrl: String,
            val blowfishKey: ByteArray,
            val contentType: String,
            val expiresAtMs: Long,
        ) : Route()
    }

    private val random = SecureRandom()
    private val routes = ConcurrentHashMap<String, Route>()
    private val authRouteTokens = ConcurrentHashMap<String, String>()
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "aura-stream-proxy").apply { isDaemon = true }
    }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false

    fun isActiveProxyUrl(url: String, requireGuard: Boolean = false): Boolean {
        val currentPort = server?.takeIf { !it.isClosed }?.localPort ?: return false
        val prefix = "http://127.0.0.1:$currentPort/stream/"
        if (!url.startsWith(prefix)) return false
        val token = url.removePrefix(prefix).substringBefore('?').substringBefore('/')
        val route = routes[token] ?: return false
        if (requireGuard && route is Route.AuthenticatedHttp) return false
        val now = System.currentTimeMillis()
        val expires = when (route) {
            is Route.AuthenticatedHttp -> route.expiresAtMs
            is Route.DeezerStriped -> route.expiresAtMs
            is Route.Guarded -> route.expiresAtMs
        }
        return expires > now
    }

    fun proxyAuraCoreStream(upstreamUrl: String, bearerToken: String, pin: String? = null, route: ((java.net.URL) -> java.net.URL?)? = null): String {
        val port = ensureStarted() ?: return upstreamUrl
        val cacheKey = "$upstreamUrl|$bearerToken|$pin"
        val existing = authRouteTokens[cacheKey]
        val token = if (existing != null && routes.containsKey(existing)) existing else randomToken()
        routes[token] = Route.AuthenticatedHttp(
            route = route,
            upstreamUrl = upstreamUrl,
            bearerToken = bearerToken,
            pin = pin,
            expiresAtMs = System.currentTimeMillis() + ROUTE_TTL_MS,
        )
        authRouteTokens[cacheKey] = token
        pruneExpired()
        return "http://127.0.0.1:$port/stream/$token"
    }

    fun proxyGuardedStream(serve: (String, String?, OutputStream) -> Boolean): String? {
        val port = ensureStarted() ?: return null
        pruneExpired()
        if (routes.size >= 8_000) return null
        val token = randomToken()
        routes[token] = Route.Guarded(System.currentTimeMillis() + ROUTE_TTL_MS, serve)
        return "http://127.0.0.1:$port/stream/$token"
    }

    fun proxyDeezerEncryptedStream(cdnUrl: String, songId: String, contentType: String): String? {
        val port = ensureStarted() ?: return null
        val key = deriveDeezerBlowfishKey(songId)
        val token = randomToken()
        routes[token] = Route.DeezerStriped(
            cdnUrl = cdnUrl,
            blowfishKey = key,
            contentType = contentType,
            expiresAtMs = System.currentTimeMillis() + ROUTE_TTL_MS,
        )
        pruneExpired()
        return "http://127.0.0.1:$port/stream/$token"
    }

    fun deriveDeezerBlowfishKey(songId: String): ByteArray {
        val md5 = MessageDigest.getInstance("MD5").digest(songId.toByteArray(Charsets.US_ASCII))
        val hex = md5.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val secret = "g4el58wc0zvf9na1"
        val key = ByteArray(16)
        for (i in 0 until 16) {
            key[i] = (hex[i].code xor hex[i + 16].code xor secret[i].code).toByte()
        }
        return key
    }

    fun decryptDeezerStripe(chunk: ByteArray, length: Int, key: ByteArray): ByteArray {
        if (length != STRIPE_SIZE) return chunk.copyOf(length)
        val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "Blowfish"), IvParameterSpec(DEEZER_IV))
        return cipher.doFinal(chunk, 0, STRIPE_SIZE)
    }

    @Synchronized
    private fun ensureStarted(): Int? {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        return runCatching {
            val s = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            server = s
            running = true
            executor.submit { acceptLoop(s) }
            s.localPort
        }.getOrNull()
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running && !s.isClosed) {
            val client = runCatching { s.accept() }.getOrNull() ?: break
            executor.submit { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 20_000
                val reader = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(reader) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1]

                var rangeHeader: String? = null
                while (true) {
                    val line = readLine(reader) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }

                val out = sock.getOutputStream()
                if (method != "GET" && method != "HEAD") {
                    writeSimple(out, 405, "Method Not Allowed")
                    return
                }
                if (!path.startsWith("/stream/")) {
                    writeSimple(out, 404, "Not Found")
                    return
                }
                val token = path.removePrefix("/stream/").substringBefore('?')
                val route = routes[token]
                if (route == null) {
                    writeSimple(out, 404, "Not Found")
                    return
                }
                when (route) {
                    is Route.Guarded -> {
                        if (route.expiresAtMs <= System.currentTimeMillis() || !route.serve(method, rangeHeader, out)) {
                            writeSimple(out, 502, "Bad Gateway")
                        }
                    }
                    is Route.AuthenticatedHttp -> handleAuthenticatedHttp(route, method, rangeHeader, out)
                    is Route.DeezerStriped -> handleDeezerStriped(route, method, rangeHeader, out)
                }
            }
        }
    }

    private fun handleAuthenticatedHttp(
        route: Route.AuthenticatedHttp,
        method: String,
        rangeHeader: String?,
        out: OutputStream,
    ) {
        val conn = openUpstream(route.upstreamUrl, route.bearerToken, route.pin, rangeHeader, method, route.route)
        try {
            val code = conn.responseCode
            val reason = conn.responseMessage ?: if (code == 206) "Partial Content" else "OK"
            val contentType = conn.contentType ?: "application/octet-stream"
            val contentLength = conn.contentLengthLong
            val contentRange = conn.getHeaderField("Content-Range")
            val acceptRanges = conn.getHeaderField("Accept-Ranges") ?: "bytes"

            val headers = buildString {
                append("HTTP/1.1 $code $reason\r\n")
                append("Content-Type: $contentType\r\n")
                if (contentLength >= 0L) append("Content-Length: $contentLength\r\n")
                if (!contentRange.isNullOrBlank()) append("Content-Range: $contentRange\r\n")
                append("Accept-Ranges: $acceptRanges\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray(Charsets.US_ASCII))
            if (method == "GET") {
                val stream = if (code in 200..299) runCatching { conn.inputStream }.getOrNull() else runCatching { conn.errorStream }.getOrNull()
                stream?.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            out.flush()
        } finally {
            conn.disconnect()
        }
    }

    private fun handleDeezerStriped(
        route: Route.DeezerStriped,
        method: String,
        rangeHeader: String?,
        out: OutputStream,
    ) {
        val requestedRange = parseRangeHeader(rangeHeader)
        // Align upstream fetch down to a 2048-byte stripe boundary so stripe index (offset / 2048) stays exact!
        val alignedStart = if (requestedRange != null) {
            (requestedRange.first / STRIPE_SIZE.toLong()) * STRIPE_SIZE.toLong()
        } else {
            0L
        }
        val upstreamRange = when {
            requestedRange == null -> null
            requestedRange.second != null -> "bytes=$alignedStart-${requestedRange.second}"
            alignedStart > 0L -> "bytes=$alignedStart-"
            else -> null
        }

        val conn = (URI(route.cdnUrl).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = if (method == "HEAD") "HEAD" else "GET"
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36")
            if (upstreamRange != null) setRequestProperty("Range", upstreamRange)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                writeSimple(out, code.coerceIn(400, 599), "Upstream Error")
                return
            }

            val totalSize = parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
                ?: conn.contentLengthLong.takeIf { it > 0L && alignedStart == 0L }
                ?: -1L

            val reqStart = requestedRange?.first ?: 0L
            val reqEnd = when {
                requestedRange?.second != null && totalSize > 0L -> requestedRange.second!!.coerceAtMost(totalSize - 1L)
                requestedRange?.second != null -> requestedRange.second!!
                totalSize > 0L -> totalSize - 1L
                else -> -1L
            }
            val outLength = if (reqEnd >= reqStart) (reqEnd - reqStart + 1L) else -1L
            val isPartial = requestedRange != null && totalSize > 0L

            val headers = buildString {
                if (isPartial) {
                    append("HTTP/1.1 206 Partial Content\r\n")
                    append("Content-Range: bytes $reqStart-$reqEnd/$totalSize\r\n")
                } else {
                    append("HTTP/1.1 200 OK\r\n")
                }
                append("Content-Type: ${route.contentType}\r\n")
                if (outLength >= 0L) append("Content-Length: $outLength\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray(Charsets.US_ASCII))
            if (method == "HEAD") {
                out.flush()
                return
            }

            conn.inputStream.use { input ->
                var stripeIndex = alignedStart / STRIPE_SIZE.toLong()
                var skipBytes = (reqStart - alignedStart).coerceAtLeast(0L)
                var remainingToWrite = if (outLength >= 0L) outLength else Long.MAX_VALUE
                val stripeBuf = ByteArray(STRIPE_SIZE)

                while (remainingToWrite > 0L) {
                    val read = readFully(input, stripeBuf)
                    if (read <= 0) break

                    val plain = if (stripeIndex % 3L == 0L && read == STRIPE_SIZE) {
                        decryptDeezerStripe(stripeBuf, read, route.blowfishKey)
                    } else {
                        stripeBuf
                    }
                    stripeIndex++

                    val startInChunk = skipBytes.coerceAtMost(read.toLong()).toInt()
                    skipBytes = (skipBytes - startInChunk).coerceAtLeast(0L)
                    val available = read - startInChunk
                    if (available > 0) {
                        val toWrite = minOf(available.toLong(), remainingToWrite).toInt()
                        out.write(plain, startInChunk, toWrite)
                        remainingToWrite -= toWrite
                    }
                }
            }
            out.flush()
        } finally {
            conn.disconnect()
        }
    }

    private fun openUpstream(url: String, bearerToken: String, pin: String?, rangeHeader: String?, method: String, route: ((java.net.URL) -> java.net.URL?)?): HttpURLConnection {
        val origin = URI(url)
        var current = origin
        var forwardCredentials = true
        repeat(4) {
            require(current.userInfo == null && current.host != null && current.scheme in setOf("http", "https")) {
                "Unsupported audio stream redirect."
            }
            forwardCredentials = forwardCredentials && AuraCoreTls.sameOrigin(origin, current)
            val tailnetUrl = if (forwardCredentials) route?.invoke(current.toURL()) else null
            val upstream = when {
                tailnetUrl != null -> tailnetUrl.openConnection() as HttpURLConnection
                forwardCredentials -> AuraCoreTls.openProtected(current, pin)
                else -> current.toURL().openConnection() as HttpURLConnection
            }
            val conn = upstream.apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "AURA-AMP/2.0")
                if (forwardCredentials && bearerToken.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
                if (!rangeHeader.isNullOrBlank()) {
                    setRequestProperty("Range", rangeHeader)
                }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (!loc.isNullOrBlank()) {
                    current = current.resolve(loc)
                    return@repeat
                }
            }
            return conn
        }
        throw java.io.IOException("Too many audio stream redirects.")
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun parseRangeHeader(header: String?): Pair<Long, Long?>? {
        if (header.isNullOrBlank() || !header.startsWith("bytes=")) return null
        val spec = header.removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).trim().toLongOrNull() ?: return null
        val end = spec.substring(dash + 1).trim().toLongOrNull()
        return start.coerceAtLeast(0L) to end
    }

    private fun parseTotalFromContentRange(header: String?): Long? =
        header?.substringAfter('/', "")?.trim()?.toLongOrNull()

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (prev == '\r'.code && sb.isNotEmpty()) sb.deleteCharAt(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
    }

    private fun writeSimple(out: OutputStream, code: Int, reason: String) {
        val msg = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(msg.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun randomToken(): String {
        val bytes = ByteArray(20)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        routes.entries.removeIf { it.value.expiresAtMs < now }
    }

    private val Route.expiresAtMs: Long
        get() = when (this) {
            is Route.AuthenticatedHttp -> expiresAtMs
            is Route.DeezerStriped -> expiresAtMs
            is Route.Guarded -> expiresAtMs
        }

    private const val STRIPE_SIZE = 2048
    private const val ROUTE_TTL_MS = 3 * 60 * 60 * 1000L
    private val DEEZER_IV = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
}
