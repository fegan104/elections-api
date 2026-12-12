package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.domain.CloseElection
import com.frankegan.scottish_stv.domain.ElectionClosedListener
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUserId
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
import java.time.Instant
import java.util.UUID
import kotlin.test.*

/** Scheduled close, editing before the first vote, and candidate descriptions, through the API. */
class AdminToolsTest {

    // Starts at the real time: the data source checks end times against the real clock too.
    private var now: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
    private val closed = mutableListOf<Election>()

    private fun ApplicationTestBuilder.app(dataSource: InMemoryElectionsDataSource) = application {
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
            "/api/v1",
            dataSource,
            NoOpAuthenticationDataSource,
            clock = { now },
            closeElection = CloseElection(dataSource, ElectionClosedListener { closed += it }, clock = { now }),
            schedulerSecret = "scheduler-secret",
        )
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private suspend fun ApplicationTestBuilder.create(body: String, token: String = ADMIN): JsonObject {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json()
    }

    private suspend fun ApplicationTestBuilder.edit(id: String, body: String, token: String = ADMIN) =
        client.post("/api/v1/elections/edit?electionId=$id") {
            signedInAs(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private suspend fun ApplicationTestBuilder.vote(id: String, candidateId: String, token: String = VOTER) =
        client.post("/api/v1/elections/vote?electionId=$id") {
            signedInAs(token)
            contentType(ContentType.Application.Json)
            setBody("""[{"candidateId":"$candidateId","rank":1}]""")
        }

    private suspend fun ApplicationTestBuilder.getElection(id: String) =
        client.get("/api/v1/elections/$id").json()

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject
    private val JsonObject.id get() = getValue("id").jsonPrimitive.content
    private val JsonObject.isOpen get() = getValue("isOpen").jsonPrimitive.boolean
    private val JsonObject.candidates get() = getValue("candidates").jsonArray.map { it.jsonObject }
    private fun JsonObject.candidate(name: String) = candidates.first { it.getValue("name").jsonPrimitive.content == name }

    private val inOneHour get() = now.plusSeconds(3600).toEpochMilli()

    // ---- Candidate descriptions ----

    @Test
    fun `candidates can be sent as objects with descriptions, or as plain names like before`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create(
            """{"name":"Board","numWinners":1,"candidates":[
                {"name":"Ada","description":"  Ran the 2025 budget  "},
                {"name":"Grace","description":"https://example.com/grace"},
                {"name":"Linus","description":"   "},
                "Ken"]}"""
        )
        assertEquals("Ran the 2025 budget", election.candidate("Ada")["description"]?.jsonPrimitive?.content)
        assertEquals("https://example.com/grace", election.candidate("Grace")["description"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, election.candidate("Linus")["description"])
        assertEquals(JsonNull, election.candidate("Ken")["description"])
        // And they come back when the election is read.
        assertEquals("Ran the 2025 budget", getElection(election.id).candidate("Ada")["description"]?.jsonPrimitive?.content)
    }

    @Test
    fun `a description over the limit is turned away`() = testApplication {
        app(InMemoryElectionsDataSource())
        val response = client.post("/api/v1/elections/create") {
            signedInAs(ADMIN)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"E","numWinners":1,"candidates":[{"name":"A","description":"${"x".repeat(281)}"}]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("invalid_election", response.json()["error"]?.jsonPrimitive?.content)
    }

    // ---- Scheduled close ----

    @Test
    fun `an end time in the past is turned away`() = testApplication {
        app(InMemoryElectionsDataSource())
        val response = client.post("/api/v1/elections/create") {
            signedInAs(ADMIN)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"E","numWinners":1,"candidates":["A"],"closesAt":${now.toEpochMilli()}}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("The closing time must be in the future.", response.json()["message"]?.jsonPrimitive?.content)
    }

    @Test
    fun `an election closes itself once its end time passes, the first time anyone looks`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"E","numWinners":1,"candidates":["A","B"],"closesAt":$inOneHour}""")
        assertEquals(inOneHour, election.getValue("closesAt").jsonPrimitive.long)
        val a = election.candidate("A").id
        assertEquals(HttpStatusCode.OK, vote(election.id, a).status)
        assertTrue(getElection(election.id).isOpen)

        now = now.plusSeconds(3600)
        assertFalse(getElection(election.id).isOpen)
        assertEquals(1, closed.size, "listeners hear about it once")

        // Counted like any closed election, and no more ballots.
        val results = client.get("/api/v1/elections/results?electionId=${election.id}").json()
        assertEquals("A", results.getValue("voteCountingResponse").jsonObject.getValue("winners").jsonArray
            .single().jsonObject.getValue("candidate").jsonObject.getValue("name").jsonPrimitive.content)
        val late = vote(election.id, a, token = "late:Late")
        assertEquals(HttpStatusCode.Conflict, late.status)
        assertEquals("election_closed", late.json()["error"]?.jsonPrimitive?.content)
        assertEquals(1, closed.size)
    }

    @Test
    fun `a ballot arriving after the end time is refused even before anyone has looked`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"E","numWinners":1,"candidates":["A"],"closesAt":$inOneHour}""")
        now = now.plusSeconds(7200)
        val response = vote(election.id, election.candidate("A").id)
        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals(1, closed.size)
    }

    @Test
    fun `the my elections list shows elections past their end time as closed`() = testApplication {
        app(InMemoryElectionsDataSource())
        create("""{"name":"E","numWinners":1,"candidates":["A"],"closesAt":$inOneHour}""")
        now = now.plusSeconds(3601)
        val list = client.get("/api/v1/elections") { signedInAs(ADMIN) }
        assertFalse(Json.parseToJsonElement(list.bodyAsText()).jsonArray.single().jsonObject.isOpen)
    }

