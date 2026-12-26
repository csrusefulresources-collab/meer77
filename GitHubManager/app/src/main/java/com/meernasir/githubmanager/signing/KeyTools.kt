package com.meernasir.githubmanager.signing

import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory

object KeyTools {

    // ---------- minimal DER writer (to build a self-signed certificate on the phone) ----------
    private fun derLen(n: Int): ByteArray {
        if (n < 128) return byteArrayOf(n.toByte())
        var x = n
        val b = ArrayList<Byte>()
        while (x > 0) {
            b.add(0, (x and 0xFF).toByte())
            x = x shr 8
        }
        return byteArrayOf((0x80 + b.size).toByte()) + b.toByteArray()
    }

    private fun tlv(tag: Int, data: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + derLen(data.size) + data

    private fun derInt(bytes: ByteArray): ByteArray {
        var s = bytes
        while (s.size > 1 && s[0] == 0.toByte() && (s[1].toInt() and 0xFF) < 128) s = s.copyOfRange(1, s.size)
        if (s.isEmpty()) s = byteArrayOf(0)
        if ((s[0].toInt() and 0xFF) >= 128) s = byteArrayOf(0) + s
        return tlv(2, s)
    }

    private fun rdn(oid: ByteArray, tag: Int, value: String): ByteArray =
        tlv(0x31, tlv(0x30, tlv(6, oid) + tlv(tag, value.toByteArray(Charsets.UTF_8))))

    /** Creates a PKCS12 keystore (RSA 2048, SHA256withRSA, valid until 2055) at [dest]. */
    fun generateKeystore(dest: File, alias: String, pass: String, cnName: String): Result<File> = runCatching {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val pubDer = kp.public.encoded

        val oidSha256Rsa = tlv(6, byteArrayOf(42, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 13, 1, 1, 11))
        val algId = tlv(0x30, oidSha256Rsa + byteArrayOf(5, 0))

        val cn = cnName.trim().ifEmpty { "Developer" }
        val nameSeq = tlv(
            0x30,
            rdn(byteArrayOf(85, 4, 3), 12, cn) +
                rdn(byteArrayOf(85, 4, 10), 12, cn) +
                rdn(byteArrayOf(85, 4, 6), 19, "PK")
        )

        var t = System.currentTimeMillis() / 1000
        val sb = ByteArray(5)
        for (i in 3 downTo 0) {
            sb[i] = (t % 256).toByte()
            t /= 256
        }
        sb[4] = (SecureRandom().nextInt(250) + 1).toByte()
        val serial = derInt(sb)

        val version = tlv(0xA0, derInt(byteArrayOf(2)))
        val validity = tlv(0x30, tlv(0x17, "250101000000Z".toByteArray()) + tlv(0x18, "20550101000000Z".toByteArray()))
        val tbs = tlv(0x30, version + serial + algId + nameSeq + validity + nameSeq + pubDer)

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(kp.private)
        sig.update(tbs)
        val sigRaw = sig.sign()
        val certDer = tlv(0x30, tbs + algId + tlv(3, byteArrayOf(0) + sigRaw))

        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certDer))

        val passChars = pass.toCharArray()
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(alias, kp.private, passChars, arrayOf<Certificate>(cert))

        dest.parentFile?.mkdirs()
        FileOutputStream(dest).use { ks.store(it, passChars) }

        val verify = KeyStore.getInstance("PKCS12")
        FileInputStream(dest).use { verify.load(it, passChars) }
        if (!verify.containsAlias(alias)) error("Verification failed")
        dest
    }

    /** Opens a keystore to check the password and returns all aliases inside. */
    fun validate(path: String, pass: String): Result<List<String>> = runCatching {
        val ks = KeyStore.getInstance("PKCS12")
        FileInputStream(path).use { ks.load(it, pass.toCharArray()) }
        ks.aliases().toList()
    }

    fun isJks(path: String): Boolean = try {
        FileInputStream(path).use { f ->
            val h = ByteArray(4)
            f.read(h) == 4 && h[0] == 0xFE.toByte() && h[1] == 0xED.toByte() && h[2] == 0xFE.toByte() && h[3] == 0xED.toByte()
        }
    } catch (_: Exception) {
        false
    }

    /** Re-protects the key with a new password; writes a NEW file, the old file stays as a backup. */
    fun changePassword(path: String, alias: String, oldPass: String, newPass: String, dest: File): Result<String> = runCatching {
        val oldChars = oldPass.toCharArray()
        val newChars = newPass.toCharArray()
        val ks = KeyStore.getInstance("PKCS12")
        FileInputStream(path).use { ks.load(it, oldChars) }
        var realAlias = alias
        for (a in ks.aliases()) if (a.equals(alias, ignoreCase = true)) realAlias = a
        val key = ks.getKey(realAlias, oldChars) ?: error("Key not found in keystore")
        val chain = ks.getCertificateChain(realAlias)
        val ks2 = KeyStore.getInstance("PKCS12")
        ks2.load(null, null)
        ks2.setKeyEntry(realAlias, key, newChars, chain)
        dest.parentFile?.mkdirs()
        FileOutputStream(dest).use { ks2.store(it, newChars) }
        val ks3 = KeyStore.getInstance("PKCS12")
        FileInputStream(dest).use { ks3.load(it, newChars) }
        if (!ks3.containsAlias(realAlias)) error("Verification failed")
        realAlias
    }

    fun randomPassword(n: Int): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        val rnd = SecureRandom()
        return buildString { repeat(n) { append(chars[rnd.nextInt(chars.length)]) } }
    }

    /**
     * GitHub "sealed box" encryption (libsodium crypto_box_seal) of a secret with the repository public key.
     * Returns base64 of the encrypted value, or null on failure.
     */
    fun sealSecret(publicKeyBase64: String, value: String): String? = try {
        val pub = android.util.Base64.decode(publicKeyBase64, android.util.Base64.DEFAULT)
        val msg = value.toByteArray(Charsets.UTF_8)
        val cipher = ByteArray(msg.size + 48)
        val ls = LazySodiumAndroid(SodiumAndroid())
        val ok = ls.cryptoBoxSeal(cipher, msg, msg.size.toLong(), pub)
        if (ok) android.util.Base64.encodeToString(cipher, android.util.Base64.NO_WRAP) else null
    } catch (e: Throwable) {
        null
    }
}
