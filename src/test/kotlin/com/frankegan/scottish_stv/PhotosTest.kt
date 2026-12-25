package com.frankegan.scottish_stv

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.domain.*
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.plugins.*
import com.frankegan.scottish_stv.sqldelight.Database
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.install
import io.ktor.server.auth.*
import io.ktor.server.testing.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.h2.jdbcx.JdbcDataSource
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.*

/** Uploading profile and candidate photos, and what stops people abusing it. */
class PhotosTest {

    private var now: Instant = Instant.now()
    private val elections = InMemoryElectionsDataSource()
    private val records = InMemoryPhotosDataSource()
    private val storage = InMemoryPhotoStorage()

    private fun ApplicationTestBuilder.app(storage: PhotoStorage? = this@PhotosTest.storage) = application {
        configureContentNegotiation()
        configureStatusPages()
        install(Authentication) {
            provider(FIREBASE_AUTH) {
                authenticate { context ->
                    val token = context.call.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
                    if (token != null) context.principal(FirebaseUser(FirebaseUserId(token), token))
                }
            }
        }
        configureRouting(
            "/api/v1",
            elections,
            NoOpAuthenticationDataSource,
            photos = Photos(records, storage, clock = { now }),
        )
    }

    private suspend fun ApplicationTestBuilder.upload(
        image: ByteArray,
        path: String = "photos",
        user: String? = "ada",
    ) = client.post("/api/v1/$path") {
        if (user != null) header(HttpHeaders.Authorization, "Bearer $user")
        contentType(ContentType.Image.JPEG)
        setBody(image)
    }

