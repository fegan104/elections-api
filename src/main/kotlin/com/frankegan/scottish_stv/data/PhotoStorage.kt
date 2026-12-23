package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.PhotoId
import io.ktor.client.*
import io.ktor.client.engine.apache.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*

/** Where photo files are kept. */
interface PhotoStorage {
    suspend fun save(id: PhotoId, jpeg: ByteArray)

    /** Deletes the photo's file. Does nothing if it's already gone. */
    suspend fun delete(id: PhotoId)
}

/**
 * A Cloud Storage bucket that anyone can read a file from, if they know its name, and only the API
 * can write to (https://cloud.google.com/storage/docs/xml-api/overview). Browsers load photos
 * straight from the bucket, so showing one never wakes the API or the database. Authenticates as
 * the Cloud Run service's own account, which needs the Storage Object User role on the bucket.
 */
class CloudStoragePhotos(
    private val bucket: String,
    private val client: HttpClient = HttpClient(Apache),
    private val accessToken: suspend () -> String = ::googleAccessToken,
) : PhotoStorage {

    override suspend fun save(id: PhotoId, jpeg: ByteArray) {
        val response = client.put(url(id)) {
            bearerAuth(accessToken())
            // A photo's file never changes, but keep this short enough that deleting an abusive
            // photo from the bucket takes it off the site within a day.
            header(HttpHeaders.CacheControl, "public, max-age=86400")
            setBody(jpeg)
            contentType(ContentType.Image.JPEG)
        }
        if (!response.status.isSuccess()) {
            error("Cloud Storage refused photo ${id.id}: ${response.status} ${response.bodyAsText()}")
        }
    }

    override suspend fun delete(id: PhotoId) {
        val response = client.delete(url(id)) { bearerAuth(accessToken()) }
        if (!response.status.isSuccess() && response.status != HttpStatusCode.NotFound) {
            error("Cloud Storage couldn't delete photo ${id.id}: ${response.status} ${response.bodyAsText()}")
        }
    }

    private fun url(id: PhotoId) = "https://storage.googleapis.com/$bucket/${id.id}.jpg"
}
