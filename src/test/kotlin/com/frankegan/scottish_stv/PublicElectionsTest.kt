package com.frankegan.scottish_stv

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.data.SqlDelightElectionsDataSource
import com.frankegan.scottish_stv.model.AnonymousFirebaseUser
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

/** Public elections, where people vote without signing in, through the HTTP API against an in-memory database. */
class PublicElectionsTest {

    companion object {
        private lateinit var database: Database

        @BeforeAll
        @JvmStatic
        fun begin() {
            val driver = JdbcDataSource().apply {
                setURL("jdbc:h2:mem:public-elections;DB_CLOSE_DELAY=-1")
                user = "root"
                password = ""
            }.asJdbcDriver()
            driver.execute(null, "CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP;", 0)
            Database.Schema.create(driver)
            addMissingColumns(driver)
            database = Database(driver)
        }
    }

    /** Stands in for Firebase: the bearer token is "uid:display name", or "anon-uid" for an anonymous sign-in. */
    private fun ApplicationTestBuilder.app() = application {
        configureContentNegotiation()
        configureStatusPages()
        install(Authentication) {
            provider(FIREBASE_AUTH) {
                authenticate { context ->
                    val token = context.call.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
                    if (token != null && token.startsWith("anon-")) {
                        context.principal(AnonymousFirebaseUser(FirebaseUserId(token)))
                    } else if (token != null) {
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

    private class Created(val id: String, val candidates: Map<String, String>, val json: JsonObject)

    /** Creates an election as [admin] with extra JSON [settings], such as `"allowsAnonymous":true`. */
    private suspend fun ApplicationTestBuilder.createElection(admin: String, vararg settings: String): Created {
        val response = client.post("/api/v1/elections/create") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            val extra = settings.joinToString("") { ",$it" }
            setBody("""{"name":"Lunch","candidates":["Tacos","Pizza"],"numWinners":1$extra}""")
        }
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val election = response.json().obj
        val candidates = election.getValue("candidates").jsonArray.associate {
            it.obj.getValue("name").jsonPrimitive.content to it.obj.getValue("id").jsonPrimitive.content
        }
        return Created(election.getValue("id").jsonPrimitive.content, candidates, election)
    }

    private suspend fun ApplicationTestBuilder.vote(token: String, election: Created, candidate: String) =
        client.post("/api/v1/elections/vote?electionId=${election.id}") {
            signedInAs(token)
            contentType(ContentType.Application.Json)
            setBody("""[{"candidateId":"${election.candidates.getValue(candidate)}","rank":1}]""")
        }

    private suspend fun ApplicationTestBuilder.edit(admin: String, election: Created, vararg settings: String) =
        client.post("/api/v1/elections/edit?electionId=${election.id}") {
            signedInAs(admin)
            contentType(ContentType.Application.Json)
            val candidates = election.candidates.entries.joinToString(",") { (name, id) -> """{"id":"$id","name":"$name"}""" }
            val extra = settings.joinToString("") { ",$it" }
            setBody("""{"name":"Lunch","candidates":[$candidates],"numWinners":1$extra}""")
        }

    private suspend fun HttpResponse.errorCode() = json().obj.getValue("error").jsonPrimitive.content

    private fun JsonObject.flag(name: String) = getValue(name).jsonPrimitive.boolean

    @Test
    fun `anyone can vote once in a public election without an account`() = testApplication {
        app()
        val election = createElection("public-admin:Admin", """"allowsAnonymous":true""")
        assertTrue(client.get("/api/v1/elections/${election.id}").json().obj.flag("allowsAnonymous"))

        assertEquals(HttpStatusCode.OK, vote("anon-1", election, "Pizza").status)
        assertEquals(HttpStatusCode.OK, vote("anon-2", election, "Pizza").status)
        assertEquals(HttpStatusCode.OK, vote("public-voter:Pat", election, "Tacos").status)

        val again = vote("anon-1", election, "Tacos")
        assertEquals(HttpStatusCode.Conflict, again.status, again.bodyAsText())
        assertEquals("already_voted", again.errorCode())

        // The web app finds out that someone has voted by looking for their id among the voters.
        val me = client.get("/api/v1/users/authenticated") { signedInAs("anon-1") }
        assertEquals(HttpStatusCode.OK, me.status, me.bodyAsText())
        val voters = client.get("/api/v1/elections/${election.id}").json().obj.getValue("voters").jsonArray
        assertTrue(me.json().obj.getValue("id") in voters)

        val closed = client.post("/api/v1/elections/close?electionId=${election.id}") { signedInAs("public-admin:Admin") }
        assertEquals(3, closed.json().obj.getValue("voterCount").jsonPrimitive.int)
        val winners = closed.json().obj.getValue("voteCountingResponse").obj.getValue("winners").jsonArray
        assertEquals(listOf("Pizza"), winners.map { it.obj.getValue("candidate").obj.getValue("name").jsonPrimitive.content })
    }

    @Test
    fun `other elections refuse anonymous voters`() = testApplication {
        app()
        val signedInOnly = createElection("strict-admin:Admin")
        assertFalse(signedInOnly.json.flag("allowsAnonymous"))
        val refused = vote("anon-strict", signedInOnly, "Pizza")
        assertEquals(HttpStatusCode.Forbidden, refused.status, refused.bodyAsText())
        assertEquals("sign_in_required", refused.errorCode())

        // Invite-only wins if a request asks for both.
        val both = createElection("strict-admin:Admin", """"isPrivate":true""", """"allowsAnonymous":true""")
        assertFalse(both.json.flag("allowsAnonymous"))
        assertEquals("invite_only", vote("anon-strict", both, "Pizza").errorCode())
    }

    @Test
    fun `anonymous sign-ins can only vote`() = testApplication {
        app()
        val election = createElection("only-admin:Admin", """"allowsAnonymous":true""")
        val id = election.id
        val refused = listOf(
            client.get("/api/v1/elections") { signedInAs("anon-only") },
            client.post("/api/v1/elections/create") {
                signedInAs("anon-only")
                contentType(ContentType.Application.Json)
                setBody("""{"name":"Spam","candidates":["A"],"numWinners":1}""")
            },
            edit("anon-only", election),
            client.post("/api/v1/users/create") { signedInAs("anon-only") },
            client.post("/api/v1/photos") { signedInAs("anon-only") },
            client.post("/api/v1/users/photo") { signedInAs("anon-only") },
            client.get("/api/v1/elections/guest-voters?electionId=$id") { signedInAs("anon-only") },
            client.post("/api/v1/elections/close?electionId=$id") { signedInAs("anon-only") },
        )
        for (response in refused) {
            assertEquals(HttpStatusCode.Unauthorized, response.status, response.request.url.toString())
        }
    }

    @Test
    fun `public voting can be switched until someone votes`() = testApplication {
        app()
        val admin = "switch-admin:Admin"
        val election = createElection(admin)

        assertTrue(edit(admin, election, """"allowsAnonymous":true""").json().obj.flag("allowsAnonymous"))
        // A client that doesn't send the setting leaves it alone.
        assertTrue(edit(admin, election).json().obj.flag("allowsAnonymous"))
        // Making it invite-only turns it off, and it stays off afterwards.
        assertFalse(edit(admin, election, """"isPrivate":true""").json().obj.flag("allowsAnonymous"))
        assertFalse(edit(admin, election, """"isPrivate":false""").json().obj.flag("allowsAnonymous"))
        assertTrue(edit(admin, election, """"allowsAnonymous":true""").json().obj.flag("allowsAnonymous"))

        assertEquals(HttpStatusCode.OK, vote("anon-switch", election, "Pizza").status)
        val tooLate = edit(admin, election, """"allowsAnonymous":false""")
        assertEquals(HttpStatusCode.Conflict, tooLate.status, tooLate.bodyAsText())
        assertEquals("election_has_votes", tooLate.errorCode())
    }

    @Test
    fun `anonymous tokens are recognised by their sign-in provider`() {
        assertTrue(isAnonymousSignIn(mapOf("firebase" to mapOf("sign_in_provider" to "anonymous"))))
        assertFalse(isAnonymousSignIn(mapOf("firebase" to mapOf("sign_in_provider" to "google.com"))))
        assertFalse(isAnonymousSignIn(mapOf("firebase" to emptyMap<String, Any>())))
        assertFalse(isAnonymousSignIn(emptyMap()))
    }
}
