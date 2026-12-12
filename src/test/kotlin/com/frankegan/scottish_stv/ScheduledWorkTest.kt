package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.domain.CloseElection
import com.frankegan.scottish_stv.domain.CountVotesUseCase
import com.frankegan.scottish_stv.domain.ElectionClosedListener
import com.frankegan.scottish_stv.domain.RunScheduledWork
import com.frankegan.scottish_stv.model.Ballot
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionCandidate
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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.UUID
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** The Cloud Scheduler job: closing elections on time and counting them before anyone asks. */
class ScheduledWorkTest {

    private var now: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
    private val inOneHour get() = now.plusSeconds(3600).toEpochMilli()
    private val closed = mutableListOf<Election>()

    /** Counts how often ballots are loaded, which happens only when an election is counted. */
    private class CountingDataSource(val inner: InMemoryElectionsDataSource) : ElectionsDataSource by inner {
        var ballotLoads = 0
        var uncountedQueries = 0
        override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
            ballotLoads++
            return inner.getElectionBallots(electionId)
        }
        override suspend fun getUncountedClosedElections(limit: Int): Result<List<ElectionId>> {
            uncountedQueries++
            return inner.getUncountedClosedElections(limit)
        }
    }

    private fun ApplicationTestBuilder.app(dataSource: ElectionsDataSource, secret: String? = SECRET) = application {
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
            schedulerSecret = secret,
        )
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private suspend fun ApplicationTestBuilder.create(body: String): JsonObject {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(ADMIN)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json()
    }

    private suspend fun ApplicationTestBuilder.vote(id: String, candidateId: String, token: String) {
        val response = client.post("/api/v1/elections/vote?electionId=$id") {
            signedInAs(token)
            contentType(ContentType.Application.Json)
            setBody("""[{"candidateId":"$candidateId","rank":1}]""")
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.runJob(secret: String? = SECRET) =
        client.post("/api/v1/elections/close-due") { if (secret != null) header("X-Scheduler-Secret", secret) }

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject
    private val JsonObject.id get() = getValue("id").jsonPrimitive.content
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.candidate(name: String) =
        getValue("candidates").jsonArray.map { it.jsonObject }.first { it.getValue("name").jsonPrimitive.content == name }
    private fun electionId(json: JsonObject) = ElectionId(UUID.fromString(json.id))

    @Test
    fun `the job closes due elections, notifies once and stores their results before anyone looks`() = testApplication {
        val dataSource = CountingDataSource(InMemoryElectionsDataSource())
        app(dataSource)
        val election = create("""{"name":"E","numWinners":1,"candidates":["A","B"],"closesAt":$inOneHour}""")
        vote(election.id, election.candidate("A").getValue("id").jsonPrimitive.content, "v1:One")
        now = now.plusSeconds(3600)

        val run = runJob()
        assertEquals(HttpStatusCode.OK, run.status)
        assertEquals(1, run.json().int("closed"))
        assertEquals(1, run.json().int("counted"))
        assertEquals(listOf("E"), closed.map { it.name }, "results-are-in listeners hear about it once")
        assertNotNull(dataSource.inner.storedResults[electionId(election) to 1], "the result is stored by the job")
        assertEquals(1, dataSource.ballotLoads)

        // The first viewer gets the stored result: no count in their request.
        val results = client.get("/api/v1/elections/results?electionId=${election.id}").json()
        assertEquals("A", results.getValue("voteCountingResponse").jsonObject.getValue("winners").jsonArray
            .single().jsonObject.getValue("candidate").jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals(1, dataSource.ballotLoads, "viewing the results didn't count again")

        // Running again does nothing: idempotent.
        val again = runJob().json()
        assertEquals(0, again.int("closed"))
        assertEquals(0, again.int("counted"))
        assertEquals(1, closed.size)
        assertEquals(1, dataSource.ballotLoads)
    }

    @Test
    fun `with nothing due the job loads no ballots`() = testApplication {
        val dataSource = CountingDataSource(InMemoryElectionsDataSource())
        app(dataSource)
        create("""{"name":"Later","numWinners":1,"candidates":["A"],"closesAt":$inOneHour}""")
        create("""{"name":"Open","numWinners":1,"candidates":["A"]}""")

        val run = runJob().json()
        assertEquals(0, run.int("closed"))
        assertEquals(0, run.int("counted"))
        assertEquals(0, dataSource.ballotLoads)
        assertEquals(1, dataSource.uncountedQueries)
        assertTrue(closed.isEmpty())
    }

    @Test
    fun `an election closed by a visit, with nobody viewing results yet, is counted by the next run`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource)
        val election = create("""{"name":"E","numWinners":1,"candidates":["A","B"],"closesAt":$inOneHour}""")
        now = now.plusSeconds(3600)
        // Opening the election page closes it but doesn't count it.
        assertFalse(client.get("/api/v1/elections/${election.id}").json().getValue("isOpen").jsonPrimitive.boolean)
        assertTrue(dataSource.storedResults.isEmpty())

        val run = runJob().json()
        assertEquals(0, run.int("closed"))
        assertEquals(1, run.int("counted"))
        assertNotNull(dataSource.storedResults[electionId(election) to 1])
    }

    @Test
    fun `the job is refused without the right secret, and does nothing`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource)
        val election = create("""{"name":"E","numWinners":1,"candidates":["A"],"closesAt":$inOneHour}""")
        now = now.plusSeconds(3600)

        assertEquals(HttpStatusCode.Unauthorized, runJob(secret = null).status)
        assertEquals(HttpStatusCode.Unauthorized, runJob(secret = "wrong").status)
        assertEquals(HttpStatusCode.Unauthorized, runJob(secret = "").status)
        assertTrue(closed.isEmpty())
        assertTrue(dataSource.getElectionById(electionId(election)).getOrThrow().isOpen)
        assertTrue(dataSource.storedResults.isEmpty())
    }

    @Test
    fun `the job is turned off when no secret is configured`() = testApplication {
        app(InMemoryElectionsDataSource(), secret = null)
        assertEquals(HttpStatusCode.NotFound, runJob().status)
        assertEquals(HttpStatusCode.NotFound, runJob(secret = "").status)
    }

    @Test
    fun `an election with more seats than candidates is stored too, so it isn't recounted every run`() = runTest {
        val dataSource = CountingDataSource(InMemoryElectionsDataSource())
        dataSource.inner.saveElection(closedElection("E", numWinners = 3))
        val job = job(dataSource)
        assertEquals(1, job().counted)
        assertEquals(0, job().counted)
        assertEquals(1, dataSource.ballotLoads)
    }

    @Test
    fun `a run counts at most its batch and stops starting counts when out of time`() = runTest {
        val dataSource = InMemoryElectionsDataSource()
        repeat(3) { i ->
            dataSource.saveElection(closedElection("E$i"))
        }
        assertEquals(2, job(dataSource, maxCounts = 2)().counted)
        assertEquals(1, job(dataSource, maxCounts = 2)().counted)

        val slow = InMemoryElectionsDataSource()
        val time = TestTimeSource()
        repeat(3) { i ->
            slow.saveElection(closedElection("E$i"))
        }
        // Each count "takes" 40 seconds against a 60 second budget: two start, the third waits.
        val slowSource = object : ElectionsDataSource by slow {
            override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
                time += 40.seconds
                return slow.getElectionBallots(electionId)
            }
        }
        assertEquals(2, job(slowSource, timeBudget = 60.seconds, timeSource = time)().counted)
    }

    /** A closed election with one candidate, saved straight into a data source. */
    private fun closedElection(name: String, numWinners: Int = 1): Election {
        val id = ElectionId()
        return Election(
            id, name = name, isOpen = false, administrators = emptySet(), numWinners = numWinners,
            candidates = setOf(ElectionCandidate(electionId = id, name = "A")),
        )
    }

    private fun job(
        dataSource: ElectionsDataSource,
        maxCounts: Int = 20,
        timeBudget: Duration = 60.seconds,
        timeSource: kotlin.time.TimeSource = kotlin.time.TimeSource.Monotonic,
    ): RunScheduledWork {
        val closeElection = CloseElection(dataSource, clock = { now })
        return RunScheduledWork(
            dataSource,
            closeElection,
            CountVotesUseCase(dataSource, NoOpAuthenticationDataSource, closeElection),
            maxCounts = maxCounts,
            timeBudget = timeBudget,
            timeSource = timeSource,
        )
    }

    companion object {
        const val SECRET = "scheduler-secret"
        const val ADMIN = "admin:Admin"
    }
}
