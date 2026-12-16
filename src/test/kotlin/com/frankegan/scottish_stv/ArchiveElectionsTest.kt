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
import java.util.UUID
import kotlin.test.*

/** Archiving hides an election from the elections list without changing anything else about it. */
class ArchiveElectionsTest {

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

    private suspend fun ApplicationTestBuilder.create(name: String): JsonObject {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(ADMIN)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"$name","numWinners":1,"candidates":["Ada","Grace"]}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json()
    }

    private suspend fun ApplicationTestBuilder.post(path: String, id: String, token: String = ADMIN) =
        client.post("/api/v1/elections/$path?electionId=$id") { signedInAs(token) }

    private suspend fun ApplicationTestBuilder.myElections(): List<JsonObject> =
        Json.parseToJsonElement(client.get("/api/v1/elections") { signedInAs(ADMIN) }.bodyAsText())
            .jsonArray.map { it.jsonObject }

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject
    private val JsonObject.id get() = getValue("id").jsonPrimitive.content
    private val JsonObject.isArchived get() = getValue("isArchived").jsonPrimitive.boolean

    @Test
    fun `new elections are not archived`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("Board")
        assertFalse(election.isArchived)
        assertFalse(client.get("/api/v1/elections/${election.id}").json().isArchived)
    }

    @Test
    fun `an administrator archives and unarchives an election`() = testApplication {
        app(InMemoryElectionsDataSource())
        val old = create("Old board")
        val current = create("Board")

        val archived = post("archive", old.id)
        assertEquals(HttpStatusCode.OK, archived.status, archived.bodyAsText())
        assertTrue(archived.json().isArchived)
        // The list still has it, marked, so the app can show it under Archived.
        val list = myElections().associate { it.id to it.isArchived }
        assertEquals(mapOf(old.id to true, current.id to false), list)
        assertTrue(client.get("/api/v1/elections/${old.id}").json().isArchived)

        val unarchived = post("unarchive", old.id)
        assertEquals(HttpStatusCode.OK, unarchived.status)
        assertFalse(unarchived.json().isArchived)
        assertTrue(myElections().none { it.isArchived })
    }

    @Test
    fun `archiving twice is harmless`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("Board")
        assertEquals(HttpStatusCode.OK, post("archive", election.id).status)
        assertEquals(HttpStatusCode.OK, post("archive", election.id).status)
        assertTrue(myElections().single().isArchived)
    }

    @Test
    fun `an archived open election can still be voted in`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("Board")
        post("archive", election.id)
        val candidateId = election.getValue("candidates").jsonArray.first().jsonObject.getValue("id").jsonPrimitive.content
        val vote = client.post("/api/v1/elections/vote?electionId=${election.id}") {
            signedInAs(VOTER)
            contentType(ContentType.Application.Json)
            setBody("""[{"candidateId":"$candidateId","rank":1}]""")
        }
        assertEquals(HttpStatusCode.OK, vote.status, vote.bodyAsText())
    }

    @Test
    fun `only an administrator can archive`() = testApplication {
        app(InMemoryElectionsDataSource())
        val election = create("Board")
        assertEquals(HttpStatusCode.Forbidden, post("archive", election.id, token = VOTER).status)
        assertEquals(HttpStatusCode.Forbidden, post("unarchive", election.id, token = VOTER).status)
        assertEquals(HttpStatusCode.Unauthorized, client.post("/api/v1/elections/archive?electionId=${election.id}").status)
        assertFalse(myElections().single().isArchived)
    }

    @Test
    fun `archiving an unknown election is a 404`() = testApplication {
        app(InMemoryElectionsDataSource())
        create("Board")
        assertEquals(HttpStatusCode.NotFound, post("archive", UUID.randomUUID().toString()).status)
        assertEquals(HttpStatusCode.BadRequest, post("archive", "not-an-id").status)
    }

    companion object {
        const val ADMIN = "admin:Admin"
        const val VOTER = "voter:Voter"
    }
}
