package com.cyber6.client

import java.math.BigInteger
import java.security.SecureRandom

/**
 * Cyber6 v0.9.8 — self-contained X25519 (RFC 7748) for the WARP
 * auto-fetch keypair.
 *
 * Why hand-rolled: java.security's XDH is API 28+ and its provider
 * behaviour varies across OEM builds, while Cyber6 supports API 24+.
 * This implementation is pure Kotlin (BigInteger Montgomery ladder),
 * identical on every API level and on the JVM, where it is validated
 * against the RFC 7748 §5.2/§6.1 vectors (see
 * build-core/WarpTestMain.kt). It is used for ONE key generation per
 * WARP fetch, so BigInteger speed (a few ms) is irrelevant.
 *
 * Keys are raw 32-byte little-endian values, exactly as WireGuard
 * base64 keys expect.
 */
object Curve25519 {

    /** Field prime p = 2^255 - 19. */
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))

    /** Ladder constant a24 = (486662 - 2) / 4 = 121665. */
    private val A24: BigInteger = BigInteger.valueOf(121665)

    private val BASEPOINT: ByteArray = ByteArray(32).apply { this[0] = 9 }

    /** A fresh 32-byte private key (clamping happens inside [scalarMult]). */
    fun generatePrivateKey(random: SecureRandom = SecureRandom()): ByteArray {
        val k = ByteArray(32)
        random.nextBytes(k)
        return k
    }

    /** The WireGuard public key for [privateKey]: X25519(k, 9). */
    fun publicKey(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASEPOINT)

    /**
     * RFC 7748 X25519: decode [scalar] with clamping, decode [uBytes]
     * as a little-endian u-coordinate (top bit masked), run the
     * Montgomery ladder, return the 32-byte little-endian result.
     */
    fun scalarMult(scalar: ByteArray, uBytes: ByteArray): ByteArray {
        require(scalar.size == 32 && uBytes.size == 32) { "X25519 inputs must be 32 bytes" }

        // Decode the scalar with the RFC 7748 clamping.
        val kBytes = scalar.copyOf()
        kBytes[0] = (kBytes[0].toInt() and 248).toByte()
        kBytes[31] = (kBytes[31].toInt() and 127).toByte()
        kBytes[31] = (kBytes[31].toInt() or 64).toByte()
        val k = decodeLittleEndian(kBytes)

        // Decode u, masking the top bit as X25519 requires.
        val uCopy = uBytes.copyOf()
        uCopy[31] = (uCopy[31].toInt() and 0x7f).toByte()
        val x1 = decodeLittleEndian(uCopy)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val bit = k.shiftRight(t).and(BigInteger.ONE).toInt()
            swap = swap xor bit
            if (swap == 1) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = bit

            // Ladder step (RFC 7748 §5 formulas, all arithmetic mod p).
            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)
            val daPlusCb = da.add(cb).mod(P)
            val daMinusCb = da.subtract(cb).mod(P)
            x3 = daPlusCb.multiply(daPlusCb).mod(P)
            z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P)
        }
        if (swap == 1) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }

        // Result: x2 / z2 (mod p). A zero z2 (degenerate peer input)
        // yields all-zero output instead of throwing.
        val result = try {
            x2.multiply(z2.modInverse(P)).mod(P)
        } catch (e: ArithmeticException) {
            BigInteger.ZERO
        }
        return encodeLittleEndian(result)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val be = ByteArray(bytes.size)
        for (i in bytes.indices) be[bytes.size - 1 - i] = bytes[i]
        return BigInteger(1, be)
    }

    private fun encodeLittleEndian(v: BigInteger): ByteArray {
        val be = v.toByteArray() // big-endian, minimal length, may carry a sign byte
        val out = ByteArray(32)
        // Copy the low 32 bytes of the big-endian form, reversed.
        val srcStart = maxOf(0, be.size - 32)
        val count = be.size - srcStart
        for (i in 0 until count) {
            out[i] = be[be.size - 1 - i]
        }
        return out
    }
}
