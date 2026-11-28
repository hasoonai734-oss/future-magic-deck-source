package com.droiddeck.launcher.steamauth

import android.util.Base64
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher

/**
 * Future Magic Deck: Steam's own sign-in API (IAuthenticationService over the Web API, the same
 * calls the Steam client login screen makes), so the player signs in from an accessible Android
 * screen instead of Big Picture. It ends with a SteamClient refresh token, which
 * SteamTokenHandoff hands to the Linux client.
 *
 * Requests are protobuf messages, base64'd into input_protobuf_encoded, exactly as the Steam
 * mobile app and node-steam-session do. Responses can be JSON or raw protobuf; we parse protobuf.
 *
 * Security: the password is RSA-encrypted (with the per-account key Steam returns) before it
 * leaves this process, is never logged, and is never written to disk. Only Steam's own tokens
 * are kept, and SteamTokenHandoff puts them in the client, not in app storage.
 */
object SteamAuthApi {
    private const val BASE = "https://api.steampowered.com/IAuthenticationService"
    internal const val MAX_RESPONSE_BYTES = 1024 * 1024
    private const val UA = "Mozilla/5.0 (Linux; Android) FutureMagicDeck"
    private const val PLATFORM_STEAMCLIENT = 1
    private const val PERSISTENCE_PERSISTENT = 1

