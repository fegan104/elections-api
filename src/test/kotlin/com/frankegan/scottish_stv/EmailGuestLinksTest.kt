package com.frankegan.scottish_stv

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.domain.EmailGuestLinks
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.plugins.*
import com.frankegan.scottish_stv.sqldelight.Database
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.install
import io.ktor.server.auth.*
import io.ktor.server.testing.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.h2.jdbcx.JdbcDataSource
import org.junit.jupiter.api.BeforeAll
import kotlin.test.*

/** Emailing guest links to a list of addresses. */
class EmailGuestLinksTest {

    companion object {
        private lateinit var database: Database

        @BeforeAll
        @JvmStatic
        fun begin() {
            val driver = JdbcDataSource().apply {
                setURL("jdbc:h2:mem:email-guest-links;DB_CLOSE_DELAY=-1")
                user = "root"
                password = ""
            }.asJdbcDriver()
            driver.execute(null, "CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP;", 0)
            Database.Schema.create(driver)
            addMissingColumns(driver)
            database = Database(driver)
        }
    }

    /** Records emails instead of sending them. Emails to addresses containing "bounce" fail. */
    private class FakeEmailSender : EmailSender {
        val sent = mutableListOf<OutgoingEmail>()
        override suspend fun send(emails: List<OutgoingEmail>): List<Boolean> = emails.map { email ->
            val ok = "bounce" !in email.to
            if (ok) sent += email
            ok
        }
    }

    private fun ApplicationTestBuilder.app(sender: EmailSender?) = application {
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
        val dataSource = SqlDelightElectionsDataSource(database)
        configureRouting(
            "/api/v1", dataSource, NoOpAuthenticationDataSource,
            emailGuestLinks = EmailGuestLinks(dataSource, sender, webUrl = "https://vote.example"),
        )
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private suspend fun HttpResponse.json(): JsonElement = Json.parseToJsonElement(bodyAsText())

    private suspend fun ApplicationTestBuilder.createElection(admin: String): String {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Club <board>","candidates":["Tacos","Pizza"],"numWinners":1}""")
        }
        return response.json().jsonObject.getValue("id").jsonPrimitive.content
    }

    @Test
    fun `invitees get their own link by email, and failed ones can be sent again`() = testApplication {
        val sender = FakeEmailSender()
        app(sender)
        val electionId = createElection("admin-e1:Admin")

        val created = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs("admin-e1:Admin")
            contentType(ContentType.Application.Json)
            setBody("""{"invitees":[{"email":"ada@example.com","name":"Ada"},{"email":"bounce@example.com"}],"labels":["Walk-in"]}""")
        }
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        val guests = created.json().jsonArray.map { it.jsonObject }
        assertEquals(listOf("Walk-in", "Ada", "Guest 3"), guests.map { it.getValue("label").jsonPrimitive.content })
        assertEquals(listOf(false, true, false), guests.map { it.getValue("emailed").jsonPrimitive.boolean })

        val email = sender.sent.single()
        assertEquals("ada@example.com", email.to)
        val adaCode = guests[1].getValue("code").jsonPrimitive.content
        val link = "https://vote.example/vote?electionId=$electionId&code=$adaCode"
        assertTrue(link in email.text)
        assertTrue("Club &lt;board&gt;" in email.html, "names are escaped in HTML")
        assertTrue("Hi Ada" in email.text)

        // The list remembers who was emailed; emails stay visible to the administrator only.
        val list = client.get("/api/v1/elections/guest-voters?electionId=$electionId") { signedInAs("admin-e1:Admin") }.json().jsonArray
        assertEquals(listOf(false, true, false), list.map { it.jsonObject.getValue("emailed").jsonPrimitive.boolean })
        val guestView = client.get("/api/v1/elections/guest-voter?electionId=$electionId&code=$adaCode").bodyAsText()
        assertFalse("ada@example.com" in guestView)

        // Send the bounced one again once the address is fixed… here the fake keeps failing it.
        val bouncedId = guests[2].getValue("id").jsonPrimitive.content
        val retry = client.post("/api/v1/elections/guest-voters/$bouncedId/email?electionId=$electionId") { signedInAs("admin-e1:Admin") }
        assertEquals(HttpStatusCode.OK, retry.status, retry.bodyAsText())
        assertEquals(false, retry.json().jsonObject.getValue("emailed").jsonPrimitive.boolean)

        val adaId = guests[1].getValue("id").jsonPrimitive.content
        val again = client.post("/api/v1/elections/guest-voters/$adaId/email?electionId=$electionId") { signedInAs("admin-e1:Admin") }
        assertEquals(true, again.json().jsonObject.getValue("emailed").jsonPrimitive.boolean)
        assertEquals(2, sender.sent.size)

        val noEmail = client.post("/api/v1/elections/guest-voters/${guests[0].getValue("id").jsonPrimitive.content}/email?electionId=$electionId") {
            signedInAs("admin-e1:Admin")
        }
        assertEquals(HttpStatusCode.BadRequest, noEmail.status)

        val notAdmin = client.post("/api/v1/elections/guest-voters/$adaId/email?electionId=$electionId") { signedInAs("someone:X") }
        assertEquals(HttpStatusCode.Forbidden, notAdmin.status)
    }

    @Test
    fun `without an email service, invitations are refused and nothing is created`() = testApplication {
        app(sender = null)
        val electionId = createElection("admin-e2:Admin")
        val response = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs("admin-e2:Admin")
            contentType(ContentType.Application.Json)
            setBody("""{"invitees":[{"email":"ada@example.com"}]}""")
        }
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("email_not_configured", response.json().jsonObject.getValue("error").jsonPrimitive.content)
        val list = client.get("/api/v1/elections/guest-voters?electionId=$electionId") { signedInAs("admin-e2:Admin") }.json().jsonArray
        assertEquals(0, list.size)

        // Plain links still work without email.
        val links = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs("admin-e2:Admin")
            contentType(ContentType.Application.Json)
            setBody("""{"count":1}""")
        }
        assertEquals(HttpStatusCode.Created, links.status)
    }

    @Test
    fun `Resend gets one batch request per 100 emails, and a refused batch counts as not sent`() = runTest {
        val requests = mutableListOf<Pair<String, String>>()
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            requests += request.headers[HttpHeaders.Authorization].orEmpty() to (request.body as io.ktor.http.content.TextContent).text
            if (calls == 2) respond("""{"name":"daily_quota_exceeded"}""", HttpStatusCode.TooManyRequests)
            else respond("""{"data":[]}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val sender = ResendEmailSender("re_test", from = "Elections <e@example.com>", client = io.ktor.client.HttpClient(engine))
        val emails = List(150) { OutgoingEmail("v$it@example.com", "Vote", "text", "<p>html</p>") }

        val results = sender.send(emails)

        assertEquals(List(100) { true } + List(50) { false }, results)
        assertEquals(2, requests.size)
        assertEquals("Bearer re_test", requests[0].first)
        val firstBatch = Json.parseToJsonElement(requests[0].second).jsonArray
        assertEquals(100, firstBatch.size)
        assertEquals("Elections <e@example.com>", firstBatch[0].jsonObject.getValue("from").jsonPrimitive.content)
        assertEquals("v0@example.com", firstBatch[0].jsonObject.getValue("to").jsonArray.single().jsonPrimitive.content)
    }
}
