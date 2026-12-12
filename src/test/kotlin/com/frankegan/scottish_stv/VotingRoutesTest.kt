package com.frankegan.scottish_stv

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.data.SqlDelightElectionsDataSource
import com.frankegan.scottish_stv.domain.InvalidRequest
import com.frankegan.scottish_stv.model.CreateGuestVotersRequest
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.frankegan.scottish_stv.plugins.*
import com.frankegan.scottish_stv.sqldelight.Database
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.install
import io.ktor.server.auth.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.*
import org.h2.jdbcx.JdbcDataSource
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.assertThrows
import kotlin.test.*

/** Changing a ballot and voting through guest links, through the HTTP API against an in-memory database. */
class VotingRoutesTest {

    companion object {
        private lateinit var database: Database

        @BeforeAll
        @JvmStatic
        fun begin() {
            val driver = JdbcDataSource().apply {
                setURL("jdbc:h2:mem:voting-routes;DB_CLOSE_DELAY=-1")
                user = "root"
                password = ""
            }.asJdbcDriver()
            driver.execute(null, "CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP;", 0)
            Database.Schema.create(driver)
            addMissingColumns(driver)
            database = Database(driver)
        }
    }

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
        configureRouting("/api/v1", SqlDelightElectionsDataSource(database), NoOpAuthenticationDataSource)
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private suspend fun HttpResponse.json(): JsonElement = Json.parseToJsonElement(bodyAsText())

    private val JsonElement.obj get() = jsonObject

    /** Creates an election as [admin] and returns its id and candidate ids by name. */
    private suspend fun ApplicationTestBuilder.createElection(admin: String): Pair<String, Map<String, String>> {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Lunch","candidates":["Tacos","Pizza","Sushi"],"numWinners":1}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val election = response.json().obj
        val candidates = election.getValue("candidates").jsonArray.associate {
            it.obj.getValue("name").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.content
        }
        return election.getValue("id").jsonPrimitive.content to candidates
    }

    private fun ballot(vararg candidateIds: String) =
        candidateIds.mapIndexed { index, id -> """{"candidateId":"$id","rank":${index + 1}}""" }.joinToString(",", "[", "]")

    @Test
    fun `a signed-in voter sees their ballot and can change it`() = testApplication {
        app()
        val (electionId, ids) = createElection("admin-1:Admin")

        val before = client.get("/api/v1/elections/ballot?electionId=$electionId") { signedInAs("voter-1:Vera") }
        assertEquals(HttpStatusCode.OK, before.status, before.bodyAsText())
        assertEquals(false, before.json().obj.getValue("hasVoted").jsonPrimitive.boolean)

        for (choice in listOf(ballot(ids.getValue("Tacos")), ballot(ids.getValue("Sushi"), ids.getValue("Pizza")))) {
            val vote = client.post("/api/v1/elections/vote?electionId=$electionId") {
                signedInAs("voter-1:Vera")
                contentType(ContentType.Application.Json)
                setBody(choice)
            }
            assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())
        }

