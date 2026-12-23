package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.PhotoId
import com.frankegan.scottish_stv.model.UserId
import com.frankegan.scottish_stv.sqldelight.Database
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneOffset

/** Records who uploaded each photo and when, and which photos are in use. */
interface PhotosDataSource {
    suspend fun add(id: PhotoId, owner: UserId, at: Instant)

    suspend fun delete(id: PhotoId)

    /** How many photos everyone together has uploaded after [since]. */
    suspend fun countSince(since: Instant): Long

    /** How many photos [owner] has uploaded after [since]. */
    suspend fun countSince(since: Instant, owner: UserId): Long

    /** Which of [ids] were uploaded by [owner]. */
    suspend fun ownedBy(owner: UserId, ids: Set<PhotoId>): Set<PhotoId>

    /** Up to [limit] photos uploaded before [before] that no candidate or profile uses. */
    suspend fun unused(before: Instant, limit: Int): List<PhotoId>

    /** Sets or, with null, removes [user]'s profile photo. */
    suspend fun setProfilePhoto(user: UserId, id: PhotoId?)
}

class SqlDelightPhotosDataSource(private val database: Database) : PhotosDataSource {
    private val queries get() = database.photosQueries

    override suspend fun add(id: PhotoId, owner: UserId, at: Instant) = io {
        queries.insertPhoto(id = id.id, ownerId = owner.id, createdAt = at.atOffset(ZoneOffset.UTC))
        Unit
    }

    override suspend fun delete(id: PhotoId) = io {
        queries.deletePhoto(id.id)
        Unit
    }

    override suspend fun countSince(since: Instant): Long = io {
        queries.countPhotosSince(since.atOffset(ZoneOffset.UTC)).executeAsOne()
    }

    override suspend fun countSince(since: Instant, owner: UserId): Long = io {
        queries.countPhotosByOwnerSince(ownerId = owner.id, since = since.atOffset(ZoneOffset.UTC)).executeAsOne()
    }

    override suspend fun ownedBy(owner: UserId, ids: Set<PhotoId>): Set<PhotoId> = io {
        queries.getOwnedPhotos(ownerId = owner.id, ids = ids.map { it.id }).executeAsList().map { PhotoId(it) }.toSet()
    }

    override suspend fun unused(before: Instant, limit: Int): List<PhotoId> = io {
        queries.getUnusedPhotos(before = before.atOffset(ZoneOffset.UTC), limit = limit.toLong())
            .executeAsList().map { PhotoId(it) }
    }

    override suspend fun setProfilePhoto(user: UserId, id: PhotoId?) = io {
        database.usersQueries.setUserPhoto(photoId = id?.id, userId = user.id)
        Unit
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }
}