    @Test
    fun `the close-due sweep closes every election past its end time, once`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource)
        val due = create("""{"name":"Due","numWinners":1,"candidates":["A"],"closesAt":$inOneHour}""")
        val later = create("""{"name":"Later","numWinners":1,"candidates":["A"],"closesAt":${now.plusSeconds(7200).toEpochMilli()}}""")
        val manual = create("""{"name":"Manual","numWinners":1,"candidates":["A"]}""")
        now = now.plusSeconds(3600)

        val sweep = client.post("/api/v1/elections/close-due") { header("X-Scheduler-Secret", "scheduler-secret") }
        assertEquals(HttpStatusCode.OK, sweep.status)
        assertEquals(1, sweep.json().getValue("closed").jsonPrimitive.int)
        assertEquals(listOf("Due"), closed.map { it.name })
        assertNotNull(dataSource.tieBreakSeeds[ElectionId(UUID.fromString(due.id))], "the lot is drawn as it closes")
        assertTrue(getElection(later.id).isOpen)
        assertTrue(getElection(manual.id).isOpen)

        assertEquals(0, client.post("/api/v1/elections/close-due") { header("X-Scheduler-Secret", "scheduler-secret") }.json().getValue("closed").jsonPrimitive.int)
    }

    @Test
    fun `closing by hand still works and tells listeners once`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"E","numWinners":1,"candidates":["A"],"closesAt":$inOneHour}""")
        repeat(2) {
            val response = client.post("/api/v1/elections/close?electionId=${election.id}") { signedInAs(ADMIN) }
            assertEquals(HttpStatusCode.OK, response.status)
        }
        assertEquals(1, closed.size)
    }

    // ---- Editing ----

    @Test
    fun `an administrator can fix the name, candidates, descriptions and seats before anyone votes`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"Bord","numWinners":1,"candidates":["Ada","Grase","Linus"]}""")
        val ada = election.candidate("Ada").id
        val grace = election.candidate("Grase").id

        val response = edit(
            election.id,
            """{"name":"Board","numWinners":2,"closesAt":$inOneHour,"candidates":[
                {"id":"$ada","name":"Ada","description":"Treasurer"},
                {"id":"$grace","name":"Grace"},
                {"name":"Ken"}]}"""
        )
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        val edited = getElection(election.id)
        assertEquals("Board", edited.getValue("name").jsonPrimitive.content)
        assertEquals(2, edited.getValue("numWinners").jsonPrimitive.int)
        assertEquals(inOneHour, edited.getValue("closesAt").jsonPrimitive.long)
        assertEquals(setOf("Ada", "Grace", "Ken"), edited.candidates.map { it.getValue("name").jsonPrimitive.content }.toSet())
        // Kept candidates keep their ids, so links and ballots stay valid.
        assertEquals(ada, edited.candidate("Ada").id)
        assertEquals(grace, edited.candidate("Grace").id)
        assertEquals("Treasurer", edited.candidate("Ada")["description"]?.jsonPrimitive?.content)
    }

    @Test
    fun `after the first ballot only the end time can change`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"E","numWinners":1,"candidates":["A","B"]}""")
        val a = election.candidate("A").id
        val b = election.candidate("B").id
        vote(election.id, a)

        val rename = edit(election.id, """{"name":"E2","numWinners":1,"candidates":[{"id":"$a","name":"A"},{"id":"$b","name":"B"}]}""")
        assertEquals(HttpStatusCode.Conflict, rename.status)
        assertEquals("election_has_votes", rename.json()["error"]?.jsonPrimitive?.content)

        val extend = edit(
            election.id,
            """{"name":"E","numWinners":1,"closesAt":$inOneHour,"candidates":[{"id":"$a","name":"A"},{"id":"$b","name":"B"}]}"""
        )
        assertEquals(HttpStatusCode.OK, extend.status, extend.bodyAsText())
        assertEquals(inOneHour, getElection(election.id).getValue("closesAt").jsonPrimitive.long)
    }

    @Test
    fun `only administrators can edit, and only while open`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"E","numWinners":1,"candidates":["A"]}""")
        val body = """{"name":"E2","numWinners":1,"candidates":["A"]}"""
        assertEquals(HttpStatusCode.Forbidden, edit(election.id, body, token = VOTER).status)

        client.post("/api/v1/elections/close?electionId=${election.id}") { signedInAs(ADMIN) }
        val response = edit(election.id, body)
        assertEquals(HttpStatusCode.Conflict, response.status)
        assertEquals("election_closed", response.json()["error"]?.jsonPrimitive?.content)
    }

    @Test
    fun `an edit can't sneak in another election's candidate or break the seat rules`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("""{"name":"E","numWinners":1,"candidates":["A","B"]}""")
        val other = create("""{"name":"Other","numWinners":1,"candidates":["X"]}""")
        val foreign = edit(election.id, """{"name":"E","numWinners":1,"candidates":[{"id":"${other.candidate("X").id}","name":"X"}]}""")
        assertEquals(HttpStatusCode.BadRequest, foreign.status)
        val tooManySeats = edit(election.id, """{"name":"E","numWinners":3,"candidates":["A","B"]}""")
        assertEquals(HttpStatusCode.BadRequest, tooManySeats.status)
        val pastClose = edit(election.id, """{"name":"E","numWinners":1,"closesAt":${now.minusSeconds(1).toEpochMilli()},"candidates":["A","B"]}""")
        assertEquals(HttpStatusCode.BadRequest, pastClose.status)
    }

    private companion object {
        const val ADMIN = "admin:Admin"
        const val VOTER = "voter:Voter"
    }
}
