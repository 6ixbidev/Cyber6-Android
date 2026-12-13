package com.cyber6.client

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Cyber6 v0.9.8 — "Get free WARP": anonymous Cloudflare WARP device
 * registration (wgcf-style), building a ready-to-import WireGuard
 * profile in one tap.
 *
 * The registration is FULLY ANONYMOUS: a fresh [Curve25519] keypair,
 * a random install id and a synthetic FCM token are the only things
 * sent — no name, email, phone or any personal data, and nothing is
 * linked to the user. Each call creates a NEW free WARP account
 * (the account id/token in the response are not needed afterwards
 * and are not stored; the private key lives only inside the
 * generated profile, like any imported WG profile).
 *
 * The request shape mirrors the known-working wgcf / warp-reg
 * clients: POST https://api.cloudflareclient.com/v0a2158/reg with
 * CF-Client-Version a-6.10-2158 and an okhttp User-Agent. This is
 * Cloudflare's unofficial client API — it may change or break; the
 * UI says so honestly and failures surface the real HTTP error.
 */

/** Minimal standard-alphabet Base64 (with padding), identical on JVM and every Android API level. */
object B64 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val REV = IntArray(128) { -1 }.apply {
        for (i in ALPHABET.indices) this[ALPHABET[i].code] = i
    }

    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i + 3 <= data.size) {
            val n = (data[i].toInt() and 0xFF shl 16) or (data[i + 1].toInt() and 0xFF shl 8) or
                (data[i + 2].toInt() and 0xFF)
            sb.append(ALPHABET[n shr 18]).append(ALPHABET[n shr 12 and 63])
                .append(ALPHABET[n shr 6 and 63]).append(ALPHABET[n and 63])
            i += 3
        }
        when (data.size - i) {
            1 -> {
                val n = data[i].toInt() and 0xFF shl 16
                sb.append(ALPHABET[n shr 18]).append(ALPHABET[n shr 12 and 63]).append("==")
            }
            2 -> {
                val n = (data[i].toInt() and 0xFF shl 16) or (data[i + 1].toInt() and 0xFF shl 8)
                sb.append(ALPHABET[n shr 18]).append(ALPHABET[n shr 12 and 63])
                    .append(ALPHABET[n shr 6 and 63]).append('=')
            }
        }
        return sb.toString()
    }

    /** Decodes padded or unpadded standard-alphabet Base64; throws on junk. */
    fun decode(text: String): ByteArray {
        val clean = text.trim().trimEnd('=')
        require(clean.length % 4 != 1) { "Invalid base64 length" }
        val out = ArrayList<Byte>(clean.length * 3 / 4 + 3)
        var acc = 0
        var accBits = 0
        for (ch in clean) {
            val v = if (ch.code < 128) REV[ch.code] else -1
            require(v >= 0) { "Invalid base64 character: $ch" }
            acc = (acc shl 6) or v
            accBits += 6
            if (accBits >= 8) {
                accBits -= 8
                out.add((acc shr accBits and 0xFF).toByte())
            }
        }
        return ByteArray(out.size) { out[it] }
    }
}

/** The parts of a registration response the profile is built from. */
data class WarpRegistration(
    val deviceId: String,
    val addressV4: String?,       // e.g. "172.16.0.2" (no prefix in the response)
    val addressV6: String?,       // e.g. "2606:4700:110:..." (no prefix)
    val peerPublicKey: String,
    val peerEndpointHost: String?, // e.g. "engage.cloudflareclient.com:2408"
    val clientId: String?          // base64 of the 3 WARP reserved bytes
)

/**
 * Pure builders (no Android APIs): the registration request JSON,
 * the reserved-bytes derivation and the .conf text. JVM-tested in
 * build-core/WarpTestMain.kt with synthetic responses only.
 */
object WarpConfBuilder {

    /** Canonical WARP endpoint the generated profile points at. */
    const val DEFAULT_ENDPOINT = "engage.cloudflareclient.com:2408"

    private const val ID_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /** The 3 WireGuard "reserved" bytes a WARP client_id encodes, or null when absent/undecodable. */
    fun reservedFromClientId(clientId: String?): List<Int>? {
        if (clientId.isNullOrBlank()) return null
        val bytes = try { B64.decode(clientId) } catch (e: Exception) { return null }
        if (bytes.size != 3) return null
        return bytes.map { it.toInt() and 0xFF }
    }

    /** 22-char random install id, the warp-reg/wgcf alphabet. */
    fun newInstallId(random: SecureRandom = SecureRandom()): String =
        buildString(22) { repeat(22) { append(ID_CHARS[random.nextInt(ID_CHARS.length)]) } }

    /** Synthetic FCM token in the shape the registration clients send: "<install_id>:APA91b<134 random>". */
    fun newFcmToken(installId: String, random: SecureRandom = SecureRandom()): String =
        installId + ":APA91b" + buildString(134) {
            repeat(134) { append(ID_CHARS[random.nextInt(ID_CHARS.length)]) }
        }

