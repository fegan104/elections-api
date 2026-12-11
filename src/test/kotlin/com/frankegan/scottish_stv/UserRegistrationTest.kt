package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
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
import kotlin.test.*

/**
 * People who sign in with Google never fill in the sign-up form, so the API registers any signed-in
 * Firebase user on their first request.
 */
class UserRegistrationTest {

    /** Stands in for Firebase: the bearer token is "uid:display name". */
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
        configureRouting("/api/v1", dataSource, NoOpAuthenticationDataSource)
    }

    private fun HttpRequestBuilder.signedInAs(token: String) = header(HttpHeaders.Authorization, "Bearer $token")

    @Test
    fun `a new Google user can create an election without signing up first`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource)
        val response = client.post("/api/v1/elections/create") {
            signedInAs("google-uid:Ada Lovelace")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Lunch","candidates":["Tacos","Pizza"],"numWinners":1}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        assertEquals("Ada Lovelace", dataSource.users.getValue(FirebaseUserId("google-uid")).name)

        val elections = client.get("/api/v1/elections") { signedInAs("google-uid:Ada Lovelace") }
        assertEquals(HttpStatusCode.OK, elections.status)
        assertEquals(1, Json.parseToJsonElement(elections.bodyAsText()).jsonArray.size)
    }

    @Test
    fun `a new user is registered when the app first asks who they are`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource)
        val first = client.get("/api/v1/users/authenticated") { signedInAs("uid-1:") }
        assertEquals(HttpStatusCode.OK, first.status)
        val second = client.get("/api/v1/users/authenticated") { signedInAs("uid-1:") }
        assertEquals(first.bodyAsText(), second.bodyAsText())
        assertEquals(1, dataSource.users.size)
    }

    @Test
    fun `a new Google user can vote`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        val electionId = dataSource.election(listOf("A", "B"), ballots = emptyList(), isOpen = true)
        val a = dataSource.candidateId(electionId, "A")
        app(dataSource)
        val response = client.post("/api/v1/elections/vote?electionId=${electionId.id}") {
            signedInAs("voter:Grace Hopper")
            contentType(ContentType.Application.Json)
            setBody("""[{"candidateId":"${a.id}","rank":1}]""")
        }
        assertNotEquals(HttpStatusCode.Unauthorized, response.status, response.bodyAsText())
        assertTrue(FirebaseUserId("voter") in dataSource.users)
    }

    @Test
    fun `signing up after already being registered returns the same user instead of a conflict`() = testApplication {
        val dataSource = InMemoryElectionsDataSource()
        app(dataSource)
        // The elections list can load (and register the user) before the sign-up form's call lands.
        val registered = client.get("/api/v1/users/authenticated") { signedInAs("uid-2:") }
        val signUp = client.post("/api/v1/users/create") { signedInAs("uid-2:") }
        assertEquals(HttpStatusCode.OK, signUp.status)
        assertEquals(registered.bodyAsText(), signUp.bodyAsText())
    }

    @Test
    fun `requests without a token are still turned away`() = testApplication {
        app(InMemoryElectionsDataSource())
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/users/authenticated").status)
    }
}
