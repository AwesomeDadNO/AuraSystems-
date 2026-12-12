package com.aura.amp.repository

import no.aura.sdk.AuraSdkBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.URL
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.TimeZone

class P2SecurityConnectionTest {

    @Test
    fun deviceIdentitySigningAndSpkiPinVerificationOverNativeFfi() {
        val identity = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        assertTrue(AuraSdkBridge.verifySpkiPin(identity.spkiPin, identity.publicKeySpkiBase64))
        assertFalse(AuraSdkBridge.verifySpkiPin("B".repeat(43) + "=", identity.publicKeySpkiBase64))

        val challenge = "aura-mobile-pop-challenge".toByteArray()
        val sig = AuraSdkBridge.signP256(identity.pkcs8Base64, challenge).getOrThrow()
        assertTrue(AuraSdkBridge.verifyP256Signature(identity.publicKeySpkiBase64, challenge, sig))
        assertFalse(AuraSdkBridge.verifyP256Signature(identity.publicKeySpkiBase64, "tampered".toByteArray(), sig))
    }

    @Test
    fun certRenewDescriptorRejectsCleartextAndVerifiesPopSignature() {
        val id = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        val challenge = ByteArray(16).also { SecureRandom().nextBytes(it) }
        assertTrue(
            AuraSdkBridge.buildCertRenewRequest(
                "http://192.168.1.10:8989",
                "ac_tok",
                id.pkcs8Base64,
                id.publicKeySpkiBase64,
                challenge,
            ).isFailure
        )

        val desc = AuraSdkBridge.buildCertRenewRequest(
            "https://192.168.1.10:8443",
            "ac_tok",
            id.pkcs8Base64,
            id.publicKeySpkiBase64,
            challenge,
        ).getOrThrow()
        assertEquals("POST", desc.method)
        assertEquals("https://192.168.1.10:8443/api/auraguard/certificate/renew", desc.url)
        val body = org.json.JSONObject(desc.bodyJson!!)
        assertTrue(
            AuraSdkBridge.verifyP256Signature(
                body.getString("spki_base64"),
                Base64.getDecoder().decode(body.getString("challenge_base64")),
                body.getString("signature_base64"),
            )
        )
    }

    @Test
    fun openPinnedRejectsCleartextAndInvalidPins() {
        val pin = "A".repeat(43) + "="
        assertThrows(IllegalArgumentException::class.java) {
            AuraCoreTls.openPinned(URL("http://192.168.1.10:8989/api/v1/link/me"), pin)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AuraCoreTls.openPinned(URL("https://192.168.1.10:8443/api/v1/link/me"), "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AuraCoreTls.openPinned(URL("https://192.168.1.10:8443/api/v1/link/me"), "not-a-pin")
        }
    }

    @Test
    fun clientCertificateEpochExpirySpkiAndRevocationValidation() {
        val id = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        val other = AuraSdkBridge.generateDeviceIdentity().getOrThrow()
        val now = System.currentTimeMillis() / 1000L

        val validCert = buildTestX509Cert(id.publicKeySpkiBase64, id.pkcs8Base64, now - 60, now + 86_400)
        val validRes = AuraCoreTls.validateClientCertificate(validCert, id.publicKeySpkiBase64, 1, 2, now, false)
        assertTrue(validRes.valid)
        assertEquals(2L, validRes.nextEpoch)

        val downgrade = AuraCoreTls.validateClientCertificate(validCert, id.publicKeySpkiBase64, 3, 2, now, false)
        assertFalse(downgrade.valid)
        assertEquals("epoch_downgrade", downgrade.reason)

        val mismatch = AuraCoreTls.validateClientCertificate(validCert, other.publicKeySpkiBase64, 1, 2, now, false)
        assertFalse(mismatch.valid)
        assertEquals("certificate_spki_mismatch", mismatch.reason)

        val expiredCert = buildTestX509Cert(id.publicKeySpkiBase64, id.pkcs8Base64, now - 3600, now - 30)
        val expired = AuraCoreTls.validateClientCertificate(expiredCert, id.publicKeySpkiBase64, 1, 2, now, false)
        assertFalse(expired.valid)
        assertEquals("certificate_expired", expired.reason)

        val revoked = AuraCoreTls.validateClientCertificate(validCert, id.publicKeySpkiBase64, 1, 2, now, true)
        assertFalse(revoked.valid)
        assertEquals("device_revoked", revoked.reason)
    }

    @Test
    fun endpointPrioritizationAndBoundedReconnectBackoff() {
        val sorted = AuraSdkBridge.prioritizeEndpoints(
            listOf(
                "https://auraserver.tail6f1818.ts.net:8443",
                "https://100.77.182.107:8443",
                "https://192.168.1.42:8443",
            )
        )
        assertEquals("https://192.168.1.42:8443", sorted.first())
        assertEquals(500L, AuraSdkBridge.nextReconnectDelayMs(0, 500L, 4000L))
        assertEquals(1000L, AuraSdkBridge.nextReconnectDelayMs(1, 500L, 4000L))
        assertEquals(4000L, AuraSdkBridge.nextReconnectDelayMs(8, 500L, 4000L))
    }

    private fun buildTestX509Cert(
        subjectSpkiB64: String,
        signerPkcs8B64: String,
        notBeforeUnix: Long,
        notAfterUnix: Long,
    ): ByteArray {
        val spki = Base64.getDecoder().decode(subjectSpkiB64)
        val privKey: PrivateKey = KeyFactory.getInstance("EC")
            .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(signerPkcs8B64)))
        val sigAlgId = derSeq(derOid(1, 2, 840, 10045, 4, 3, 2))
        val dn = derSeq(derSet(derSeq(derOid(2, 5, 4, 3), derUtf8("AuraMobileTest"))))
        val serial = BigInteger(63, SecureRandom()).abs().toByteArray().let {
            if (it.isEmpty() || it[0] == 0.toByte()) byteArrayOf(1) else it
        }
        val tbs = derSeq(
            derTlv(0xA0, derTlv(0x02, byteArrayOf(2))),
            derTlv(0x02, serial),
            sigAlgId,
            dn,
            derSeq(derUtcTime(notBeforeUnix), derUtcTime(notAfterUnix)),
            dn,
            spki,
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(privKey)
            update(tbs)
            sign()
        }
        return derSeq(tbs, sigAlgId, derTlv(0x03, byteArrayOf(0) + signature))
    }

    private fun derTlv(tag: Int, content: ByteArray): ByteArray {
        val len = when {
            content.size < 128 -> byteArrayOf(content.size.toByte())
            content.size < 256 -> byteArrayOf(0x81.toByte(), content.size.toByte())
            else -> byteArrayOf(0x82.toByte(), (content.size shr 8).toByte(), (content.size and 0xFF).toByte())
        }
        return ByteArrayOutputStream().apply { write(tag); write(len); write(content) }.toByteArray()
    }

    private fun derSeq(vararg items: ByteArray): ByteArray =
        derTlv(0x30, items.fold(ByteArrayOutputStream()) { acc, b -> acc.apply { write(b) } }.toByteArray())

    private fun derSet(vararg items: ByteArray): ByteArray =
        derTlv(0x31, items.fold(ByteArrayOutputStream()) { acc, b -> acc.apply { write(b) } }.toByteArray())

    private fun derUtf8(s: String): ByteArray = derTlv(0x0C, s.toByteArray(Charsets.UTF_8))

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
