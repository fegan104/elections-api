package com.frankegan.scottish_stv.push

import com.frankegan.scottish_stv.model.PushSubscription
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.KeyPair
import java.security.Signature
import java.time.Instant
import kotlin.test.*

class WebPushCryptoTest {

    /** The worked example in RFC 8291, Appendix A. */
    @Test
    fun `encrypts the RFC 8291 example exactly`() {
        val senderKeys = KeyPair(
            publicKeyFromUncompressed(decodeBase64Url("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")),
            privateKeyFromRaw(decodeBase64Url("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")),
        )
        val encrypted = encryptPushMessage(
            plaintext = "When I grow up, I want to be a watermelon".toByteArray(),
            uaPublic = decodeBase64Url("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"),
            authSecret = decodeBase64Url("BTBZMqHH6r4Tts7J_aSIgg"),
            senderKeys = senderKeys,
            salt = decodeBase64Url("DGv6ra1nlYgDCS1FRnbzlw"),
        )
        assertEquals(
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
            base64Url.encodeToString(encrypted),
        )
    }

    @Test
    fun `VAPID header is a JWT for the push service's origin, signed by the server key`() {
        val keys = VapidKeys.generate()
        val now = Instant.parse("2026-12-12T00:00:00Z")
        val header = vapidAuthorization("https://fcm.googleapis.com/fcm/send/abc:def", keys, "https://elections.frankegan.com", now)

        val match = Regex("""vapid t=([^,]+), k=(.+)""").matchEntire(header)
        assertNotNull(match)
        val (jwt, k) = match.destructured
        assertEquals(keys.publicKeyBase64Url, k)
        val (head, claims, signature) = jwt.split(".")
        val claimsJson = Json.parseToJsonElement(String(decodeBase64Url(claims))).jsonObject
        assertEquals("https://fcm.googleapis.com", claimsJson.getValue("aud").jsonPrimitive.content)
        assertEquals("https://elections.frankegan.com", claimsJson.getValue("sub").jsonPrimitive.content)
        assertEquals(now.epochSecond + 12 * 3600, claimsJson.getValue("exp").jsonPrimitive.content.toLong())
        assertEquals(64, decodeBase64Url(signature).size)
        val verified = Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initVerify(publicKeyFromUncompressed(decodeBase64Url(k)))
            update("$head.$claims".toByteArray())
            verify(decodeBase64Url(signature))
        }
        assertTrue(verified)
    }

    @Test
    fun `VAPID keys survive being stored as base64url`() {
        val keys = VapidKeys.generate()
        val restored = VapidKeys.fromBase64Url(keys.publicKeyBase64Url, keys.privateKeyBase64Url)
        assertEquals(keys.publicKeyBase64Url, restored.publicKeyBase64Url)
        assertEquals(keys.privateKeyBase64Url, restored.privateKeyBase64Url)
        assertEquals(87, keys.publicKeyBase64Url.length) // 65 bytes
    }

    @Test
    fun `accepts subscriptions from the browsers' push services`() {
        for (endpoint in listOf(
            "https://fcm.googleapis.com/fcm/send/abc",
            "https://updates.push.services.mozilla.com/wpush/v2/abc",
            "https://web.push.apple.com/QGabc",
            "https://wns2-par02p.notify.windows.com/w/?token=abc",
        )) {
            assertNull(pushSubscriptionProblem(subscription(endpoint)), endpoint)
        }
    }

    @Test
    fun `rejects endpoints that aren't a known push service`() {
        for (endpoint in listOf(
            "http://fcm.googleapis.com/fcm/send/abc",
            "https://evil.example.com/fcm.googleapis.com",
            "https://fcm.googleapis.com.evil.example.com/abc",
            "https://fcm.googleapis.com:8443/abc",
            "https://169.254.169.254/computeMetadata",
            "not a url",
        )) {
            assertNotNull(pushSubscriptionProblem(subscription(endpoint)), endpoint)
        }
    }

    @Test
    fun `rejects malformed keys`() {
        val good = subscription("https://fcm.googleapis.com/fcm/send/abc")
        assertNotNull(pushSubscriptionProblem(good.copy(keys = good.keys.copy(p256dh = "AAAA"))))
        assertNotNull(pushSubscriptionProblem(good.copy(keys = good.keys.copy(auth = "AAAA"))))
        assertNotNull(pushSubscriptionProblem(good.copy(keys = good.keys.copy(auth = "!!!"))))
    }

    companion object {
        fun subscription(endpoint: String) = PushSubscription(
            endpoint,
            PushSubscription.Keys(p256dh = VapidKeys.generate().publicKeyBase64Url, auth = "BTBZMqHH6r4Tts7J_aSIgg"),
        )
    }
}
