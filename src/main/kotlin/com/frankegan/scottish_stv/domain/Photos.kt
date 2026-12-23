package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.PhotoStorage
import com.frankegan.scottish_stv.data.PhotosDataSource
import com.frankegan.scottish_stv.model.PhotoId
import com.frankegan.scottish_stv.model.UserId
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/** The most photos one person can upload in 24 hours. */
internal const val MAX_PHOTOS_PER_USER_PER_DAY = 30

/**
 * The most photos everyone together can upload in 24 hours. This is the cost ceiling: even with
 * many throwaway accounts, uploads stay at a few megabytes a day.
 */
internal const val MAX_PHOTOS_PER_DAY = 500

/** How long an uploaded photo can go unused before it's deleted. */
private val UNUSED_PHOTO_LIFETIME: Duration = Duration.ofDays(1)

/** The most unused photos deleted during one upload, so nobody waits long for the cleanup. */
private const val CLEANUP_BATCH = 5

/**
 * Uploading photos of candidates and people. Only signed-in people can upload, up to a daily limit
 * each and in total, and what's stored is always our own small re-encoded JPEG (see [toThumbnail]).
 */
class Photos(
    private val photosDataSource: PhotosDataSource,
    /** Null when no bucket is configured, which turns uploading off. */
    private val storage: PhotoStorage?,
    private val clock: () -> Instant = Instant::now,
) {
    private val log = LoggerFactory.getLogger(Photos::class.java)

    /** Saves a photo for [user], who can then give it to a candidate. */
    suspend fun upload(user: UserId, image: ByteArray): PhotoId {
        val storage = storage ?: throw PhotosNotConfigured()
        val now = clock()
        val dayAgo = now - Duration.ofDays(1)
        if (photosDataSource.countSince(dayAgo, user) >= MAX_PHOTOS_PER_USER_PER_DAY) {
            throw PhotoLimitReached("You've uploaded $MAX_PHOTOS_PER_USER_PER_DAY photos today, which is the limit. Try again tomorrow.")
        }
        if (photosDataSource.countSince(dayAgo) >= MAX_PHOTOS_PER_DAY) {
            throw PhotoLimitReached("Too many photos have been uploaded today. Try again tomorrow.")
        }
        val jpeg = toThumbnail(image)
        val id = PhotoId()
        // The row goes in first: a file without a row would never be cleaned up.
        photosDataSource.add(id, user, now)
        storage.save(id, jpeg)
        deleteUnused(storage, now)
        return id
    }

    /** Saves a photo and makes it [user]'s profile photo. The one it replaces is cleaned up later. */
    suspend fun uploadProfilePhoto(user: UserId, image: ByteArray): PhotoId {
        val id = upload(user, image)
        photosDataSource.setProfilePhoto(user, id)
        return id
    }

    suspend fun removeProfilePhoto(user: UserId) = photosDataSource.setProfilePhoto(user, null)

    /** Which of [ids] were uploaded by [user]. */
    suspend fun ownedBy(user: UserId, ids: Set<PhotoId>): Set<PhotoId> = photosDataSource.ownedBy(user, ids)

    /**
     * Deletes photos that were replaced, removed, or uploaded for an election that was never saved.
     * Runs during uploads, so there's no scheduled job to pay for or keep the database awake.
     */
    private suspend fun deleteUnused(storage: PhotoStorage, now: Instant) {
        try {
            for (id in photosDataSource.unused(before = now - UNUSED_PHOTO_LIFETIME, limit = CLEANUP_BATCH)) {
                // The file goes first, so if that fails the row is still there for the next try.
                storage.delete(id)
                photosDataSource.delete(id)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // The upload itself worked. The next one tries again.
            log.warn("Couldn't delete unused photos", e)
        }
    }
}

/**
 * Checks that [user] uploaded every photo in [ids], except those [alreadyUsed] by the election, so
 * nobody can use another person's photo or one that has been deleted.
 */
internal suspend fun Photos?.requireUsable(
    ids: Collection<PhotoId>,
    user: UserId,
    alreadyUsed: Set<PhotoId> = emptySet(),
) {
    val new = ids.toSet() - alreadyUsed
    if (new.isEmpty()) return
    val owned = this?.ownedBy(user, new).orEmpty()
    if (!owned.containsAll(new)) {
        throw InvalidElection("A candidate's photo is no longer available. Add it again.")
    }
}
