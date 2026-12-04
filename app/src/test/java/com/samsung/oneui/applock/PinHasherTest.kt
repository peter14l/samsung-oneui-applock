package com.samsung.oneui.applock

import com.samsung.oneui.applock.data.pref.PinHasher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class PinHasherTest {

    @Test
    fun `hashV2 creates unique salted pbkdf2v2 hashes and verifies correctly`() {
        val hash1 = PinHasher.hashV2("1234")
        val hash2 = PinHasher.hashV2("1234")

        assertTrue(hash1.startsWith(PinHasher.PBKDF2_V2_PREFIX))
        assertTrue(hash2.startsWith(PinHasher.PBKDF2_V2_PREFIX))
        assertTrue(hash1 != hash2)

        assertTrue(PinHasher.verify("1234", hash1) { "unused" })
        assertTrue(PinHasher.verify("1234", hash2) { "unused" })
        assertFalse(PinHasher.verify("9999", hash1) { "unused" })
    }

    @Test
    fun `verify supports legacy v1 pbkdf2 and sha256 hashes`() {
        val salt = "0123456789abcdef0123456789abcdef"

        val spec = PBEKeySpec("5678".toCharArray(), salt.toByteArray(Charsets.UTF_8), 12_000, 256)
        val v1Bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val v1Hash = PinHasher.PBKDF2_V1_PREFIX + v1Bytes.joinToString("") { "%02x".format(it) }

        assertTrue(PinHasher.verify("5678", v1Hash) { salt })
        assertFalse(PinHasher.verify("0000", v1Hash) { salt })

        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt.toByteArray(Charsets.UTF_8))
        val sha256Hash = md.digest("4321".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        assertTrue(PinHasher.verify("4321", sha256Hash) { salt })
        assertFalse(PinHasher.verify("1234", sha256Hash) { salt })
    }

    @Test
    fun `verify rejects malformed v2 hash`() {
        assertFalse(PinHasher.verify("1234", "${PinHasher.PBKDF2_V2_PREFIX}malformed_without_colon") { "unused" })
    }
}