        val after = client.get("/api/v1/elections/ballot?electionId=$electionId") { signedInAs("voter-1:Vera") }.json().obj
        assertEquals(true, after.getValue("hasVoted").jsonPrimitive.boolean)
        assertEquals(true, after.getValue("canChange").jsonPrimitive.boolean)
        assertEquals(
            listOf(ids.getValue("Sushi"), ids.getValue("Pizza")),
            after.getValue("rankings").jsonArray.map { it.obj.getValue("candidateId").jsonPrimitive.content },
        )
        val election = client.get("/api/v1/elections/$electionId").json().obj
        assertEquals(1, election.getValue("voters").jsonArray.size)

        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/v1/elections/ballot?electionId=$electionId").status,
        )
    }

    @Test
    fun `an administrator makes guest links and a guest votes and changes their vote without an account`() = testApplication {
        app()
        val (electionId, ids) = createElection("admin-2:Admin")

        val notAdmin = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs("someone:Someone")
            contentType(ContentType.Application.Json)
            setBody("""{"labels":["Ada"]}""")
        }
        assertEquals(HttpStatusCode.Forbidden, notAdmin.status)

        val created = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs("admin-2:Admin")
            contentType(ContentType.Application.Json)
            setBody("""{"labels":["Ada"," "],"count":1}""")
        }
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        val guests = created.json().jsonArray.map { it.obj }
        assertEquals(listOf("Ada", "Guest 2", "Guest 3"), guests.map { it.getValue("label").jsonPrimitive.content })
        val adaCode = guests[0].getValue("code").jsonPrimitive.content

        val status = client.get("/api/v1/elections/guest-ballot?electionId=$electionId&code=$adaCode").json().obj
        assertEquals("Ada", status.getValue("guestLabel").jsonPrimitive.content)
        assertEquals(false, status.getValue("hasVoted").jsonPrimitive.boolean)

        for (choice in listOf(ballot(ids.getValue("Pizza")), ballot(ids.getValue("Tacos")))) {
            val vote = client.post("/api/v1/elections/guest-vote?electionId=$electionId&code=$adaCode") {
                contentType(ContentType.Application.Json)
                setBody(choice)
            }
            assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())
        }
        val voted = client.get("/api/v1/elections/guest-ballot?electionId=$electionId&code=$adaCode").json().obj
        assertEquals(true, voted.getValue("hasVoted").jsonPrimitive.boolean)
        assertEquals(
            listOf(ids.getValue("Tacos")),
            voted.getValue("rankings").jsonArray.map { it.obj.getValue("candidateId").jsonPrimitive.content },
        )

        val badCode = client.post("/api/v1/elections/guest-vote?electionId=$electionId&code=nope") {
            contentType(ContentType.Application.Json)
            setBody(ballot(ids.getValue("Pizza")))
        }
        assertEquals(HttpStatusCode.NotFound, badCode.status)
        assertEquals("guest_voter_not_found", badCode.json().obj.getValue("error").jsonPrimitive.content)

        // The guest counts as a voter, and the admin's list shows who has voted.
        assertEquals(1, client.get("/api/v1/elections/$electionId").json().obj.getValue("voters").jsonArray.size)
        val list = client.get("/api/v1/elections/guest-voters?electionId=$electionId") { signedInAs("admin-2:Admin") }.json().jsonArray
        assertEquals(listOf(true, false, false), list.map { it.obj.getValue("hasVoted").jsonPrimitive.boolean })

        val removeUsed = client.delete("/api/v1/elections/guest-voters/${guests[0].getValue("id").jsonPrimitive.content}?electionId=$electionId") {
            signedInAs("admin-2:Admin")
        }
        assertEquals(HttpStatusCode.Conflict, removeUsed.status)
        val removeUnused = client.delete("/api/v1/elections/guest-voters/${guests[1].getValue("id").jsonPrimitive.content}?electionId=$electionId") {
            signedInAs("admin-2:Admin")
        }
        assertEquals(HttpStatusCode.NoContent, removeUnused.status)

        client.post("/api/v1/elections/close?electionId=$electionId") { signedInAs("admin-2:Admin") }
        val closed = client.get("/api/v1/elections/guest-ballot?electionId=$electionId&code=$adaCode").json().obj
        assertEquals(false, closed.getValue("canChange").jsonPrimitive.boolean)
        val late = client.post("/api/v1/elections/guest-vote?electionId=$electionId&code=$adaCode") {
            contentType(ContentType.Application.Json)
            setBody(ballot(ids.getValue("Pizza")))
        }
        assertEquals(HttpStatusCode.Conflict, late.status)
    }

    @Test
    fun `guest link requests are checked`() {
        assertEquals(listOf("Ada", null), guestLabels(CreateGuestVotersRequest(labels = listOf(" Ada ", ""))))
        assertEquals(listOf(null, null), guestLabels(CreateGuestVotersRequest(count = 2)))
        assertThrows<InvalidRequest> { guestLabels(CreateGuestVotersRequest()) }
        assertThrows<InvalidRequest> { guestLabels(CreateGuestVotersRequest(count = -1)) }
        assertThrows<InvalidRequest> { guestLabels(CreateGuestVotersRequest(count = MAX_GUEST_VOTERS + 1)) }
        assertThrows<InvalidRequest> { guestLabels(CreateGuestVotersRequest(labels = listOf("x".repeat(MAX_GUEST_LABEL_LENGTH + 1)))) }
    }
}
