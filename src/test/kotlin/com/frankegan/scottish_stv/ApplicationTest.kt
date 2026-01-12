package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.FirebaseAdmin
import com.frankegan.scottish_stv.data.MockAuthenticationDataSource
import com.frankegan.scottish_stv.data.MockElectionsDataSource
import com.frankegan.scottish_stv.plugins.configureFirebaseAuth
import com.frankegan.scottish_stv.plugins.configureRouting
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlin.test.Test
import kotlin.test.assertEquals

class ApplicationTest {

    @Test
    fun testRoot() = testApplication {
        application {
            configureFirebaseAuth(FirebaseAdmin)
            configureRouting(
                routePrefix = "/api/v1/",
                electionsDataSource = MockElectionsDataSource,
                authDataSource = MockAuthenticationDataSource
            )
        }
        client.get("/api/v1/").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals("Hello, 🌎!", bodyAsText())
        }
    }
}
