package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*

/**
 * Created by @author frankegan on 3/22/23.
 */
class GetElections(private val electionsDataSource: ElectionsDataSource) {

    suspend operator fun invoke(firebaseUserId: FirebaseUserId): Result<List<Election>> {
        return electionsDataSource.getUser(firebaseUserId).flatMap { user ->
            electionsDataSource.getElectionsForUser(user.id)
        }
    }
}