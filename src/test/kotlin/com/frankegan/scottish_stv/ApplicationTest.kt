package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.plugins.configureContentNegotiation
import com.frankegan.scottish_stv.plugins.configureFirebaseAuth
import com.frankegan.scottish_stv.plugins.configureRouting
import com.frankegan.scottish_stv.plugins.configureStatusPages
import com.frankegan.scottish_stv.plugins.configureCors
import kotlinx.serialization.json.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.server.testing.*
import kotlin.test.*
import io.ktor.http.*

class ApplicationTest {

    @Test
    fun testRoot() = testApplication {
        // Install the plugins and routes without module(), which needs Postgres and Firebase credentials.
        application {
            configureContentNegotiation()
            configureFirebaseAuth(NoOpAuthenticationDataSource)
            configureRouting("/api/v1", InMemoryElectionsDataSource(), NoOpAuthenticationDataSource)
        }
        client.get("/api/v1/").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("Hello, 🌎!", bodyAsText())
        }
    }

    @Test
    fun `results need at least one seat`() = testApplication {
        app(InMemoryElectionsDataSource())
        val electionId = java.util.UUID.randomUUID()
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/elections/results?electionId=$electionId&numWinners=0").status)
        // Without a number of seats the election decides, and there is no such election.
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/elections/results?electionId=$electionId").status)
    }

    private fun ApplicationTestBuilder.app(dataSource: InMemoryElectionsDataSource) = application {
        configureContentNegotiation()
        configureStatusPages()
        configureFirebaseAuth(NoOpAuthenticationDataSource)
        configureRouting("/api/v1", dataSource, NoOpAuthenticationDataSource)
    }

    @Test
    fun `an election is never cached, so closing it shows up straight away`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val electionId = dataSource.election(listOf("A", "B"), ballots = emptyList(), isOpen = true)
        app(dataSource)
        client.get("/api/v1/elections/${electionId.id}").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("no-store", headers[HttpHeaders.CacheControl])
        }
    }

    @Test
    fun `unknown and malformed election ids get a 404 and a 400 with an error code`() = testApplication {
        app(InMemoryElectionsDataSource())
        client.get("/api/v1/elections/${java.util.UUID.randomUUID()}").apply {
            assertEquals(HttpStatusCode.NotFound, status)
            assertTrue(bodyAsText().contains("\"error\":\"election_not_found\""), bodyAsText())
        }
        client.get("/api/v1/elections/not-a-uuid").apply {
            assertEquals(HttpStatusCode.BadRequest, status)
            assertTrue(bodyAsText().contains("\"error\":\"invalid_request\""), bodyAsText())
        }
    }

    @Test
    fun `open results are not cached and closed ones are`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val open = dataSource.election(listOf("A", "B"), ballots = listOf(listOf("A")), isOpen = true, numWinners = 1)
        val closed = dataSource.election(listOf("A", "B"), ballots = listOf(listOf("A")), isOpen = false, numWinners = 1)
        app(dataSource)
        assertEquals("no-store", client.get("/api/v1/elections/results?electionId=${open.id}").headers[HttpHeaders.CacheControl])
        assertEquals(
            "public, max-age=604800",
            client.get("/api/v1/elections/results?electionId=${closed.id}").headers[HttpHeaders.CacheControl],
        )
    }

    @Test
    fun `an election with stored seats ignores the number of seats in the request`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val electionId = dataSource.election(
            listOf("A", "B", "C"),
            ballots = listOf(listOf("A"), listOf("B"), listOf("C"), listOf("A")),
            numWinners = 2,
        )
        app(dataSource)
        val body = client.get("/api/v1/elections/results?electionId=${electionId.id}&numWinners=1").bodyAsText()
        val winners = Json.parseToJsonElement(body).jsonObject["voteCountingResponse"]!!.jsonObject["winners"]!!.jsonArray
        assertEquals(2, winners.size)
    }

    @Test
    fun `older elections without stored seats still need numWinners`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val electionId = dataSource.election(listOf("A", "B"), ballots = listOf(listOf("A")))
        app(dataSource)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/elections/results?electionId=${electionId.id}").status)
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/elections/results?electionId=${electionId.id}&numWinners=1").status)
    }

    @Test
    fun `error responses still carry CORS headers so the web app can read them`() = testApplication {
        application {
            configureContentNegotiation()
            configureStatusPages()
            configureFirebaseAuth(NoOpAuthenticationDataSource)
            configureRouting("/api/v1", InMemoryElectionsDataSource(), NoOpAuthenticationDataSource)
            configureCors()
        }
        client.get("/api/v1/elections/${java.util.UUID.randomUUID()}") {
            header(HttpHeaders.Origin, "https://elections.frankegan.com")
        }.apply {
            assertEquals(HttpStatusCode.NotFound, status)
            assertEquals("https://elections.frankegan.com", headers[HttpHeaders.AccessControlAllowOrigin])
        }
    }
}
