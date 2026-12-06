package app.contri.protocol

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pairing and message authentication (port of src/crypto.ts).
 *
 * X25519 is implemented here in plain Kotlin (RFC 7748) rather than through
 * javax.crypto "XDH", because that is missing on older Android versions. It is
 * only used once per contact (pairing), so the BigInteger speed is fine; it is
 * NOT constant-time, which is acceptable under the trusted-group assumption.
 */
object Crypto {
    const val MAC_BITS = 32

    val PUBLIC_MAC_KEY: ByteArray = sha256("contri-sms-v1-public".toByteArray())

    class Identity(val pub: ByteArray, val priv: ByteArray)

    class DirectionalKeys(val send: ByteArray, val recv: ByteArray)

    fun generateIdentity(random: SecureRandom = SecureRandom()): Identity {
        val seed = ByteArray(32).also(random::nextBytes)
        return identityFromSeed(seed)
    }

    fun identityFromSeed(seed: ByteArray): Identity {
        require(seed.size == 32) { "seed must be 32 bytes" }
        return Identity(pub = X25519.publicKey(seed), priv = seed.copyOf())
    }

    /** Signed byte arrays compared as unsigned, like Uint8Array in the reference. */
    fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    fun deriveKeys(me: Identity, peerPub: ByteArray): DirectionalKeys {
        val shared = X25519.sharedSecret(me.priv, peerPub)
        val iAmLow = compareBytes(me.pub, peerPub) < 0
        val (low, high) = if (iAmLow) me.pub to peerPub else peerPub to me.pub
        val salt = low + high
        val lowToHigh = hkdfSha256(shared, salt, "contri-sms-v1 low->high".toByteArray(), 32)
        val highToLow = hkdfSha256(shared, salt, "contri-sms-v1 high->low".toByteArray(), 32)
        return if (iAmLow) DirectionalKeys(lowToHigh, highToLow) else DirectionalKeys(highToLow, lowToHigh)
    }

    /** First 32 bits of HMAC-SHA256, unsigned. */
    fun mac32(key: ByteArray, data: ByteArray): Long {
        val d = hmacSha256(key, data)
        return ((d[0].toLong() and 0xff) shl 24) or ((d[1].toLong() and 0xff) shl 16) or
            ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)
    }

    fun hash16(data: String): Int {
        val d = sha256(data.toByteArray(Charsets.UTF_8))
        return ((d[0].toInt() and 0xff) shl 8) or (d[1].toInt() and 0xff)
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC zero-pads keys to the block size, so an empty key equals 64 zero bytes
        // (SecretKeySpec refuses empty keys).
        mac.init(SecretKeySpec(if (key.isEmpty()) ByteArray(64) else key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** RFC 5869 HKDF with SHA-256. */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            t = hmacSha256(prk, t + info + byteArrayOf(counter.toByte()))
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOf(length)
    }
}

/** RFC 7748 X25519 with BigInteger arithmetic. */
object X25519 {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)
    private val BASE_POINT = ByteArray(32).also { it[0] = 9 }

    fun publicKey(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASE_POINT)

    fun sharedSecret(privateKey: ByteArray, peerPublic: ByteArray): ByteArray {
        val s = scalarMult(privateKey, peerPublic)
        if (s.all { it == 0.toByte() }) throw ProtocolException("invalid peer public key")
        return s
    }

    fun scalarMult(k: ByteArray, u: ByteArray): ByteArray {
        require(k.size == 32 && u.size == 32)
        val kc = k.copyOf()
        kc[0] = (kc[0].toInt() and 248).toByte()
        kc[31] = ((kc[31].toInt() and 127) or 64).toByte()
        val scalar = decodeLittleEndian(kc)
        val uc = u.copyOf()
        uc[31] = (uc[31].toInt() and 127).toByte()
        val x1 = decodeLittleEndian(uc).mod(P)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0
        for (t in 254 downTo 0) {
            val kt = if (scalar.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap == 1) {
                x2 = x3.also { x3 = x2 }
                z2 = z3.also { z3 = z2 }
            }
            swap = kt
            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            x3 = da.add(cb).pow(2).mod(P)
            z3 = x1.multiply(da.subtract(cb).pow(2)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(P)
        }
        if (swap == 1) {
            x2 = x3.also { x3 = x2 }
            z2 = z3.also { z3 = z2 }
        }
        val result = x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P)
        return encodeLittleEndian(result)
    }

    private fun decodeLittleEndian(b: ByteArray): BigInteger = BigInteger(1, b.reversedArray())

    private fun encodeLittleEndian(n: BigInteger): ByteArray {
        val be = n.toByteArray()
        val out = ByteArray(32)
        for (i in be.indices) {
            val pos = be.size - 1 - i
            if (i < 32) out[i] = be[pos]
        }
        return out
    }
}
