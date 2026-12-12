package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*

/**
 * Created by @author frankegan on 3/22/23.
 */
class GetElections(
    private val electionsDataSource: ElectionsDataSource,
    private val getUser: GetUser = GetUser(electionsDataSource),
    private val closeElection: CloseElection = CloseElection(electionsDataSource),
) {

    suspend operator fun invoke(firebaseUser: FirebaseUser): Result<List<Election>> {
        return getUser(firebaseUser).flatMap { user ->
            electionsDataSource.getElectionsForUser(user.id)
        }.map { elections ->
            elections.map { closeElection.closeIfDue(it) }
        }
    }
}