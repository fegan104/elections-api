package com.frankegan.scottish_stv.push

import com.frankegan.scottish_stv.model.PushSubscription
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.*

/**
 * Sends real requests to a local stand-in for a push service and checks them against Apple's
 * requirements ("Sending web push notifications in web apps and browsers"), which are the strictest
 * of the push services.
 */
class HttpPushSenderTest {
    private class Received(val headers: Map<String, String>, val body: ByteArray)

    private val received = mutableListOf<Received>()
    private var nextStatus = 201
    private var nextBody = ""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            received += Received(
                exchange.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.first() },
                exchange.requestBody.readAllBytes(),
            )
            val bytes = nextBody.toByteArray()
            exchange.sendResponseHeaders(nextStatus, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        start()
    }
    private val endpoint = "http://127.0.0.1:${server.address.port}/QGz3nB1yEJbqk1X_5gJk5VhTn4yQ7f9u0VZ9Jk0YwL2dYw"

    /** The browser's side: its key pair and auth secret, as Safari would create them. */
    private val browserKeys: KeyPair = generateP256KeyPair()
    private val authSecret = ByteArray(16) { it.toByte() }
    private val subscription = PushSubscription(
        endpoint,
        PushSubscription.Keys(
            p256dh = base64Url.encodeToString((browserKeys.public as ECPublicKey).toUncompressed()),
            auth = base64Url.encodeToString(authSecret),
        ),
    )
    private val vapid = VapidKeys.generate()
    private var now = Instant.parse("2026-12-12T12:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = now
    }
    private val sender = HttpPushSender(vapid, "https://elections.frankegan.com", clock = clock)

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `sends the headers Apple requires`() = runBlocking {
        assertEquals(PushOutcome.Delivered, sender.send(subscription, """{"title":"Results are in"}""".toByteArray()))
        val headers = received.single().headers
        assertEquals("aes128gcm", headers["content-encoding"])
        assertTrue(headers.getValue("ttl").toLong() in 1..30L * 24 * 3600, "TTL must be positive and at most 30 days")
        assertTrue(headers.getValue("urgency") in setOf("very-low", "low", "normal", "high"))
        assertNull(headers["topic"]) // optional; if ever added it must be <= 32 base64url characters
    }

    @Test
    fun `the VAPID JWT passes Apple's checks`() = runBlocking {
        sender.send(subscription, "{}".toByteArray())
        val authorization = received.single().headers.getValue("authorization")
        val (jwt, k) = Regex("""vapid t=([^,]+), k=(.+)""").matchEntire(authorization)!!.destructured
        // The public key must match the one the browser subscribed with (else VapidPkHashMismatch).
        assertEquals(vapid.publicKeyBase64Url, k)
        val (header, claims) = jwt.split(".").map { String(decodeBase64Url(it)) }
        val headerJson = Json.parseToJsonElement(header).jsonObject
        assertEquals("ES256", headerJson.getValue("alg").jsonPrimitive.content)
        val claimsJson = Json.parseToJsonElement(claims).jsonObject
        // aud: the push service's origin, no path.
        assertEquals("http://127.0.0.1:${server.address.port}", claimsJson.getValue("aud").jsonPrimitive.content)
        // sub: a URL or mailto:.
        assertTrue(claimsJson.getValue("sub").jsonPrimitive.content.matches(Regex("""(https://|mailto:).+""")))
        // exp: no more than a day ahead.
        val exp = Instant.ofEpochSecond(claimsJson.getValue("exp").jsonPrimitive.content.toLong())
        assertTrue(exp > now && exp <= now.plus(Duration.ofDays(1)))
    }

    @Test
    fun `reuses the JWT for an hour instead of signing one per request`() = runBlocking {
        sender.send(subscription, "{}".toByteArray())
        now = now.plus(Duration.ofMinutes(59))
        sender.send(subscription, "{}".toByteArray())
        now = now.plus(Duration.ofMinutes(2))
        sender.send(subscription, "{}".toByteArray())
        val tokens = received.map { it.headers.getValue("authorization") }
        assertEquals(tokens[0], tokens[1])
        assertNotEquals(tokens[1], tokens[2])
    }

    @Test
    fun `the browser can decrypt what it receives`() = runBlocking {
        val payload = Json.encodeToString(
            ResultsNotification.serializer(),
            ResultsNotification("Results are in", "Club president has closed. See who won.", "/view-results?electionId=x", "results-x"),
        ).toByteArray()
        sender.send(subscription, payload)
        val body = received.single().body
        assertContentEquals(payload, decryptAsBrowser(body))
        assertTrue(body.size <= 4096, "Apple's payload limit is 4 KB")
    }

    @Test
    fun `a very long election name still fits Apple's 4 KB limit`() {
        val election = com.frankegan.scottish_stv.model.Election(name = "x".repeat(10_000), administrators = emptySet(), candidates = emptySet())
        val payload = Json.encodeToString(ResultsNotification.serializer(), resultsNotificationFor(election)).toByteArray()
        assertTrue(payload.size < 1024)
        assertTrue(encryptPushMessage(payload, (browserKeys.public as ECPublicKey).toUncompressed(), authSecret).size <= 4096)
    }

    @Test
    fun `410 means the subscription is gone and Apple's other errors are failures`() = runBlocking {
        nextStatus = 410; nextBody = """{"reason":"Unregistered"}"""
        assertEquals(PushOutcome.Gone, sender.send(subscription, "{}".toByteArray()))
        nextStatus = 403; nextBody = """{"reason":"BadJwtToken"}"""
        assertEquals(PushOutcome.Failed, sender.send(subscription, "{}".toByteArray()))
        nextStatus = 413; nextBody = """{"reason":"PayloadTooLarge"}"""
        assertEquals(PushOutcome.Failed, sender.send(subscription, "{}".toByteArray()))
        nextStatus = 429; nextBody = """{"reason":"TooManyRequests"}"""
        assertEquals(PushOutcome.Failed, sender.send(subscription, "{}".toByteArray()))
    }

    @Test
    fun `refuses a subject Apple would reject`() {
        assertFailsWith<IllegalArgumentException> { HttpPushSender(vapid, "elections.frankegan.com") }
        assertFailsWith<IllegalArgumentException> { HttpPushSender(vapid, "admin@example.com") }
        HttpPushSender(vapid, "mailto:admin@example.com")
    }

    @Test
    fun `JWT audience for Apple's push service is its origin`() {
        assertEquals("https://web.push.apple.com", pushServiceOrigin("https://web.push.apple.com/QGz3nB1yEJbqk1X_5gJk5VhTn4yQ7f9u0VZ9Jk0YwL2dYw"))
        assertEquals("https://fcm.googleapis.com", pushServiceOrigin("https://fcm.googleapis.com:443/fcm/send/abc"))
    }

    /** RFC 8291 decryption, as the browser does it with its private key and auth secret. */
    private fun decryptAsBrowser(message: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(message)
        val salt = ByteArray(16).also { buffer.get(it) }
        buffer.int // record size
        val senderPublic = ByteArray(buffer.get().toInt()).also { buffer.get(it) }
        val ciphertext = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val uaPublic = (browserKeys.public as ECPublicKey).toUncompressed()
        val secret = KeyAgreement.getInstance("ECDH").run {
            init(browserKeys.private as ECPrivateKey)
            doPhase(publicKeyFromUncompressed(senderPublic), true)
            generateSecret()
        }
        fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        fun hkdf(salt: ByteArray, ikm: ByteArray, info: ByteArray, length: Int) = hmac(hmac(salt, ikm), info + byteArrayOf(1)).copyOf(length)
        val ikm = hkdf(authSecret, secret, "WebPush: info".toByteArray() + byteArrayOf(0) + uaPublic + senderPublic, 32)
        val key = hkdf(salt, ikm, "Content-Encoding: aes128gcm".toByteArray() + byteArrayOf(0), 16)
        val nonce = hkdf(salt, ikm, "Content-Encoding: nonce".toByteArray() + byteArrayOf(0), 12)
        val padded = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            doFinal(ciphertext)
        }
        assertEquals(2, padded.last().toInt(), "last record delimiter")
        return padded.copyOf(padded.size - 1)
    }
}
