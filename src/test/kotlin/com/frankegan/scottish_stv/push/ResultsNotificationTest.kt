package com.frankegan.scottish_stv.push

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.InMemoryPushSubscriptionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.domain.CloseElection
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.frankegan.scottish_stv.model.PushSubscription
import com.frankegan.scottish_stv.plugins.FIREBASE_AUTH
import com.frankegan.scottish_stv.plugins.configureContentNegotiation
import com.frankegan.scottish_stv.plugins.configureRouting
import com.frankegan.scottish_stv.plugins.configureStatusPages
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.install
import io.ktor.server.auth.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import kotlin.test.*

/** Voters and admins can ask to be notified when an election's results are in. */
class ResultsNotificationTest {

    private class Sent(val endpoint: String, val payload: ResultsNotification)

    private val elections = InMemoryElectionsDataSource()
    private val subscriptions = InMemoryPushSubscriptionsDataSource()
    private val sent = mutableListOf<Sent>()
    private val goneEndpoints = mutableSetOf<String>()
    private val sender = PushSender { subscription, payload ->
        sent += Sent(subscription.endpoint, Json.decodeFromString(ResultsNotification.serializer(), String(payload)))
        if (subscription.endpoint in goneEndpoints) PushOutcome.Gone else PushOutcome.Delivered
    }
    private val keys = VapidKeys.generate()

