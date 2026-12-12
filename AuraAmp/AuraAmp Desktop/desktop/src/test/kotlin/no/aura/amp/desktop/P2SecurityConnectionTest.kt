package no.aura.amp.desktop

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import no.aura.amp.desktop.core.AuraCoreTls
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopStorage
import no.aura.connect.storage.SecureStorage
import no.aura.sdk.AuraSdkBridge
import no.aura.sdk.SdkConnectionState
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.URI
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class P2SecurityConnectionTest {
    @get:Rule
    val tempDir = TemporaryFolder()

    private class MemoryVault : SecureStorage {
        private val map = linkedMapOf<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    @Test
    fun encryptedVaultProtectsSecretsAndMigratesPlaintextSafely() {
        val vaultDir = tempDir.newFolder("desktop-vault")
        DesktopStorage.configure(vaultDir, deviceName = "AuraTestMac")
        val rawFile = File(vaultDir, "vault/p21-test.properties")
        rawFile.parentFile.mkdirs()
        rawFile.writeText("legacy.secret=ac_legacy_plaintext_token_999\n")

        val secure = DesktopStorage.vault("p21-test")
        assertEquals("ac_legacy_plaintext_token_999", secure.get("legacy.secret"))
        secure.put("auracore.token", "ac_vaulted_secret_abc")
        assertEquals("ac_vaulted_secret_abc", secure.get("auracore.token"))

        val onDisk = rawFile.readText()
        assertFalse("Secrets must not stay plaintext on disk", onDisk.contains("ac_vaulted_secret_abc"))
        assertFalse("Migrated legacy secret must be sealed", onDisk.contains("ac_legacy_plaintext_token_999"))
        assertTrue(onDisk.contains("enc_v1"))
    }

    @Test
    fun trustMigrationPreservesPinnedHttpsAndRejectsInsecureLegacy() {
        val validVault = MemoryVault().apply {
            put(AuraCoreTls.KEY_SERVER_URL, "https://192.168.1.20:8443")
            put(AuraCoreTls.KEY_TLS_PIN, "A".repeat(43) + "=")
            put(AuraCoreTls.KEY_ACCESS_TOKEN, "ac_valid_token_123")
            put(AuraCoreTls.KEY_SERVER_ID, "core-1")
        }
        val validRepo = DesktopAuraCoreRepository(vault = validVault)
        assertTrue(validRepo.connectionInfo.value.connected)
        assertFalse(validRepo.connectionInfo.value.rePairRequired)
        assertEquals("ac_valid_token_123", validVault.get(AuraCoreTls.KEY_ACCESS_TOKEN))

        val insecureVault = MemoryVault().apply {
            put(AuraCoreTls.KEY_SERVER_URL, "http://192.168.1.20:8989")
            put(AuraCoreTls.KEY_ACCESS_TOKEN, "ac_legacy_cleartext_token")
        }
        val insecureRepo = DesktopAuraCoreRepository(vault = insecureVault)
        assertFalse(insecureRepo.connectionInfo.value.connected)
        assertTrue(insecureRepo.connectionInfo.value.rePairRequired)
        assertEquals(SdkConnectionState.REVOKED.name, insecureRepo.connectionInfo.value.connectionState)
        assertEquals(null, insecureVault.get(AuraCoreTls.KEY_ACCESS_TOKEN))
    }

    @Test
    fun strictTlsRejectsCleartextAndMissingPin() {
        val validPin = "A".repeat(43) + "="
        assertThrows(IllegalArgumentException::class.java) {
            AuraCoreTls.openPinned(URI("http://192.168.1.10:8989/api/v1/link/me"), validPin)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AuraCoreTls.openPinned(URI("https://192.168.1.10:8443/api/v1/link/me"), "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AuraCoreTls.openPinned(URI("https://192.168.1.10:8443/api/v1/link/me"), "invalid-pin")
        }
        assertTrue(AuraSdkBridge.buildHelloRequest("http://192.168.1.10:8989", "ac_tok").isFailure)
    }

    @Test
    fun certificateValidationDetectsExpiryMismatchDowngradeAndRevocation() {
        val identity = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        val other = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        val now = System.currentTimeMillis() / 1000L

        val validCert = buildTestX509Cert(
            subjectSpkiB64 = identity.publicKeySpkiBase64,
            signerPkcs8B64 = identity.pkcs8Base64,
            notBeforeUnix = now - 60,
            notAfterUnix = now + 86_400,
        )
        val ok = AuraCoreTls.validateClientCertificate(
            certDer = validCert,
            expectedSpkiBase64 = identity.publicKeySpkiBase64,
            lastEpoch = 1,
            presentedEpoch = 2,
            nowUnix = now,
            revoked = false,
        )
        assertTrue(ok.valid)
        assertEquals(2L, ok.nextEpoch)

        val downgraded = AuraCoreTls.validateClientCertificate(
            certDer = validCert,
            expectedSpkiBase64 = identity.publicKeySpkiBase64,
            lastEpoch = 3,
            presentedEpoch = 2,
            nowUnix = now,
            revoked = false,
        )
        assertFalse(downgraded.valid)
        assertEquals("epoch_downgrade", downgraded.reason)

        val wrongKey = AuraCoreTls.validateClientCertificate(
            certDer = validCert,
            expectedSpkiBase64 = other.publicKeySpkiBase64,
            lastEpoch = 1,
            presentedEpoch = 2,
            nowUnix = now,
            revoked = false,
        )
        assertFalse(wrongKey.valid)
        assertEquals("certificate_spki_mismatch", wrongKey.reason)

        val expiredCert = buildTestX509Cert(
            subjectSpkiB64 = identity.publicKeySpkiBase64,
            signerPkcs8B64 = identity.pkcs8Base64,
            notBeforeUnix = now - 7_200,
            notAfterUnix = now - 60,
        )
        val expired = AuraCoreTls.validateClientCertificate(
            certDer = expiredCert,
            expectedSpkiBase64 = identity.publicKeySpkiBase64,
            lastEpoch = 1,
            presentedEpoch = 2,
            nowUnix = now,
            revoked = false,
        )
        assertFalse(expired.valid)
        assertEquals("certificate_expired", expired.reason)

        val revoked = AuraCoreTls.validateClientCertificate(
            certDer = validCert,
            expectedSpkiBase64 = identity.publicKeySpkiBase64,
            lastEpoch = 2,
            presentedEpoch = 3,
            nowUnix = now,
            revoked = true,
        )
        assertFalse(revoked.valid)
        assertEquals("device_revoked", revoked.reason)
    }

    @Test
    fun endToEndPairingCertRenewalReplayRejectionAndRevocationAgainstHttpsServer() {
        val ksFile = File(tempDir.root, "server.p12")
        val pass = "test-pass"
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val gen = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "srv", "-keyalg", "EC", "-groupname", "secp256r1",
            "-dname", "CN=auraserver-test", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", ksFile.path, "-storepass", pass, "-noprompt",
        ).redirectErrorStream(true).start()
        check(gen.waitFor(10, TimeUnit.SECONDS) && gen.exitValue() == 0)

        val ks = KeyStore.getInstance("PKCS12").apply { ksFile.inputStream().use { load(it, pass.toCharArray()) } }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, pass.toCharArray()) }
        val serverPin = AuraCoreTls.pinOf(ks.getCertificate("srv"))

        val codeUsed = AtomicBoolean(false)
        val deviceRevoked = AtomicBoolean(false)
        val epochCounter = AtomicInteger(0)
        var enrolledSpki = ""

        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        })
        server.createContext("/api/v1/link/info") { ex ->
            val resp = JSONObject()
                .put("server_id", "core-test-1")
                .put("server_name", "Test Core")
                .put("type", "CORE")
                .put("api", 1)
                .put("tls", JSONObject().put("port", server.address.port).put("pin", serverPin))
                .toString().toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/api/v1/link/claim") { ex ->
            val req = JSONObject(ex.requestBody.bufferedReader().readText())
            val code = req.optString("code")
            val (status, body) = when {
                code != "482199" -> 401 to """{"error":"wrong_code"}"""
                !codeUsed.compareAndSet(false, true) -> 409 to """{"error":"wrong_code"}"""
                else -> {
                    enrolledSpki = req.optString("public_key_base64")
                    200 to JSONObject()
                        .put("status", "paired")
                        .put("token", "ac_p21_test_token")
                        .put("device_id", req.optString("device_id"))
                        .put("server", JSONObject().put("server_id", "core-test-1").put("server_name", "Test Core"))
                        .toString()
                }
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/auraguard/certificate/renew") { ex ->
            if (deviceRevoked.get() || ex.requestHeaders.getFirst("Authorization") != "Bearer ac_p21_test_token") {
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }
            val req = JSONObject(ex.requestBody.bufferedReader().readText())
            val spki = req.getString("spki_base64")
            val ch = Base64.getDecoder().decode(req.getString("challenge_base64"))
            val sig = req.getString("signature_base64")
            if (spki != enrolledSpki || !AuraSdkBridge.verifyP256Signature(spki, ch, sig)) {
                ex.sendResponseHeaders(401, -1)
                ex.close()
                return@createContext
            }
            val caId = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
            val now = System.currentTimeMillis() / 1000L
            val certDer = buildTestX509Cert(spki, caId.pkcs8Base64, now - 60, now + 86_400)
            val ep = epochCounter.incrementAndGet()
            ex.responseHeaders.add("Content-Type", "application/pkix-cert")
            ex.responseHeaders.add("X-AuraGuard-Epoch", ep.toString())
            ex.responseHeaders.add("X-AuraGuard-Cert-NotAfter", (now + 86_400).toString())
            ex.sendResponseHeaders(200, certDer.size.toLong())
            ex.responseBody.use { it.write(certDer) }
        }
        server.createContext("/api/v1/link/me") { ex ->
            val st = if (deviceRevoked.get()) 401 else 200
            val bytes = if (st == 200) """{"status":"ok"}""".toByteArray() else """{"error":"revoked"}""".toByteArray()
            ex.sendResponseHeaders(st, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            val baseHttps = "https://127.0.0.1:${server.address.port}"
            val vault = MemoryVault().apply {
                put(AuraCoreTls.KEY_SERVER_URL, baseHttps)
                put(AuraCoreTls.KEY_TLS_PIN, serverPin)
            }
            val repo = DesktopAuraCoreRepository(vault = vault)

            // 1. Wrong/expired pairing code rejected
            val bad = runBlocking { repo.claimCode(baseHttps, "000000") }
            assertTrue(bad.isFailure)

            // 2. Valid 6-digit pairing establishes pin, token, P-256 identity, and initial epoch=1 X.509 cert
            val paired = runBlocking { repo.claimCode(baseHttps, "482199") }.getOrThrow()
            assertTrue(paired.connected)
            assertEquals(1L, paired.certEpoch)
            assertEquals(SdkConnectionState.AUTHENTICATED.name, paired.connectionState)
            assertFalse(paired.rePairRequired)
            assertNotEquals("", enrolledSpki)

            // 3. Replay of used 6-digit pairing code rejected
            val replay = runBlocking { repo.claimCode(baseHttps, "482199") }
            assertTrue(replay.isFailure)

            // 4. Certificate renewal advances epoch monotonically
            val nextEpoch = runBlocking { repo.renewDeviceCertificate() }.getOrThrow()
            assertEquals(2L, nextEpoch)

            // 5. Device revocation clears credentials & locks state to REVOKED
            deviceRevoked.set(true)
            val verified = runBlocking { repo.verifySessionAndEpoch() }.getOrThrow()
            assertEquals(SdkConnectionState.REVOKED, verified)
            assertTrue(repo.connectionInfo.value.rePairRequired)
            assertFalse(repo.connectionInfo.value.connected)
            assertEquals(null, vault.get(AuraCoreTls.KEY_ACCESS_TOKEN))
        } finally {
            server.stop(0)
        }
    }

    companion object {
        internal fun buildTestX509Cert(
            subjectSpkiB64: String,
            signerPkcs8B64: String,
            notBeforeUnix: Long,
            notAfterUnix: Long,
        ): ByteArray {
            val spki = Base64.getDecoder().decode(subjectSpkiB64)
            val privKey: PrivateKey = KeyFactory.getInstance("EC")
                .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(signerPkcs8B64)))
            val sigAlgId = derSeq(derOid(1, 2, 840, 10045, 4, 3, 2)) // ecdsa-with-SHA256
            val dn = derSeq(derSet(derSeq(derOid(2, 5, 4, 3), derUtf8("AuraTest"))))
            val serial = BigInteger(63, SecureRandom()).abs().toByteArray().let {
                if (it.isEmpty() || it[0] == 0.toByte()) byteArrayOf(1) else it
            }
            val tbs = derSeq(
                derTag(0xA0, derInt(byteArrayOf(2))), // v3
                derInt(serial),
                sigAlgId,
                dn, // issuer
                derSeq(derUtcTime(notBeforeUnix), derUtcTime(notAfterUnix)),
                dn, // subject
                spki, // SubjectPublicKeyInfo DER
            )
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(privKey)
                update(tbs)
                sign()
            }
            return derSeq(tbs, sigAlgId, derBitString(signature))
        }

        private fun derLen(n: Int): ByteArray = when {
            n < 128 -> byteArrayOf(n.toByte())
            n < 256 -> byteArrayOf(0x81.toByte(), n.toByte())
            else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), (n and 0xFF).toByte())
        }

        private fun derTlv(tag: Int, content: ByteArray): ByteArray =
            ByteArrayOutputStream().apply {
                write(tag)
                write(derLen(content.size))
                write(content)
            }.toByteArray()

        private fun derSeq(vararg items: ByteArray): ByteArray =
            derTlv(0x30, items.fold(ByteArrayOutputStream()) { acc, b -> acc.apply { write(b) } }.toByteArray())

        private fun derSet(vararg items: ByteArray): ByteArray =
            derTlv(0x31, items.fold(ByteArrayOutputStream()) { acc, b -> acc.apply { write(b) } }.toByteArray())

        private fun derTag(tag: Int, inner: ByteArray): ByteArray = derTlv(tag, inner)
        private fun derInt(bytes: ByteArray): ByteArray = derTlv(0x02, bytes)
        private fun derUtf8(s: String): ByteArray = derTlv(0x0C, s.toByteArray(Charsets.UTF_8))
        private fun derBitString(bytes: ByteArray): ByteArray = derTlv(0x03, byteArrayOf(0) + bytes)

        private fun derUtcTime(unixSec: Long): ByteArray {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'").apply { timeZone = TimeZone.getTimeZone("UTC") }
            return derTlv(0x17, fmt.format(Date(unixSec * 1000L)).toByteArray(Charsets.US_ASCII))
        }

        private fun derOid(vararg arcs: Int): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(arcs[0] * 40 + arcs[1])
            for (i in 2 until arcs.size) {
                var v = arcs[i]
                val enc = mutableListOf<Int>()
                enc.add(v and 0x7F)
                v = v ushr 7
                while (v > 0) {
                    enc.add((v and 0x7F) or 0x80)
                    v = v ushr 7
                }
                enc.reversed().forEach { out.write(it) }
            }
            return derTlv(0x06, out.toByteArray())
        }
    }
}
