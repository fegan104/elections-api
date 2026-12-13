package com.frankegan.scottish_stv

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.data.SqlDelightElectionsDataSource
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
import kotlin.test.*

/** Invite-only elections, through the HTTP API against an in-memory database, with the web client's JSON. */
class PrivateElectionsTest {

    companion object {
        private lateinit var database: Database

        @BeforeAll
        @JvmStatic
        fun begin() {
            val driver = JdbcDataSource().apply {
                setURL("jdbc:h2:mem:private-elections;DB_CLOSE_DELAY=-1")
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

    /**
     * Creates an election as [admin], invite-only unless [isPrivate] is false, and returns its id and
     * candidate ids by name. [showVoters] null leaves it out, as older clients do.
     */
    private suspend fun ApplicationTestBuilder.createElection(
        admin: String,
        isPrivate: Boolean = true,
        showVoters: Boolean? = null,
    ): Pair<String, Map<String, String>> {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            // Exactly what the web app's create form sends.
            setBody(
                """{"name":"Board","candidates":[{"name":"Ada","description":null},{"name":"Grace","description":null}],""" +
                    """"numWinners":1,"closesAt":null,"isPrivate":$isPrivate""" +
                    (if (showVoters == null) "}" else ""","showVoters":$showVoters}""")
            )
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

    private suspend fun HttpResponse.errorCode() = json().obj.getValue("error").jsonPrimitive.content

    @Test
    fun `only invite links can vote in a private election`() = testApplication {
        app()
        val (electionId, ids) = createElection("private-admin:Admin")

        val election = client.get("/api/v1/elections/$electionId").json().obj
        assertEquals(true, election.getValue("isPrivate").jsonPrimitive.boolean)

        // Signed-in accounts can't vote, the administrator included.
        for (voter in listOf("private-voter:Someone", "private-admin:Admin")) {
            val vote = client.post("/api/v1/elections/vote?electionId=$electionId") {
                signedInAs(voter)
                contentType(ContentType.Application.Json)
                setBody(ballot(ids.getValue("Ada")))
            }
            assertEquals(HttpStatusCode.Forbidden, vote.status, vote.bodyAsText())
            assertEquals("invite_only", vote.errorCode())
        }

        // An invite (guest link) can.
        val created = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs("private-admin:Admin")
            contentType(ContentType.Application.Json)
            setBody("""{"labels":[],"invitees":[],"count":1}""")
        }
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        val code = created.json().jsonArray.single().obj.getValue("code").jsonPrimitive.content
        val guestVote = client.post("/api/v1/elections/guest-vote?electionId=$electionId&code=$code") {
            contentType(ContentType.Application.Json)
            setBody(ballot(ids.getValue("Grace"), ids.getValue("Ada")))
        }
        assertEquals(HttpStatusCode.OK, guestVote.status, guestVote.bodyAsText())

        // Only the invite's ballot was counted.
        val results = client.post("/api/v1/elections/close?electionId=$electionId") { signedInAs("private-admin:Admin") }
        assertEquals(HttpStatusCode.OK, results.status, results.bodyAsText())
        assertEquals(1, results.json().obj.getValue("voterCount").jsonPrimitive.int)
        val winners = results.json().obj.getValue("voteCountingResponse").obj.getValue("winners").jsonArray
        assertEquals(listOf("Grace"), winners.map { it.obj.getValue("candidate").obj.getValue("name").jsonPrimitive.content })
    }

    /** Makes [labels] invites and votes with each of them. */
    private suspend fun ApplicationTestBuilder.voteAsGuests(admin: String, electionId: String, candidateId: String, vararg labels: String) {
        val created = client.post("/api/v1/elections/guest-voters?electionId=$electionId") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            setBody("""{"labels":${labels.joinToString(",", "[", "]") { "\"$it\"" }},"invitees":[],"count":0}""")
        }
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        for (code in created.json().jsonArray.map { it.obj.getValue("code").jsonPrimitive.content }) {
            val vote = client.post("/api/v1/elections/guest-vote?electionId=$electionId&code=$code") {
                contentType(ContentType.Application.Json)
                setBody(ballot(candidateId))
            }
            assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())
        }
    }

    @Test
    fun `an election that hides its voters never names them in results`() = testApplication {
        app()
        // Public or invite-only, the setting works the same.
        for ((index, isPrivate) in listOf(true, false).withIndex()) {
            val admin = "hidden-admin-$index:Admin"
            val (electionId, ids) = createElection(admin, isPrivate = isPrivate, showVoters = false)
            assertEquals(false, client.get("/api/v1/elections/$electionId").json().obj.getValue("showVoters").jsonPrimitive.boolean)
            voteAsGuests(admin, electionId, ids.getValue("Ada"), "Ada Lovelace", "Grace Hopper")
            if (!isPrivate) {
                val vote = client.post("/api/v1/elections/vote?electionId=$electionId") {
                    signedInAs("hidden-voter-$index:Pat Example")
                    contentType(ContentType.Application.Json)
                    setBody(ballot(ids.getValue("Grace")))
                }
                assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())
            }
            val expectedCount = if (isPrivate) 2 else 3

            fun assertNoNames(body: String) {
                val json = Json.parseToJsonElement(body).obj
                assertEquals(emptyList(), json.getValue("voters").jsonArray.toList(), body)
                assertEquals(expectedCount, json.getValue("voterCount").jsonPrimitive.int, body)
                assertFalse("Ada Lovelace" in body || "Grace Hopper" in body, body)
            }

            // While open: to anyone, and to the administrator too (they see who voted on their invites).
            assertNoNames(client.get("/api/v1/elections/results?electionId=$electionId").bodyAsText())
            assertNoNames(client.get("/api/v1/elections/results?electionId=$electionId") { signedInAs(admin) }.bodyAsText())

            // Closing returns the results, and so does every later (publicly cached) read.
            val closed = client.post("/api/v1/elections/close?electionId=$electionId") { signedInAs(admin) }
            assertEquals(HttpStatusCode.OK, closed.status, closed.bodyAsText())
            assertNoNames(closed.bodyAsText())
            assertNoNames(client.get("/api/v1/elections/results?electionId=$electionId").bodyAsText())
            assertFalse("Ada Lovelace" in client.get("/api/v1/elections/$electionId").bodyAsText())

            // The administrator still sees which invites were used.
            val invites = client.get("/api/v1/elections/guest-voters?electionId=$electionId") { signedInAs(admin) }
            assertEquals(listOf(true, true), invites.json().jsonArray.map { it.obj.getValue("hasVoted").jsonPrimitive.boolean })
        }
    }

