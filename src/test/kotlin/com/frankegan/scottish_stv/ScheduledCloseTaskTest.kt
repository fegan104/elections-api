package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.CloseTaskQueue
import com.frankegan.scottish_stv.data.CloudTasksCloseQueue
import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.domain.CloseElection
import com.frankegan.scottish_stv.domain.CountVotesUseCase
import com.frankegan.scottish_stv.domain.ElectionClosedListener
import com.frankegan.scottish_stv.domain.ScheduleElectionClose
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.frankegan.scottish_stv.plugins.FIREBASE_AUTH
import com.frankegan.scottish_stv.plugins.configureContentNegotiation
import com.frankegan.scottish_stv.plugins.configureRouting
import com.frankegan.scottish_stv.plugins.configureStatusPages
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.TextContent
import io.ktor.server.application.install
import io.ktor.server.auth.*
import io.ktor.server.testing.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.*

/** Closing each election at its end time with a one-off Cloud Tasks task. */
class ScheduledCloseTaskTest {

    private var now: Instant = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
    private val inOneHour get() = now.plusSeconds(3600)
    private val closed = mutableListOf<Election>()

    private data class Enqueued(val taskId: String, val electionId: ElectionId, val at: Instant)

    /** Records tasks, and like Cloud Tasks makes one task per id. */
    private class FakeQueue : CloseTaskQueue {
        val tasks = mutableListOf<Enqueued>()
        var failing = false
        override suspend fun enqueue(taskId: String, electionId: ElectionId, at: Instant) {
            if (failing) error("queue down")
            if (tasks.none { it.taskId == taskId }) tasks += Enqueued(taskId, electionId, at)
        }
    }

    private fun ApplicationTestBuilder.app(dataSource: ElectionsDataSource, queue: CloseTaskQueue?) = application {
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
        val closeElection = CloseElection(dataSource, ElectionClosedListener { closed += it }, clock = { now })
        val countVotes = CountVotesUseCase(dataSource, NoOpAuthenticationDataSource, closeElection)
        configureRouting(
            "/api/v1",
            dataSource,
            NoOpAuthenticationDataSource,
            clock = { now },
            closeElection = closeElection,
            countVotes = countVotes,
            schedulerSecret = SECRET,
            scheduleClose = ScheduleElectionClose(dataSource, queue, closeElection, countVotes, clock = { now }),
        )
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    private suspend fun ApplicationTestBuilder.create(closesAt: Instant?): JsonObject {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(ADMIN)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"E","numWinners":1,"candidates":["A","B"]${closesAt?.let { ",\"closesAt\":${it.toEpochMilli()}" } ?: ""}}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json()
    }

