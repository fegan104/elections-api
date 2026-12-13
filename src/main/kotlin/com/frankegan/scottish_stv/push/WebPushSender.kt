package com.frankegan.scottish_stv.push

import com.frankegan.scottish_stv.model.PushSubscription
import kotlinx.coroutines.future.await
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import io.ktor.util.logging.*
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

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
 *
 * Follows Apple's requirements, which are the strictest ("Sending web push notifications in web apps
 * and browsers"): TTL and Urgency headers, aes128gcm, a VAPID JWT whose `sub` is a URL or mailto:,
 * whose `aud` is the push service's origin and that expires within a day, reused for an hour
 * rather than signed per request, and a payload of at most 4 KB.
 */
class HttpPushSender(
    private val keys: VapidKeys,
    private val subject: String,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
    private val log: Logger? = null,
    private val clock: Clock = Clock.systemUTC(),
) : PushSender {
    init {
        // Apple rejects a JWT whose subject isn't a URL or mailto: (BadJwtToken).
        require(subject.startsWith("mailto:") || subject.startsWith("https://")) {
            "push.subject (PUSH_SUBJECT) must be a mailto: or https: URL, not \"$subject\""
        }
    }

    private class CachedJwt(val header: String, val signedAt: Instant)

    /** The Authorization header per push service origin. Apple asks for at most one new JWT an hour. */
    private val jwts = ConcurrentHashMap<String, CachedJwt>()

    internal fun authorizationFor(endpoint: String): String {
        val now = clock.instant()
        return jwts.compute(pushServiceOrigin(endpoint)) { _, cached ->
            if (cached != null && cached.signedAt.plus(JWT_REUSE) > now) cached
            else CachedJwt(vapidAuthorization(endpoint, keys, subject, now), now)
        }!!.header
    }

    override suspend fun send(subscription: PushSubscription, payload: ByteArray): PushOutcome {
        val body = encryptPushMessage(
            plaintext = payload,
            uaPublic = decodeBase64Url(subscription.keys.p256dh),
            authSecret = decodeBase64Url(subscription.keys.auth),
        )
        val request = HttpRequest.newBuilder(URI(subscription.endpoint))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", authorizationFor(subscription.endpoint))
            .header("Content-Encoding", "aes128gcm")
            .header("Content-Type", "application/octet-stream")
            // Results stay interesting for a while: keep trying a phone that's off for up to a week.
            .header("TTL", "604800")
            .header("Urgency", "normal")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()
        val response = client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
        val status = response.statusCode()
        val host = URI(subscription.endpoint).host
        val outcome = when {
            status in 200..299 -> PushOutcome.Delivered
            status == 410 -> PushOutcome.Gone
            // Apple uses 404 for a bad request path; Google and Mozilla for an expired subscription.
            status == 404 && !host.endsWith("push.apple.com") -> PushOutcome.Gone
            else -> PushOutcome.Failed
        }
        if (outcome == PushOutcome.Failed) {
            // Apple, Google and Mozilla explain failures in the body, e.g. {"reason":"BadJwtToken"}.
            log?.warn("Push to $host failed with HTTP $status: ${response.body().take(300)}")
        }
        return outcome
    }

    private companion object {
        val JWT_REUSE: Duration = Duration.ofHours(1)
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