    /** The /reg request body (wgcf/warp-reg field set). */
    fun buildRequestJson(publicKeyB64: String, installId: String, fcmToken: String, tos: String): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
        return "{" +
            "\"key\":\"${esc(publicKeyB64)}\"," +
            "\"install_id\":\"${esc(installId)}\"," +
            "\"fcm_token\":\"${esc(fcmToken)}\"," +
            "\"tos\":\"${esc(tos)}\"," +
            "\"model\":\"Android\"," +
            "\"serial_number\":\"${esc(installId)}\"," +
            "\"type\":\"Android\"," +
            "\"locale\":\"en_US\"" +
            "}"
    }

    /**
     * Builds the .conf text for a fetched registration. The endpoint
     * is the canonical [DEFAULT_ENDPOINT] (the profile can then be
     * optimised with the endpoint scanner). The reserved bytes ride
     * along as a "Reserved" line in [Peer] — an extension key our
     * own parser/converter understands (the sing-box-lx core maps
     * it to the peer's `reserved` field); other clients ignore the
     * profile's extra line on export at worst.
     */
    fun buildConf(privateKeyB64: String, reg: WarpRegistration): String {
        val addresses = mutableListOf<String>()
        reg.addressV4?.takeIf { it.isNotBlank() }?.let { addresses.add("$it/32") }
        reg.addressV6?.takeIf { it.isNotBlank() }?.let { addresses.add("$it/128") }
        require(addresses.isNotEmpty()) { "Registration response has no interface addresses" }
        require(reg.peerPublicKey.isNotBlank()) { "Registration response has no peer public key" }
        val sb = StringBuilder()
        sb.append("[Interface]\n")
        sb.append("PrivateKey = ").append(privateKeyB64).append('\n')
        sb.append("Address = ").append(addresses.joinToString(", ")).append('\n')
        sb.append("DNS = 1.1.1.1, 1.0.0.1, 2606:4700:4700::1111, 2606:4700:4700::1001\n")
        sb.append("\n[Peer]\n")
        sb.append("PublicKey = ").append(reg.peerPublicKey).append('\n')
        reservedFromClientId(reg.clientId)?.let { r ->
            sb.append("Reserved = ").append(r.joinToString(", ")).append('\n')
        }
        sb.append("AllowedIPs = 0.0.0.0/0, ::/0\n")
        sb.append("Endpoint = ").append(DEFAULT_ENDPOINT).append('\n')
        return sb.toString()
    }
}

/** Blocking registration + async wrapper. All network off the UI thread. */
object WarpFetcher {

    sealed class Result {
        data class Ok(val confText: String) : Result()
        data class Err(val message: String) : Result()
    }

    private const val REG_URL = "https://api.cloudflareclient.com/v0a2158/reg"
    private const val MAX_BYTES = 256 * 1024

    /** Current UTC time in the ISO-8601-with-millis shape the clients send as `tos`. */
    fun tosNow(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    /** One anonymous registration. Blocking — call off the UI thread. */
    fun registerSync(): Result {
        val privateKey = Curve25519.generatePrivateKey()
        val publicKeyB64 = B64.encode(Curve25519.publicKey(privateKey))
        val installId = WarpConfBuilder.newInstallId()
        val body = WarpConfBuilder.buildRequestJson(
            publicKeyB64, installId, WarpConfBuilder.newFcmToken(installId), tosNow()
        )
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(REG_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("User-Agent", "okhttp/3.12.1")
                setRequestProperty("CF-Client-Version", "a-6.10-2158")
                setRequestProperty("Accept", "application/json")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                return Result.Err("HTTP $code from Cloudflare")
            }
            val text = conn.inputStream.use { input ->
                val buf = input.readBytes()
                if (buf.size > MAX_BYTES) return Result.Err("Cloudflare response too large")
                String(buf, Charsets.UTF_8)
            }
            val reg = parseResponse(text)
                ?: return Result.Err("Unexpected response from Cloudflare")
            Result.Ok(WarpConfBuilder.buildConf(B64.encode(privateKey), reg))
        } catch (e: Exception) {
            Result.Err(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** Extracts a [WarpRegistration] from the /reg JSON; null when the shape is off. */
    fun parseResponse(text: String): WarpRegistration? {
        return try {
            val root = JSONObject(text)
            val config = root.getJSONObject("config")
            val addresses = config.getJSONObject("interface").getJSONObject("addresses")
            val peer = config.getJSONArray("peers").getJSONObject(0)
            val endpointHost = peer.optJSONObject("endpoint")?.optString("host")?.ifBlank { null }
            WarpRegistration(
                deviceId = root.optString("id"),
                addressV4 = addresses.optString("v4").ifBlank { null },
                addressV6 = addresses.optString("v6").ifBlank { null },
                peerPublicKey = peer.getString("public_key"),
                peerEndpointHost = endpointHost,
                clientId = config.optString("client_id").ifBlank { null }
            )
        } catch (e: Exception) {
            null
        }
    }

    /** Registers on a background thread; [callback] runs on that same thread. */
    fun fetchAsync(callback: (Result) -> Unit) {
        Thread {
            val r = try { registerSync() } catch (e: Exception) {
                Result.Err(e.message ?: e.javaClass.simpleName)
            }
            callback(r)
        }.start()
    }
}