    @Test
    fun `elections show their voters unless told not to, private ones included`() = testApplication {
        app()
        // An older client that doesn't send showVoters gets names listed, as before.
        val (electionId, ids) = createElection("listed-admin:Admin", isPrivate = true)
        assertEquals(true, client.get("/api/v1/elections/$electionId").json().obj.getValue("showVoters").jsonPrimitive.boolean)
        voteAsGuests("listed-admin:Admin", electionId, ids.getValue("Ada"), "Ada Lovelace")

        val results = client.get("/api/v1/elections/results?electionId=$electionId").json().obj
        assertEquals(listOf("Ada Lovelace"), results.getValue("voters").jsonArray.map { it.obj.getValue("name").jsonPrimitive.content })
        assertEquals(1, results.getValue("voterCount").jsonPrimitive.int)
    }

    @Test
    fun `voters can be hidden at any time but only shown before the first ballot`() = testApplication {
        app()
        val (electionId, ids) = createElection("toggle-admin:Admin", isPrivate = true, showVoters = false)
        fun editBody(showVoters: Boolean) =
            """{"name":"Board","candidates":[{"id":"${ids.getValue("Ada")}","name":"Ada","description":null},""" +
                """{"id":"${ids.getValue("Grace")}","name":"Grace","description":null}],""" +
                """"numWinners":1,"closesAt":null,"isPrivate":true,"showVoters":$showVoters}"""
        suspend fun edit(showVoters: Boolean) = client.post("/api/v1/elections/edit?electionId=$electionId") {
            signedInAs("toggle-admin:Admin")
            contentType(ContentType.Application.Json)
            setBody(editBody(showVoters))
        }

        // Before anyone votes, either way.
        assertEquals(true, edit(showVoters = true).json().obj.getValue("showVoters").jsonPrimitive.boolean)
        assertEquals(false, edit(showVoters = false).json().obj.getValue("showVoters").jsonPrimitive.boolean)

        voteAsGuests("toggle-admin:Admin", electionId, ids.getValue("Ada"), "Ada Lovelace")

        // People voted expecting their names to stay hidden, so they can't be shown now.
        val tooLate = edit(showVoters = true)
        assertEquals(HttpStatusCode.Conflict, tooLate.status, tooLate.bodyAsText())
        assertEquals(false, client.get("/api/v1/elections/$electionId").json().obj.getValue("showVoters").jsonPrimitive.boolean)

        // An election that showed names can still hide them after votes are in.
        val (shown, shownIds) = createElection("toggle-admin-2:Admin", isPrivate = true, showVoters = true)
        voteAsGuests("toggle-admin-2:Admin", shown, shownIds.getValue("Ada"), "Grace Hopper")
        val hidden = client.post("/api/v1/elections/edit?electionId=$shown") {
            signedInAs("toggle-admin-2:Admin")
            contentType(ContentType.Application.Json)
            setBody(
                """{"name":"Board","candidates":[{"id":"${shownIds.getValue("Ada")}","name":"Ada","description":null},""" +
                    """{"id":"${shownIds.getValue("Grace")}","name":"Grace","description":null}],""" +
                    """"numWinners":1,"closesAt":null,"isPrivate":true,"showVoters":false}"""
            )
        }
        assertEquals(HttpStatusCode.OK, hidden.status, hidden.bodyAsText())
        val results = client.get("/api/v1/elections/results?electionId=$shown").json().obj
        assertEquals(0, results.getValue("voters").jsonArray.size)
        assertEquals(1, results.getValue("voterCount").jsonPrimitive.int)
    }

