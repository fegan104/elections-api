package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.plugins.configureContentNegotiation
import com.frankegan.scottish_stv.plugins.configureFirebaseAuth
import com.frankegan.scottish_stv.plugins.configureRouting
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
        application {
            configureContentNegotiation()
            configureFirebaseAuth(NoOpAuthenticationDataSource)
            configureRouting("/api/v1", InMemoryElectionsDataSource(), NoOpAuthenticationDataSource)
        }
        val electionId = java.util.UUID.randomUUID()
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/elections/results?electionId=$electionId&numWinners=0").status)
        assertEquals(HttpStatusCode.BadRequest, client.get("/api/v1/elections/results?electionId=$electionId").status)
    }
}
