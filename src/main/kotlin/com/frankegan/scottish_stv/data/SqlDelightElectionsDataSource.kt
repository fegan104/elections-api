package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.Ballot
import com.frankegan.scottish_stv.model.CandidateId
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionCandidate
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.frankegan.scottish_stv.model.User
import com.frankegan.scottish_stv.model.UserId
import com.frankegan.scottish_stv.model.reduceByElection
import com.frankegan.scottish_stv.sqldelight.Database
import com.frankegan.scottishstv.sqldelight.GetElectionById
import com.frankegan.scottishstv.sqldelight.GetElectionsForUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException


/**
 * Created by @author frankegan on 5/21/25.
 */
class SqlDelightElectionsDataSource(private val database: Database) : ElectionsDataSource {

    override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
        TODO("Not yet implemented")
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> {
        return runQuery {
            database.electionsQueries.getElectionsForUser(userId.id)
                .executeAsList()
                .map { it.toElection() }
                .groupBy { ballot -> ballot.id }.values
                .reduceByElection()
        }
    }

    override suspend fun getElectionById(electionId: ElectionId): Result<Election> {
        return runQuery {
            database.electionsQueries.getElectionById(electionId.id)
                .executeAsList()
                .map { it.toElection() }
                .groupBy { ballot -> ballot.id }.values
                .reduceByElection()
                .firstOrNull() ?: error("No election found for id: $electionId")
        }
    }

    override suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>> {
        TODO("Not yet implemented")
    }

    override suspend fun saveElection(election: Election) {
        TODO("Not yet implemented")
    }

    override suspend fun closeElection(electionId: ElectionId) {
        TODO("Not yet implemented")
    }

    override suspend fun saveUser(user: User) {
        TODO("Not yet implemented")
    }

    override suspend fun saveUser(user: FirebaseUser) {
        TODO("Not yet implemented")
    }

    override suspend fun getUser(userId: UserId): Result<User> {
        TODO("Not yet implemented")
    }

    override suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User> {
        TODO("Not yet implemented")
    }

    override suspend fun deleteUser(userId: UserId) {
        TODO("Not yet implemented")
    }

    override suspend fun deleteElection(electionId: ElectionId) {
        TODO("Not yet implemented")
    }

    override suspend fun saveRankVoteBallot(
        electionId: ElectionId,
        voterId: UserId,
        ballot: Ballot
    ) {
        TODO("Not yet implemented")
    }

    override suspend fun getVoters(electionId: ElectionId): Result<Map<FirebaseUserId, UserId>> {
        TODO("Not yet implemented")
    }
}

private suspend inline fun <T> runQuery(
    context: CoroutineContext = Dispatchers.IO,
    crossinline block: () -> T,
): Result<T> {
    return withContext(context) {
         try {
            Result.success(block())
        } catch(cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Throwable) {
            Result.failure(exception)
        }
    }
}

private fun GetElectionById.toElection(): Election {
    return Election(
        id = ElectionId(electionId),
        isOpen = electionIsOpen,
        name = electionName,
        administrators = setOf(UserId(administratorUserId)),
        candidates = setOf(
            ElectionCandidate(
                id = CandidateId(candidateId),
                name = candidateName,
                electionId = ElectionId(electionId),
            )
        ),
    )
}

private fun GetElectionsForUser.toElection(): Election {
    return Election(
        id = ElectionId(electionId),
        isOpen = electionIsOpen,
        name = electionName,
        administrators = setOf(UserId(administratorId)),
        candidates = setOf(
            ElectionCandidate(
                id = CandidateId(candidateId),
                name = candidateName,
                electionId = ElectionId(electionId),
            )
        ),
    )
}