    /** Stands in for Firebase: the bearer token is "uid:display name". */
    private fun ApplicationTestBuilder.app() = application {
        configureContentNegotiation()
        configureStatusPages()
        install(Authentication) {
            provider(FIREBASE_AUTH) {
                authenticate { context ->
                    val token = context.call.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
                    if (token != null) {
                        val (uid, name) = token.split(":", limit = 2)
                        context.principal(FirebaseUser(FirebaseUserId(uid), name))
                    }
                }
            }
        }
        configureRouting(
            "/api/v1", elections, NoOpAuthenticationDataSource,
            pushSubscriptions = subscriptions,
            vapidPublicKey = keys.publicKeyBase64Url,
            closeElection = CloseElection(elections, ResultsNotifier(subscriptions, sender)),
        )
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private suspend fun ApplicationTestBuilder.createElection(admin: String = "admin:Admin"): String {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Club president","candidates":["Ada","Grace"],"numWinners":1}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("id").jsonPrimitive.content
    }

    /** Exactly what Chrome's `PushSubscription.toJSON()` sends, including `expirationTime`. */
    private fun subscriptionJson(endpoint: String): String {
        val keys = WebPushCryptoTest.subscription(endpoint).keys
        return """{"endpoint":"$endpoint","expirationTime":null,"keys":{"p256dh":"${keys.p256dh}","auth":"${keys.auth}"}}"""
    }

    private suspend fun ApplicationTestBuilder.subscribe(electionId: String, endpoint: String, user: String = "voter:Voter") =
        client.post("/api/v1/elections/notifications/subscribe?electionId=$electionId") {
            signedInAs(user)
            contentType(ContentType.Application.Json)
            setBody(subscriptionJson(endpoint))
        }

    private suspend fun ApplicationTestBuilder.status(electionId: String, endpoint: String) =
        client.post("/api/v1/elections/notifications/status?electionId=$electionId") {
            signedInAs("voter:Voter")
            contentType(ContentType.Application.Json)
            setBody("""{"endpoint":"$endpoint"}""")
        }.bodyAsText().let { Json.parseToJsonElement(it).jsonObject.getValue("subscribed").jsonPrimitive.boolean }

    private suspend fun ApplicationTestBuilder.close(electionId: String) =
        client.post("/api/v1/elections/close?electionId=$electionId") { signedInAs("admin:Admin") }

    @Test
    fun `serves the public key browsers subscribe with`() = testApplication {
        app()
        val response = client.get("/api/v1/push/public-key")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(
            keys.publicKeyBase64Url,
            Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("publicKey").jsonPrimitive.content,
        )
    }

    @Test
    fun `everyone who subscribed is notified once when the election closes`() = testApplication {
        app()
        val electionId = createElection()
        val voterPhone = "https://web.push.apple.com/voter-phone"
        val adminLaptop = "https://fcm.googleapis.com/fcm/send/admin-laptop"
        assertEquals(HttpStatusCode.OK, subscribe(electionId, voterPhone).status)
        assertEquals(HttpStatusCode.OK, subscribe(electionId, adminLaptop, user = "admin:Admin").status)
        assertTrue(status(electionId, voterPhone))

        assertEquals(HttpStatusCode.OK, close(electionId).status)

        assertEquals(setOf(voterPhone, adminLaptop), sent.map { it.endpoint }.toSet())
        val notification = sent.first().payload
        assertEquals("Results are in", notification.title)
        assertEquals("Club president has closed. See who won.", notification.body)
        assertEquals("/view-results?electionId=$electionId", notification.url)
        assertEquals("results-$electionId", notification.tag)
        // Subscriptions are used up.
        assertFalse(status(electionId, voterPhone))

        // Closing again (a double tap, or a scheduled close racing the admin) sends nothing more.
        assertEquals(HttpStatusCode.OK, close(electionId).status)
        assertEquals(2, sent.size)
    }

    @Test
    fun `a failed or expired subscription doesn't stop the others or the close`() = testApplication {
        app()
        val electionId = createElection()
        val expired = "https://fcm.googleapis.com/fcm/send/expired"
        val ok = "https://fcm.googleapis.com/fcm/send/ok"
        goneEndpoints += expired
        subscribe(electionId, expired)
        subscribe(electionId, ok)
        assertEquals(HttpStatusCode.OK, close(electionId).status)
        assertEquals(setOf(expired, ok), sent.map { it.endpoint }.toSet())
    }

    @Test
    fun `the close still succeeds when sending throws`() = testApplication {
        val failingCloser = CloseElection(elections, ResultsNotifier(subscriptions, { _, _ -> error("network down") }))
        application {
            configureContentNegotiation()
            configureStatusPages()
            install(Authentication) {
                provider(FIREBASE_AUTH) {
                    authenticate { context -> context.principal(FirebaseUser(FirebaseUserId("admin"), "Admin")) }
                }
            }
            configureRouting("/api/v1", elections, NoOpAuthenticationDataSource, pushSubscriptions = subscriptions, closeElection = failingCloser)
        }
        val electionId = createElection()
        subscribe(electionId, "https://fcm.googleapis.com/fcm/send/x", user = "admin:Admin")
        assertEquals(HttpStatusCode.OK, close(electionId).status)
    }

    @Test
    fun `turning notifications off means no notification`() = testApplication {
        app()
        val electionId = createElection()
        val endpoint = "https://fcm.googleapis.com/fcm/send/changed-my-mind"
        subscribe(electionId, endpoint)
        val response = client.post("/api/v1/elections/notifications/unsubscribe?electionId=$electionId") {
            signedInAs("voter:Voter")
            contentType(ContentType.Application.Json)
            setBody("""{"endpoint":"$endpoint"}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertFalse(status(electionId, endpoint))
        close(electionId)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `can't subscribe to an election that has already closed`() = testApplication {
        app()
        val electionId = createElection()
        close(electionId)
        val response = subscribe(electionId, "https://fcm.googleapis.com/fcm/send/late")
        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("election_closed", Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("error").jsonPrimitive.content)
    }

    @Test
    fun `rejects endpoints that aren't push services`() = testApplication {
        app()
        val electionId = createElection()
        val response = subscribe(electionId, "https://internal.example.com/admin")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("invalid_push_subscription", Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("error").jsonPrimitive.content)
        assertTrue(subscriptions.byElection.isEmpty())
    }

    @Test
    fun `accepts the subscription exactly as Chrome on Android sends it`() = testApplication {
        app()
        val electionId = createElection()
        val response = client.post("/api/v1/elections/notifications/subscribe?electionId=$electionId") {
            signedInAs("voter:Voter")
            contentType(ContentType.Application.Json)
            setBody(
                """{"endpoint":"https://fcm.googleapis.com/fcm/send/dGVzdA:APA91bH-example","expirationTime":null,""" +
                    """"keys":{"p256dh":"BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4","auth":"BTBZMqHH6r4Tts7J_aSIgg"}}"""
            )
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        assertTrue(status(electionId, "https://fcm.googleapis.com/fcm/send/dGVzdA:APA91bH-example"))
    }

    @Test
    fun `accepts the subscription exactly as Safari sends it (Mac, or an iPhone Home Screen app)`() = testApplication {
        app()
        val electionId = createElection()
        val endpoint = "https://web.push.apple.com/QGz3nB1yEJbqk1X_5gJk5VhTn4yQ7f9u0VZ9Jk0YwL2dYw"
        val response = client.post("/api/v1/elections/notifications/subscribe?electionId=$electionId") {
            signedInAs("voter:Voter")
            contentType(ContentType.Application.Json)
            setBody(
                """{"endpoint":"$endpoint","expirationTime":null,""" +
                    """"keys":{"p256dh":"BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4","auth":"BTBZMqHH6r4Tts7J_aSIgg"}}"""
            )
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        close(electionId)
        assertEquals(listOf(endpoint), sent.map { it.endpoint })
    }

    @Test
    fun `a body that isn't a subscription is a 400, not a 500`() = testApplication {
        app()
        val electionId = createElection()
        val response = client.post("/api/v1/elections/notifications/subscribe?electionId=$electionId") {
            signedInAs("voter:Voter")
            contentType(ContentType.Application.Json)
            setBody("""{"endpoint":"https://fcm.googleapis.com/fcm/send/x"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status, response.bodyAsText())
    }

    @Test
    fun `subscribing needs a signed-in user`() = testApplication {
        app()
        val electionId = createElection()
        val response = client.post("/api/v1/elections/notifications/subscribe?electionId=$electionId") {
            contentType(ContentType.Application.Json)
            setBody(subscriptionJson("https://fcm.googleapis.com/fcm/send/anon"))
        }
        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `subscribing to a missing election is a 404`() = testApplication {
        app()
        val response = subscribe("6f1c1a51-1111-4a4a-9a9a-123456789abc", "https://fcm.googleapis.com/fcm/send/x")
        assertEquals(HttpStatusCode.NotFound, response.status)
    }
}
