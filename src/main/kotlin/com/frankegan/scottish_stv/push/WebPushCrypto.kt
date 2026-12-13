package com.frankegan.scottish_stv.push

import java.math.BigInteger
import java.net.URI
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/*
 * Standard Web Push (no third-party service or library), built on the JDK's own crypto:
 * - RFC 8291 message encryption, so only the subscribed browser can read a notification.
 * - RFC 8292 VAPID, so push services know the notification comes from this server.
 * Both use P-256 keys, which browsers and push services exchange as base64url bytes.
 */

internal val base64Url: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

/** Decodes base64url with or without padding (browsers send it without). */
internal fun decodeBase64Url(value: String): ByteArray = Base64.getUrlDecoder().decode(value.trimEnd('='))

private val p256: ECParameterSpec by lazy {
    AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
        .getParameterSpec(ECParameterSpec::class.java)
}

internal fun generateP256KeyPair(): KeyPair =
    KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

/** The 65-byte uncompressed point (0x04 || X || Y) that Web Push uses for public keys. */
internal fun ECPublicKey.toUncompressed(): ByteArray =
    byteArrayOf(0x04) + w.affineX.toFixedBytes(32) + w.affineY.toFixedBytes(32)

internal fun ECPrivateKey.toRawBytes(): ByteArray = s.toFixedBytes(32)

internal fun publicKeyFromUncompressed(bytes: ByteArray): ECPublicKey {
    require(bytes.size == 65 && bytes[0] == 0x04.toByte()) { "Not an uncompressed P-256 public key" }
    val point = ECPoint(BigInteger(1, bytes.copyOfRange(1, 33)), BigInteger(1, bytes.copyOfRange(33, 65)))
    return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, p256)) as ECPublicKey
}

internal fun privateKeyFromRaw(bytes: ByteArray): ECPrivateKey =
    KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, bytes), p256)) as ECPrivateKey

private fun BigInteger.toFixedBytes(size: Int): ByteArray {
    val bytes = toByteArray()
    return when {
        bytes.size == size -> bytes
        bytes.size > size -> bytes.copyOfRange(bytes.size - size, bytes.size) // drop the sign byte
        else -> ByteArray(size - bytes.size) + bytes
    }
}

/** The server's VAPID key pair. Push services check every notification against [publicKey]. */
class VapidKeys(val publicKey: ECPublicKey, val privateKey: ECPrivateKey) {
    /** What browsers pass to `pushManager.subscribe` as `applicationServerKey`. */
    val publicKeyBase64Url: String get() = base64Url.encodeToString(publicKey.toUncompressed())
    val privateKeyBase64Url: String get() = base64Url.encodeToString(privateKey.toRawBytes())

    companion object {
        fun generate(): VapidKeys = generateP256KeyPair().let {
            VapidKeys(it.public as ECPublicKey, it.private as ECPrivateKey)
        }

        fun fromBase64Url(publicKey: String, privateKey: String) = VapidKeys(
            publicKeyFromUncompressed(decodeBase64Url(publicKey)),
            privateKeyFromRaw(decodeBase64Url(privateKey)),
        )
    }
}

/** The push service's origin, which is the VAPID JWT's audience (no path, no default port). */
internal fun pushServiceOrigin(endpoint: String): String = URI(endpoint).let { uri ->
    if (uri.port == -1 || uri.port == 443 && uri.scheme == "https") "${uri.scheme}://${uri.host}" else "${uri.scheme}://${uri.host}:${uri.port}"
}

/**
 * The `Authorization` header for a push to [endpoint] (RFC 8292): a short-lived ES256 JWT for the
 * push service's origin, signed with the server's VAPID key, plus the public key to check it with.
 * [subject] is how a push service can contact the sender: a `mailto:` or `https:` URL.
 */
internal fun vapidAuthorization(endpoint: String, keys: VapidKeys, subject: String, now: Instant = Instant.now()): String {
    val audience = pushServiceOrigin(endpoint)
    val header = """{"typ":"JWT","alg":"ES256"}"""
    // At most 24 hours ahead, per the spec. Twelve leaves room for clock skew.
    val claims = """{"aud":${jsonString(audience)},"exp":${now.epochSecond + 12 * 60 * 60},"sub":${jsonString(subject)}}"""
    val signingInput = "${base64Url.encodeToString(header.toByteArray())}.${base64Url.encodeToString(claims.toByteArray())}"
    // JWTs want the raw 64-byte r || s signature, not the JDK's default DER encoding.
    val signature = Signature.getInstance("SHA256withECDSAinP1363Format").run {
        initSign(keys.privateKey)
        update(signingInput.toByteArray())
        sign()
    }
    return "vapid t=$signingInput.${base64Url.encodeToString(signature)}, k=${keys.publicKeyBase64Url}"
}

private fun jsonString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/** One record is plenty: notifications are small, and the record size must exceed the content. */
private const val RECORD_SIZE = 4096

/**
 * Encrypts [plaintext] for a browser's push subscription (RFC 8291, `aes128gcm` content coding).
 * [uaPublic] and [authSecret] are the subscription's `p256dh` and `auth` keys. The sender key pair
 * and salt are fresh for every message; tests pass fixed ones to check against the RFC's example.
 */
internal fun encryptPushMessage(
    plaintext: ByteArray,
    uaPublic: ByteArray,
    authSecret: ByteArray,
    senderKeys: KeyPair = generateP256KeyPair(),
    salt: ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) },
): ByteArray {
    require(plaintext.size + 17 <= RECORD_SIZE) { "Push message is too long" }
    val asPublic = (senderKeys.public as ECPublicKey).toUncompressed()
    val ecdhSecret = KeyAgreement.getInstance("ECDH").run {
        init(senderKeys.private)
        doPhase(publicKeyFromUncompressed(uaPublic), true)
        generateSecret()
    }
    // Mix the browser's auth secret into the shared secret, then derive the content key and nonce.
    val keyInfo = "WebPush: info".toByteArray() + byteArrayOf(0) + uaPublic + asPublic
    val ikm = hkdf(salt = authSecret, ikm = ecdhSecret, info = keyInfo, length = 32)
    val contentKey = hkdf(salt, ikm, "Content-Encoding: aes128gcm".toByteArray() + byteArrayOf(0), 16)
    val nonce = hkdf(salt, ikm, "Content-Encoding: nonce".toByteArray() + byteArrayOf(0), 12)

    val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(contentKey, "AES"), GCMParameterSpec(128, nonce))
        doFinal(plaintext + byteArrayOf(2)) // 0x02 marks the last (and only) record
    }
    // Header: salt, record size, then the sender's public key as the key id.
    return ByteBuffer.allocate(16 + 4 + 1 + asPublic.size + ciphertext.size)
        .put(salt).putInt(RECORD_SIZE).put(asPublic.size.toByte()).put(asPublic).put(ciphertext)
        .array()
}

/** HKDF-SHA-256 (RFC 5869) for outputs of at most 32 bytes, which is all Web Push needs. */
private fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
    val prk = hmacSha256(salt, ikm)
    return hmacSha256(prk, info + byteArrayOf(1)).copyOf(length)
}

private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
