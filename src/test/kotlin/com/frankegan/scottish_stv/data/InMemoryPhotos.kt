package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.PhotoId
import com.frankegan.scottish_stv.model.UserId
import java.time.Instant

/** Photo records in memory. Tests say which photos are in use by adding them to [used]. */
class InMemoryPhotosDataSource : PhotosDataSource {
    data class Row(val owner: UserId, val at: Instant)

    val rows = mutableMapOf<PhotoId, Row>()
    val used = mutableSetOf<PhotoId>()
    val profilePhotos = mutableMapOf<UserId, PhotoId>()

    override suspend fun add(id: PhotoId, owner: UserId, at: Instant) {
        rows[id] = Row(owner, at)
    }

    override suspend fun delete(id: PhotoId) {
        rows -= id
    }

    override suspend fun countSince(since: Instant) = rows.values.count { it.at > since }.toLong()

    override suspend fun countSince(since: Instant, owner: UserId) =
        rows.values.count { it.at > since && it.owner == owner }.toLong()

    override suspend fun ownedBy(owner: UserId, ids: Set<PhotoId>) = ids.filter { rows[it]?.owner == owner }.toSet()

    override suspend fun unused(before: Instant, limit: Int) =
        rows.filter { (id, row) -> row.at < before && id !in used && id !in profilePhotos.values }.keys.take(limit)

    override suspend fun setProfilePhoto(user: UserId, id: PhotoId?) {
        if (id == null) profilePhotos -= user else profilePhotos[user] = id
    }
}

class InMemoryPhotoStorage : PhotoStorage {
    val files = mutableMapOf<PhotoId, ByteArray>()
    var broken = false

    override suspend fun save(id: PhotoId, jpeg: ByteArray) {
        if (broken) error("storage is down")
        files[id] = jpeg
    }

    override suspend fun delete(id: PhotoId) {
        if (broken) error("storage is down")
        files -= id
    }
}
