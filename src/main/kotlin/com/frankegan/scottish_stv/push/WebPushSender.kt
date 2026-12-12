package com.frankegan.scottish_stv.push

import com.frankegan.scottish_stv.model.PushSubscription
import kotlinx.coroutines.future.await
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** What a push service said about one notification. */
enum class PushOutcome {
    Delivered,

    /** The subscription has expired or been revoked (404 or 410). It will never work again. */
    Gone,

    /** Anything else: a rate limit, an outage, a bad request. */
    Failed,
}

fun interface PushSender {
    suspend fun send(subscription: PushSubscription, payload: ByteArray): PushOutcome
}

/**
 * Sends Web Push notifications straight to the browser's push service (Google's for Chrome and
 * Android, Apple's for Safari and iOS home-screen apps, Mozilla's for Firefox, Microsoft's for Edge).
 */
class HttpPushSender(
    private val keys: VapidKeys,
    private val subject: String,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
) : PushSender {
    override suspend fun send(subscription: PushSubscription, payload: ByteArray): PushOutcome {
        val body = encryptPushMessage(
            plaintext = payload,
            uaPublic = decodeBase64Url(subscription.keys.p256dh),
            authSecret = decodeBase64Url(subscription.keys.auth),
        )
        val request = HttpRequest.newBuilder(URI(subscription.endpoint))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", vapidAuthorization(subscription.endpoint, keys, subject))
            .header("Content-Encoding", "aes128gcm")
            .header("Content-Type", "application/octet-stream")
            // Results stay interesting for a while: keep trying a phone that's off for up to a week.
            .header("TTL", "604800")
            .header("Urgency", "normal")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()
        val status = client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).await().statusCode()
        return when (status) {
            in 200..299 -> PushOutcome.Delivered
            404, 410 -> PushOutcome.Gone
            else -> PushOutcome.Failed
        }
    }
}

/**
 * Push services the server will send to. A subscription's endpoint comes from the browser, so
 * without this list anyone could make the server POST to any URL they like.
 */
private val PUSH_SERVICE_HOSTS = listOf(
    Regex("""fcm\.googleapis\.com"""), // Chrome, Android, most Chromium browsers
    Regex("""android\.googleapis\.com"""),
    Regex("""([a-z0-9-]+\.)*push\.services\.mozilla\.com"""), // Firefox
    Regex("""([a-z0-9-]+\.)*push\.apple\.com"""), // Safari, iOS and iPadOS home-screen apps
    Regex("""[a-z0-9-]+\.notify\.windows\.com"""), // Edge
)

/** Null if [subscription] looks usable, otherwise why not. */
internal fun pushSubscriptionProblem(subscription: PushSubscription): String? {
    val uri = runCatching { URI(subscription.endpoint) }.getOrNull()
        ?: return "The notification endpoint isn't a valid URL."
    if (uri.scheme != "https" || uri.host == null || uri.port != -1 && uri.port != 443) {
        return "The notification endpoint must be an https URL."
    }
    if (PUSH_SERVICE_HOSTS.none { it.matches(uri.host.lowercase()) }) {
        return "Notifications from this browser's push service aren't supported."
    }
    val p256dh = runCatching { decodeBase64Url(subscription.keys.p256dh) }.getOrNull()
    if (p256dh == null || runCatching { publicKeyFromUncompressed(p256dh) }.isFailure) {
        return "The subscription's p256dh key isn't a valid P-256 public key."
    }
    val auth = runCatching { decodeBase64Url(subscription.keys.auth) }.getOrNull()
    if (auth == null || auth.size != 16) return "The subscription's auth secret must be 16 bytes."
    return null
}