    private suspend fun ApplicationTestBuilder.postElection(path: String, candidates: String, user: String = "ada") =
        client.post("/api/v1/elections/$path") {
            header(HttpHeaders.Authorization, "Bearer $user")
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Board","numWinners":1,"candidates":[$candidates]}""")
        }

    private suspend fun HttpResponse.json() = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private suspend fun HttpResponse.photoId() = PhotoId(UUID.fromString(json().text("id")))

    private suspend fun assertRefused(response: HttpResponse, status: HttpStatusCode, code: String) {
        assertEquals(status, response.status, response.bodyAsText())
        assertEquals(code, response.json().text("error"))
    }

    // ---- What gets stored ----

    @Test
    fun `an upload is stored as a small square JPEG cropped to the middle`() = testApplication {
        app()
        // Red, blue, red thirds: the middle square is all blue.
        val wide = BufferedImage(900, 300, BufferedImage.TYPE_INT_RGB).paint {
            color = Color.RED; fillRect(0, 0, 900, 300)
            color = Color.BLUE; fillRect(300, 0, 300, 300)
        }
        val response = upload(wide.encoded("jpeg"))
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())

        val file = storage.files.getValue(response.photoId())
        assertContentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), file.copyOf(2))
        val stored = ImageIO.read(file.inputStream())
        assertEquals(256 to 256, stored.width to stored.height)
        for (x in listOf(8, 128, 247)) {
            val pixel = Color(stored.getRGB(x, 128))
            assertTrue(pixel.blue > 200 && pixel.red < 60, "pixel at $x is $pixel")
        }
    }

    @Test
    fun `transparent parts of a PNG become white and small photos aren't enlarged`() {
        val clear = BufferedImage(100, 60, BufferedImage.TYPE_INT_ARGB)
        val stored = ImageIO.read(toThumbnail(clear.encoded("png")).inputStream())
        assertEquals(60 to 60, stored.width to stored.height)
        assertEquals(Color.WHITE, Color(stored.getRGB(30, 30)))
    }

    @Test
    fun `nothing hidden in an upload is kept`() {
        val secret = "GPS 42.3601,-71.0589 <script>"
        val stored = toThumbnail(photo() + secret.toByteArray())
        assertFalse(String(stored, Charsets.ISO_8859_1).contains("GPS"))
    }

    // ---- What's turned away ----

    @Test
    fun `only signed-in people can upload`() = testApplication {
        app()
        assertRefused(upload(photo(), user = null), HttpStatusCode.Unauthorized, "not_signed_in")
        assertRefused(upload(photo(), "users/photo", user = null), HttpStatusCode.Unauthorized, "not_signed_in")
        assertTrue(storage.files.isEmpty())
    }

    @Test
    fun `files that aren't JPEG or PNG photos are turned away`() = testApplication {
        app()
        val gif = BufferedImage(10, 10, BufferedImage.TYPE_BYTE_INDEXED).encoded("gif")
        val damaged = photo().let { it.copyOf(it.size / 20) }
        for (bad in listOf(ByteArray(0), "<svg onload='alert(1)'/>".toByteArray(), gif, damaged)) {
            assertRefused(upload(bad), HttpStatusCode.BadRequest, "invalid_photo")
        }
        assertTrue(storage.files.isEmpty() && records.rows.isEmpty())
    }

    @Test
    fun `photos that are too large in bytes or pixels are turned away`() = testApplication {
        app()
        assertRefused(upload(ByteArray(MAX_PHOTO_BYTES + 1)), HttpStatusCode.BadRequest, "invalid_photo")
        // Blank, so only a few KB, but it would unpack to far more.
        val huge = BufferedImage(5000, 5000, BufferedImage.TYPE_BYTE_BINARY).encoded("png")
        assertTrue(huge.size < MAX_PHOTO_BYTES)
        assertRefused(upload(huge), HttpStatusCode.BadRequest, "invalid_photo")
    }

    @Test
    fun `each person has a daily limit`() = testApplication {
        app()
        repeat(MAX_PHOTOS_PER_USER_PER_DAY) { assertEquals(HttpStatusCode.Created, upload(photo()).status) }
        assertRefused(upload(photo()), HttpStatusCode.TooManyRequests, "photo_limit_reached")
        assertRefused(upload(photo(), "users/photo"), HttpStatusCode.TooManyRequests, "photo_limit_reached")
        assertEquals(HttpStatusCode.Created, upload(photo(), user = "grace").status)

        now += Duration.ofHours(25)
        assertEquals(HttpStatusCode.Created, upload(photo()).status)
    }

    @Test
    fun `everyone together has a daily limit`() = testApplication {
        app()
        repeat(MAX_PHOTOS_PER_DAY) { records.add(PhotoId(), UserId(), now) }
        assertRefused(upload(photo()), HttpStatusCode.TooManyRequests, "photo_limit_reached")
        assertTrue(storage.files.isEmpty())
    }

    @Test
    fun `without a bucket uploads answer 503`() = testApplication {
        app(storage = null)
        assertRefused(upload(photo()), HttpStatusCode.ServiceUnavailable, "photos_not_configured")
    }

    // ---- Cleaning up ----

    @Test
    fun `photos unused for a day are deleted by a later upload`() = testApplication {
        app()
        val kept = upload(photo()).photoId().also { records.used += it }
        val profile = upload(photo(), "users/photo").photoId()
        val replaced = upload(photo()).photoId()
        now += Duration.ofHours(23)
        val recent = upload(photo()).photoId()
        assertTrue(replaced in storage.files)

        now += Duration.ofHours(2)
        val latest = upload(photo()).photoId()
        assertEquals(setOf(kept, profile, recent, latest), storage.files.keys)
        assertEquals(storage.files.keys, records.rows.keys)
    }

    @Test
    fun `a failed upload still counts and is cleaned up later`() = testApplication {
        app()
        storage.broken = true
        assertEquals(HttpStatusCode.InternalServerError, upload(photo()).status)
        assertEquals(1, records.rows.size)

        storage.broken = false
        now += Duration.ofHours(25)
        val id = upload(photo()).photoId()
        assertEquals(setOf(id), records.rows.keys)
    }

    // ---- Using photos ----

    @Test
    fun `a profile photo can be set, replaced and removed`() = testApplication {
        app()
        upload(photo(), "users/photo")
        val second = upload(photo(), "users/photo").photoId()
        assertEquals(listOf(second), records.profilePhotos.values.toList())

        val removed = client.delete("/api/v1/users/photo") { header(HttpHeaders.Authorization, "Bearer ada") }
        assertEquals(HttpStatusCode.NoContent, removed.status)
        assertTrue(records.profilePhotos.isEmpty())
    }

    @Test
    fun `candidates keep their photos when created, read and edited`() = testApplication {
        app()
        val photo = upload(photo()).photoId().id
        val created = postElection("create", """{"name":"Ada","photoId":"$photo"},{"name":"Grace"}""")
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        val id = created.json().text("id")

        fun JsonObject.photoOf(name: String) = getValue("candidates").jsonArray.map { it.jsonObject }
            .first { it.text("name") == name }["photoId"]?.jsonPrimitive?.contentOrNull

        val read = client.get("/api/v1/elections/$id").json()
        assertEquals(photo.toString(), read.photoOf("Ada"))
        assertNull(read.photoOf("Grace"))

        val replacement = upload(photo()).photoId().id
        val edited = postElection(
            "edit?electionId=$id",
            """{"name":"Ada","photoId":"$photo"},{"name":"Grace","photoId":"$replacement"}""",
        )
        assertEquals(HttpStatusCode.OK, edited.status, edited.bodyAsText())
        assertEquals(replacement.toString(), edited.json().photoOf("Grace"))

        val cleared = postElection("edit?electionId=$id", """{"name":"Ada"},{"name":"Grace"}""")
        assertNull(cleared.json().photoOf("Ada"))
    }

    @Test
    fun `another person's photo or one that doesn't exist can't be used`() = testApplication {
        app()
        val theirs = upload(photo(), user = "grace").photoId().id
        for (id in listOf(theirs, UUID.randomUUID())) {
            assertRefused(
                postElection("create", """{"name":"Ada","photoId":"$id"}"""),
                HttpStatusCode.BadRequest, "invalid_election",
            )
        }
        val election = postElection("create", """{"name":"Ada"}""").json().text("id")
        assertRefused(
            postElection("edit?electionId=$election", """{"name":"Ada","photoId":"$theirs"}"""),
            HttpStatusCode.BadRequest, "invalid_election",
        )
    }

    // ---- The bucket ----

    @Test
    fun `the bucket client saves and deletes files as the API's account`() = runTest {
        val requests = mutableListOf<HttpRequestData>()
        var status = HttpStatusCode.OK
        val engine = MockEngine { request -> requests += request; respond("", status) }
        val bucket = CloudStoragePhotos("photos-bucket", HttpClient(engine)) { "token" }
        val id = PhotoId()

        bucket.save(id, byteArrayOf(1, 2, 3))
        with(requests.single()) {
            assertEquals(HttpMethod.Put, method)
            assertEquals("https://storage.googleapis.com/photos-bucket/${id.id}.jpg", url.toString())
            assertEquals("Bearer token", headers[HttpHeaders.Authorization])
            assertEquals("public, max-age=86400", headers[HttpHeaders.CacheControl])
            assertEquals("image/jpeg", (body.contentType ?: headers[HttpHeaders.ContentType]).toString())
            assertContentEquals(byteArrayOf(1, 2, 3), body.toByteArray())
        }

        status = HttpStatusCode.NotFound
        bucket.delete(id) // already gone, which is fine
        assertEquals(HttpMethod.Delete, requests.last().method)
        status = HttpStatusCode.Forbidden
        assertFailsWith<IllegalStateException> { bucket.save(id, byteArrayOf(1)) }
        assertFailsWith<IllegalStateException> { bucket.delete(id) }
    }

    // ---- The database ----

    @Test
    fun `the database tracks owners, dates and which photos are in use`() = runTest {
        val driver = JdbcDataSource().apply {
            setURL("jdbc:h2:mem:photos-${System.nanoTime()};DB_CLOSE_DELAY=-1")
            user = "root"
            password = ""
        }.asJdbcDriver()
        driver.execute(null, "CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP;", 0)
        // Tables as they were before photos, so this also covers updating an existing database.
        driver.execute(null, "CREATE TABLE Users (id uuid NOT NULL PRIMARY KEY, name varchar NOT NULL)", 0)
        Database.Schema.create(driver)
        driver.execute(null, "ALTER TABLE Candidates DROP COLUMN photoId", 0)
        repeat(2) { addMissingColumns(driver) }
        val database = Database(driver)
        val photos = SqlDelightPhotosDataSource(database)
        val elections = SqlDelightElectionsDataSource(database)

        val ada = User(name = "Ada").also { elections.saveUser(it) }
        val grace = User(name = "Grace").also { elections.saveUser(it) }
        val start = Instant.parse("2026-12-01T00:00:00Z")
        val (candidate, profile, unused) = List(3) { PhotoId() }
        photos.add(candidate, ada.id, start)
        photos.add(profile, ada.id, start.plusSeconds(10))
        photos.add(unused, grace.id, start.plusSeconds(20))

        assertEquals(2, photos.countSince(start.plusSeconds(5)))
        assertEquals(1, photos.countSince(start.plusSeconds(5), ada.id))
        assertEquals(setOf(candidate), photos.ownedBy(ada.id, setOf(candidate, unused, PhotoId())))

        val electionId = ElectionId()
        val withPhoto = ElectionCandidate(electionId = electionId, name = "Ada", photoId = candidate)
        val without = ElectionCandidate(electionId = electionId, name = "Grace")
        elections.saveElection(
            Election(id = electionId, name = "Board", administrators = setOf(ada.id), candidates = setOf(withPhoto, without))
        )
        photos.setProfilePhoto(ada.id, profile)
        assertEquals(setOf(withPhoto, without), elections.getElectionById(electionId).getOrThrow().candidates)
        assertEquals(setOf(withPhoto, without), elections.getElectionsForUser(ada.id).getOrThrow().single().candidates)
        assertEquals(setOf(withPhoto, without), elections.getElectionCandidates(electionId).getOrThrow().toSet())

        val later = start.plusSeconds(60)
        assertEquals(listOf(unused), photos.unused(later, 5))
        assertEquals(emptyList(), photos.unused(start.plusSeconds(20), 5))
        photos.delete(unused)
        assertEquals(emptyList(), photos.unused(later, 5))

        // Taking the photos off again leaves both unused, oldest first.
        elections.updateElection(
            electionId, "Board", 1, null, isPrivate = false, showVoters = true, allowsAnonymous = false,
            candidates = listOf(withPhoto.copy(photoId = null), without), detailsChanged = true,
        ).getOrThrow()
        photos.setProfilePhoto(ada.id, null)
        assertEquals(listOf(candidate, profile), photos.unused(later, 5))
        assertEquals(listOf(candidate), photos.unused(later, 1))
    }

    private fun photo() = BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB).paint {
        color = Color.GREEN; fillOval(50, 50, 400, 400)
    }.encoded("jpeg")

    private fun BufferedImage.paint(draw: java.awt.Graphics2D.() -> Unit) = apply { createGraphics().draw() }

    private fun BufferedImage.encoded(format: String): ByteArray =
        ByteArrayOutputStream().also { assertTrue(ImageIO.write(this, format, it)) }.toByteArray()
}