    private suspend fun ApplicationTestBuilder.editEndTime(election: JsonObject, closesAt: Instant) {
        val candidates = election.getValue("candidates").jsonArray.joinToString(",") {
            val c = it.jsonObject
            """{"id":"${c.getValue("id").jsonPrimitive.content}","name":"${c.getValue("name").jsonPrimitive.content}"}"""
        }
        val response = client.post("/api/v1/elections/edit?electionId=${election.id}") {
            signedInAs(ADMIN)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"E","numWinners":1,"candidates":[$candidates],"closesAt":${closesAt.toEpochMilli()}}""")
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.runTask(electionId: String, secret: String? = SECRET) =
        client.post("/api/v1/elections/close-scheduled?electionId=$electionId") {
            if (secret != null) header("X-Scheduler-Secret", secret)
        }

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject
    private val JsonObject.id get() = getValue("id").jsonPrimitive.content
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun electionId(json: JsonObject) = ElectionId(UUID.fromString(json.id))

    @Test
    fun `creating an election with an end time schedules one task just after it`() = testApplication {
        val queue = FakeQueue()
        app(InMemoryElectionsDataSource(), queue)
        val end = inOneHour
        val election = create(end)
        val task = queue.tasks.single()
        assertEquals(electionId(election), task.electionId)
        assertEquals(end.plusSeconds(2), task.at)
        assertTrue(task.taskId.startsWith("close-${election.id}-"))
    }

    @Test
    fun `an election without an end time schedules nothing`() = testApplication {
        val queue = FakeQueue()
        app(InMemoryElectionsDataSource(), queue)
        create(closesAt = null)
        assertTrue(queue.tasks.isEmpty())
    }

    @Test
    fun `the task closes the election, notifies once and stores its results`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val queue = FakeQueue()
        app(dataSource, queue)
        val election = create(inOneHour)
        now = queue.tasks.single().at

        val run = runTask(election.id)
        assertEquals(HttpStatusCode.OK, run.status)
        assertEquals(1, run.json().int("closed"))
        assertEquals(1, run.json().int("counted"))
        assertEquals(1, closed.size)
        assertNotNull(dataSource.storedResults[electionId(election) to 1])

        // Cloud Tasks may deliver a task twice: the second does nothing.
        val again = runTask(election.id).json()
        assertEquals(0, again.int("closed"))
        assertEquals(0, again.int("counted"))
        assertEquals(1, closed.size)
    }

    @Test
    fun `moving the end time later schedules a new task, and the old one reschedules instead of closing`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val queue = FakeQueue()
        app(dataSource, queue)
        val election = create(inOneHour)
        val later = now.plusSeconds(7200)
        editEndTime(election, later)
        assertEquals(listOf(inOneHour.plusSeconds(2), later.plusSeconds(2)), queue.tasks.map { it.at })

        now = queue.tasks.first().at
        val early = runTask(election.id).json()
        assertEquals(0, early.int("closed"))
        assertTrue(closed.isEmpty())
        assertTrue(dataSource.getElectionById(electionId(election)).getOrThrow().isOpen)
        assertEquals(2, queue.tasks.size, "the later task already exists, so no new one")

        now = queue.tasks.last().at
        assertEquals(1, runTask(election.id).json().int("closed"))
    }

    @Test
    fun `an end time more than 29 days away gets a task that reschedules until it's near`() = testApplication {
        val queue = FakeQueue()
        app(InMemoryElectionsDataSource(), queue)
        val end = now.plus(Duration.ofDays(45))
        val election = create(end)
        // The end time less one 29-day step, so it's the same whenever it's asked for.
        assertEquals(end.plusSeconds(2).minus(Duration.ofDays(29)), queue.tasks.single().at)

        now = queue.tasks.single().at
        assertEquals(0, runTask(election.id).json().int("closed"))
        assertEquals(end.plusSeconds(2), queue.tasks.last().at)
        assertEquals(2, queue.tasks.size)
    }

    @Test
    fun `scheduling a far-off end time again later asks for the same task, so tasks don't pile up`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val queue = FakeQueue()
        app(dataSource, queue)
        val election = create(now.plus(Duration.ofDays(100)))
        val scheduler = ScheduleElectionClose(dataSource, queue, closeElectionFor(dataSource), countVotesFor(dataSource), clock = { now })
        now = now.plus(Duration.ofHours(5))
        scheduler.scheduleAll()
        now = now.plus(Duration.ofDays(3))
        scheduler.scheduleAll()
        assertEquals(1, queue.tasks.size)
        assertEquals(electionId(election), queue.tasks.single().electionId)
        assertTrue(queue.tasks.single().at.isBefore(now.plus(Duration.ofDays(29))))
    }

    // Regression: elections whose end time was set while the queue wasn't configured never got a
    // task, so they only closed when someone opened them.
    @Test
    fun `at startup every open election with an end time gets its task, including ones already past due`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource, queue = null)
        val later = create(inOneHour)
        val overdue = create(now.plusSeconds(60))
        create(closesAt = null)
        val closedByHand = create(inOneHour)
        client.post("/api/v1/elections/close?electionId=${closedByHand.id}") { signedInAs(ADMIN) }
        now = now.plusSeconds(600) // `overdue` is past its end time, and nobody has opened it.

        val queue = FakeQueue()
        val scheduler = ScheduleElectionClose(dataSource, queue, closeElectionFor(dataSource), countVotesFor(dataSource), clock = { now })
        assertEquals(2, scheduler.scheduleAll())
        assertEquals(setOf(electionId(later), electionId(overdue)), queue.tasks.map { it.electionId }.toSet())
        val overdueTask = queue.tasks.single { it.electionId == electionId(overdue) }
        assertFalse(overdueTask.at.isAfter(now), "a past-due election's task runs at once")

        // The overdue task closes it, and running startup again makes no new tasks.
        assertEquals(1, scheduler.runTask(electionId(overdue)).closed)
        scheduler.scheduleAll()
        assertEquals(2, queue.tasks.size)
    }

    @Test
    fun `without a queue, startup schedules nothing`() = runTest {
        val dataSource = InMemoryElectionsDataSource()
        val scheduler = ScheduleElectionClose(dataSource, null, closeElectionFor(dataSource), countVotesFor(dataSource), clock = { now })
        assertEquals(0, scheduler.scheduleAll())
    }

    private fun closeElectionFor(dataSource: ElectionsDataSource) =
        CloseElection(dataSource, ElectionClosedListener { closed += it }, clock = { now })

    private fun countVotesFor(dataSource: ElectionsDataSource) =
        CountVotesUseCase(dataSource, NoOpAuthenticationDataSource, closeElectionFor(dataSource))

    @Test
    fun `a task for an election closed by hand, or deleted, does nothing`() = testApplication {
        val queue = FakeQueue()
        app(InMemoryElectionsDataSource(), queue)
        val election = create(inOneHour)
        client.post("/api/v1/elections/close?electionId=${election.id}") { signedInAs(ADMIN) }
        assertEquals(1, closed.size)
        now = queue.tasks.single().at
        val run = runTask(election.id).json()
        assertEquals(0, run.int("closed"))
        assertEquals(1, closed.size)

        assertEquals(0, runTask(UUID.randomUUID().toString()).json().int("closed"))
    }

    @Test
    fun `the task route needs the secret`() = testApplication {
        val queue = FakeQueue()
        app(InMemoryElectionsDataSource(), queue)
        val election = create(inOneHour)
        now = queue.tasks.single().at
        assertEquals(HttpStatusCode.Unauthorized, runTask(election.id, secret = null).status)
        assertEquals(HttpStatusCode.Unauthorized, runTask(election.id, secret = "wrong").status)
        assertTrue(closed.isEmpty())
    }

    @Test
    fun `if the queue is down the election is still created and closes when someone looks`() = testApplication {
        val queue = FakeQueue().apply { failing = true }
        app(InMemoryElectionsDataSource(), queue)
        val election = create(inOneHour)
        now = inOneHour
        assertFalse(client.get("/api/v1/elections/${election.id}").json().getValue("isOpen").jsonPrimitive.boolean)
    }

    @Test
    fun `Cloud Tasks gets a named task that posts to the close route with the secret, and a duplicate is fine`() = runTest {
        val requests = mutableListOf<Pair<String, JsonObject>>()
        var status = HttpStatusCode.OK
        val engine = MockEngine { request ->
            requests += request.url.toString() to Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            assertEquals("Bearer token", request.headers[HttpHeaders.Authorization])
            respond("{}", status)
        }
        val queue = CloudTasksCloseQueue(
            queuePath = "projects/p/locations/us-east1/queues/q",
            closeUrl = "https://api.example/api/v1/elections/close-scheduled",
            schedulerSecret = SECRET,
            client = HttpClient(engine),
            accessToken = { "token" },
        )
        val electionId = ElectionId()
        val at = Instant.parse("2027-01-01T00:00:02Z")
        queue.enqueue("close-x-1", electionId, at)

        val (url, body) = requests.single()
        assertEquals("https://cloudtasks.googleapis.com/v2/projects/p/locations/us-east1/queues/q/tasks", url)
        val task = body.getValue("task").jsonObject
        assertEquals("projects/p/locations/us-east1/queues/q/tasks/close-x-1", task.getValue("name").jsonPrimitive.content)
        assertEquals("2027-01-01T00:00:02Z", task.getValue("scheduleTime").jsonPrimitive.content)
        val http = task.getValue("httpRequest").jsonObject
        assertEquals("https://api.example/api/v1/elections/close-scheduled?electionId=${electionId.id}", http.getValue("url").jsonPrimitive.content)
        assertEquals("POST", http.getValue("httpMethod").jsonPrimitive.content)
        assertEquals(SECRET, http.getValue("headers").jsonObject.getValue("X-Scheduler-Secret").jsonPrimitive.content)

        status = HttpStatusCode.Conflict
        queue.enqueue("close-x-1", electionId, at) // Already exists: no error.
        status = HttpStatusCode.Forbidden
        assertFails { queue.enqueue("close-x-2", electionId, at) }
    }

    companion object {
        const val SECRET = "scheduler-secret"
        const val ADMIN = "admin:Admin"
    }
}