    @Test
    fun `elections are open to everyone unless made private`() = testApplication {
        app()
        val response = client.post("/api/v1/elections/create") {
            signedInAs("old-client:Admin")
            contentType(ContentType.Application.Json)
            // An older client that doesn't know about private elections.
            setBody("""{"name":"Lunch","candidates":["Tacos","Pizza"],"numWinners":1}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val election = response.json().obj
        assertEquals(false, election.getValue("isPrivate").jsonPrimitive.boolean)
        val electionId = election.getValue("id").jsonPrimitive.content
        val tacos = election.getValue("candidates").jsonArray.first().obj.getValue("id").jsonPrimitive.content

        val vote = client.post("/api/v1/elections/vote?electionId=$electionId") {
            signedInAs("old-client-voter:Voter")
            contentType(ContentType.Application.Json)
            setBody(ballot(tacos))
        }
        assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())
    }

    @Test
    fun `an election can be made private or public until someone votes`() = testApplication {
        app()
        val (electionId, ids) = createElection("switch-admin:Admin", isPrivate = false)

        fun editBody(isPrivate: Boolean) =
            """{"name":"Board","candidates":[{"id":"${ids.getValue("Ada")}","name":"Ada","description":null},""" +
                """{"id":"${ids.getValue("Grace")}","name":"Grace","description":null}],""" +
                """"numWinners":1,"closesAt":null,"isPrivate":$isPrivate}"""

        val madePrivate = client.post("/api/v1/elections/edit?electionId=$electionId") {
            signedInAs("switch-admin:Admin")
            contentType(ContentType.Application.Json)
            setBody(editBody(isPrivate = true))
        }
        assertEquals(HttpStatusCode.OK, madePrivate.status, madePrivate.bodyAsText())
        assertEquals(true, madePrivate.json().obj.getValue("isPrivate").jsonPrimitive.boolean)

        // An edit from a client that doesn't send isPrivate leaves it as it is.
        val olderClient = client.post("/api/v1/elections/edit?electionId=$electionId") {
            signedInAs("switch-admin:Admin")
            contentType(ContentType.Application.Json)
            setBody(
                """{"name":"Board","candidates":[{"id":"${ids.getValue("Ada")}","name":"Ada"},""" +
                    """{"id":"${ids.getValue("Grace")}","name":"Grace"}],"numWinners":1,"closesAt":null}"""
            )
        }
        assertEquals(HttpStatusCode.OK, olderClient.status, olderClient.bodyAsText())
        assertEquals(true, olderClient.json().obj.getValue("isPrivate").jsonPrimitive.boolean)

        val madePublic = client.post("/api/v1/elections/edit?electionId=$electionId") {
            signedInAs("switch-admin:Admin")
            contentType(ContentType.Application.Json)
            setBody(editBody(isPrivate = false))
        }
        assertEquals(false, madePublic.json().obj.getValue("isPrivate").jsonPrimitive.boolean)

        val vote = client.post("/api/v1/elections/vote?electionId=$electionId") {
            signedInAs("switch-voter:Voter")
            contentType(ContentType.Application.Json)
            setBody(ballot(ids.getValue("Ada")))
        }
        assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())

        // Once someone has voted, who can vote is locked like the candidates.
        val tooLate = client.post("/api/v1/elections/edit?electionId=$electionId") {
            signedInAs("switch-admin:Admin")
            contentType(ContentType.Application.Json)
            setBody(editBody(isPrivate = true))
        }
        assertEquals(HttpStatusCode.Conflict, tooLate.status, tooLate.bodyAsText())
        assertEquals("election_has_votes", tooLate.errorCode())
    }
}