    /** Steam Guard confirmation types (EAuthSessionGuardType). */
    enum class GuardType(val code: Int) {
        NONE(1), EMAIL_CODE(2), DEVICE_CODE(3), DEVICE_CONFIRMATION(4), MACHINE_TOKEN(5), UNKNOWN(-1);
        companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } ?: UNKNOWN }
    }

    data class AllowedConfirmation(val type: GuardType, val message: String)

    data class BeginResult(
        val clientId: Long,
        val requestId: ByteArray,
        val steamId: Long,
        val intervalSeconds: Float,
        val allowedConfirmations: List<AllowedConfirmation>,
        val weakToken: String?,
    ) {
        val needsEmailCode get() = allowedConfirmations.any { it.type == GuardType.EMAIL_CODE }
        val needsDeviceCode get() = allowedConfirmations.any { it.type == GuardType.DEVICE_CODE }
        val needsDeviceConfirmation get() = allowedConfirmations.any { it.type == GuardType.DEVICE_CONFIRMATION }
    }

    data class PollResult(
        val refreshToken: String?,
        val accessToken: String?,
        val accountName: String?,
        val newGuardData: String?,
        val hadRemoteInteraction: Boolean,
    )

    class SteamAuthException(message: String, val eresult: Int? = null) : Exception(message)

    private data class RsaKey(val mod: BigInteger, val exp: BigInteger, val timestamp: Long)

    private fun get(path: String, protobuf: ByteArray): ProtoMessage {
        val encoded = URLEncoder.encode(Base64.encodeToString(protobuf, Base64.NO_WRAP), "UTF-8")
        return request("$BASE/$path/v1/?input_protobuf_encoded=$encoded", "GET", null)
    }

    private fun post(path: String, protobuf: ByteArray): ProtoMessage {
        val body = "input_protobuf_encoded=" +
            URLEncoder.encode(Base64.encodeToString(protobuf, Base64.NO_WRAP), "UTF-8")
        return request("$BASE/$path/v1/", "POST", body.toByteArray(Charsets.UTF_8))
    }

    private fun request(url: String, method: String, body: ByteArray?): ProtoMessage {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/octet-stream, application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val eresult = conn.getHeaderField("x-eresult")?.toIntOrNull()
            if (code !in 200..299) {
                val detail = conn.getHeaderField("x-error_message")
                throw SteamAuthException("Steam returned HTTP $code" + (detail?.let { ": $it" } ?: ""), eresult)
            }
            if (eresult != null && eresult != 1) {
                throw SteamAuthException("Steam rejected the request (EResult $eresult)", eresult)
            }
            val bytes = conn.inputStream.use { readBounded(it) }
            return ProtoMessage.parse(bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun rsaKey(accountName: String): RsaKey {
        // CAuthentication_GetPasswordRSAPublicKey_Request { account_name = 1 }
        val req = ProtoWriter().string(1, accountName).toByteArray()
        val resp = get("GetPasswordRSAPublicKey", req)
        val mod = resp.string(1) ?: throw SteamAuthException("Steam did not return an RSA modulus")
        val exp = resp.string(2) ?: throw SteamAuthException("Steam did not return an RSA exponent")
        val ts = resp.long(3) ?: throw SteamAuthException("Steam did not return an RSA timestamp")
        return RsaKey(BigInteger(mod, 16), BigInteger(exp, 16), ts)
    }

    private fun encryptPassword(password: CharArray, key: RsaKey): String {
        val spec = RSAPublicKeySpec(key.mod, key.exp)
        val pub = KeyFactory.getInstance("RSA").generatePublic(spec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pub)
        val bytes = java.nio.charset.StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(password))
        val raw = ByteArray(bytes.remaining()).also { bytes.get(it) }
        return try {
            Base64.encodeToString(cipher.doFinal(raw), Base64.NO_WRAP)
        } finally {
            raw.fill(0)
            if (bytes.hasArray()) bytes.array().fill(0)   // A14: the encoder's backing array held the password too
        }
    }

    /** A14: reads a response in 8 KiB chunks and refuses one past [MAX_RESPONSE_BYTES]. */
    internal fun readBounded(input: java.io.InputStream, max: Int = MAX_RESPONSE_BYTES): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw java.io.IOException("Steam response is larger than $max bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Begins a credentials sign-in. The password is encrypted here and discarded immediately;
     * callers should clear their own copy too.
     */
    fun begin(accountName: String, password: CharArray, deviceName: String, guardData: String?): BeginResult {
        val key = rsaKey(accountName)
        val encrypted = encryptPassword(password, key)
        // CAuthentication_BeginAuthSessionViaCredentials_Request
        val device = ProtoWriter().string(1, deviceName).int32(2, PLATFORM_STEAMCLIENT)
        val req = ProtoWriter()
            .string(1, deviceName)
            .string(2, accountName)
            .string(3, encrypted)
            .uint(4, key.timestamp)
            .int32(6, PLATFORM_STEAMCLIENT)
            .int32(7, PERSISTENCE_PERSISTENT)
            .message(9, device)
        if (!guardData.isNullOrEmpty()) req.string(10, guardData)
        val resp = post("BeginAuthSessionViaCredentials", req.toByteArray())
        val confirmations = resp.messages(4).map {
            AllowedConfirmation(GuardType.of(it.long(1)?.toInt() ?: -1), it.string(2) ?: "")
        }
        return BeginResult(
            clientId = resp.long(1) ?: throw SteamAuthException("Steam did not return a client id"),
            requestId = resp.bytes(2) ?: ByteArray(0),
            steamId = resp.long(5) ?: 0L,
            intervalSeconds = resp.float(3) ?: 5f,
            allowedConfirmations = confirmations,
            weakToken = resp.string(6),
        )
    }

    /** Submits an email or mobile-authenticator Steam Guard code. */
    fun submitGuardCode(clientId: Long, steamId: Long, code: String, type: GuardType) {
        // CAuthentication_UpdateAuthSessionWithSteamGuardCode_Request
        val req = ProtoWriter()
            .uint(1, clientId)
            .fixed64(2, steamId)
            .string(3, code.trim())
            .int32(4, type.code)
        post("UpdateAuthSessionWithSteamGuardCode", req.toByteArray())
    }

    /** Polls for completion. Returns tokens once the user has answered Steam Guard. */
    fun poll(clientId: Long, requestId: ByteArray): PollResult {
        // CAuthentication_PollAuthSessionStatus_Request { client_id = 1, request_id = 2 }
        val req = ProtoWriter().uint(1, clientId).bytes(2, requestId).toByteArray()
        val resp = post("PollAuthSessionStatus", req)
        return PollResult(
            refreshToken = resp.string(3),
            accessToken = resp.string(4),
            accountName = resp.string(6),
            newGuardData = resp.string(7),
            hadRemoteInteraction = resp.long(5) == 1L,
        )
    }
}
