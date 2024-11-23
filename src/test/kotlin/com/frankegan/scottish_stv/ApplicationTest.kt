package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.MockElectionsDataSource
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.server.testing.*
import kotlin.test.*
import io.ktor.http.*
import com.frankegan.scottish_stv.plugins.*

class ApplicationTest {
    private val electionDataSource = MockElectionsDataSource

    @Test
    fun testRoot() = testApplication {
        application {
            connectToPostgres(true)
            configureContentNegotiation()
            configureFirebaseAuth()
            configureRouting(electionDataSource)
        }
        client.get("/").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("Hello, 🌎!", bodyAsText())
        }
    }
}
