package com.frankegan.scottish_stv.data

import app.cash.sqldelight.ExecutableQuery
import com.frankegan.scottish_stv.model.Ballot
import com.frankegan.scottish_stv.model.BallotId
import com.frankegan.scottish_stv.model.BallotRanking
import com.frankegan.scottish_stv.model.BallotRankingId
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.CoroutineContext


/**
 * Created by @author frankegan on 5/21/25.
 */
class SqlDelightElectionsDataSource(private val database: Database) : ElectionsDataSource {

    override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
        return runQuery {
            database.ballotsQueries.getElectionBallots(electionId.id) { ballotId, rankingId, candidateId, ranking ->
                Ballot(
                    id = BallotId(ballotId),
                    rankings = listOf(
                        BallotRanking(
                            id = BallotRankingId(rankingId),
                            ballotId = BallotId(ballotId),
                            candidateId = CandidateId(candidateId),
                            rank = ranking,
                        )
                    ),
                )
            }.executeAsListOrThrowIfEmpty()
                .groupBy { ballot -> ballot.id }.values
                .fold(emptyList()) { acc, ballotGroup ->
                    acc + ballotGroup.reduce { sink, ballot ->
                        sink.copy(rankings = sink.rankings + ballot.rankings)
                    }
                }
        }
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> {
        return runQuery {
            database.electionsQueries.getElectionsForUser(userId.id) { electionId, electionName, electionIsOpen, administratorId, voterUserId, candidateId, candidateElectionId, candidateName ->
                Election(
                    id = ElectionId(electionId),
                    isOpen = electionIsOpen,
                    name = electionName,
                    administrators = setOf(UserId(administratorId)),
                    voters = voterUserId?.let { setOf(UserId(it)) }.orEmpty(),
                    candidates = setOf(
                        ElectionCandidate(
                            id = CandidateId(candidateId),
                            name = candidateName,
                            electionId = ElectionId(electionId),
                        )
                    ),
                )
            }.executeAsListOrThrowIfEmpty().groupBy { ballot -> ballot.id }.values.reduceByElection()
        }
    }

    override suspend fun getElectionById(electionId: ElectionId): Result<Election> {
        return runQuery {
            database.electionsQueries.getElectionById(electionId.id) { electionId, electionName, electionIsOpen, administratorId, voterUserId, candidateId, candidateElectionId, candidateName ->
                Election(
                    id = ElectionId(electionId),
                    isOpen = electionIsOpen,
                    name = electionName,
                    administrators = setOf(UserId(administratorId)),
                    voters = voterUserId?.let { setOf(UserId(it)) }.orEmpty(),
                    candidates = setOf(
                        ElectionCandidate(
                            id = CandidateId(candidateId),
                            name = candidateName,
                            electionId = ElectionId(electionId),
                        )
                    ),
                )
            }.executeAsListOrThrowIfEmpty()
                .groupBy { ballot -> ballot.id }.values
                .reduceByElection()
                .firstOrNull() ?: error("No election found for id: $electionId")
        }
    }

    override suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>> {
        return runQuery {
            database.candidatesQueries.getElectionCandidates(electionId.id) { candidateId, electionId, candidateName ->
                ElectionCandidate(
                    id = CandidateId(candidateId),
                    electionId = ElectionId(electionId),
                    name = candidateName,
                )
            }.executeAsListOrThrowIfEmpty()
        }
    }

    override suspend fun saveElection(election: Election) {
        runQuery {
            database.transaction {
                database.electionsQueries.insertElection(
                    id = election.id.id,
                    name = election.name,
                    isOpen = election.isOpen,
                )

                for (candidate in election.candidates) {
                    database.candidatesQueries.insertCandiddates(
                        candidate.id.id,
                        candidate.name,
                        election.id.id
                    )
                }

                for (admin in election.administrators) {
                    database.administratorsQueries.insertAdministrator(
                        UUID.randomUUID(),
                        admin.id,
                        election.id.id
                    )
                }
            }
        }
    }

    override suspend fun closeElection(electionId: ElectionId) {
        runQuery {
            database.electionsQueries.closeElection(electionId.id)
        }
    }

    override suspend fun saveUser(user: User) {
        runQuery {
            database.usersQueries.insertUser(user.id.id, user.name)
        }
    }

    override suspend fun saveUser(user: FirebaseUser) {
        runQuery {
            database.transaction {
                val newUser = User(name = user.displayName)
                database.usersQueries.insertUser(id = newUser.id.id, name = newUser.name)
                database.firebaseUsersQueries.insertFirebaseUser(firebaseId = user.id.id, userId = newUser.id.id)
            }
        }
    }

    override suspend fun getUser(userId: UserId): Result<User> {
        return runQuery {
            database.usersQueries.getUserByUserId(userId.id) { userId, userName ->
                User(
                    id = UserId(userId),
                    name = userName,
                )
            }.executeAsOneOrThrow()
        }
    }

    override suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User> {
        return runQuery {
            database.usersQueries.getUserByFirebaseId(firebaseUserId.id) { id, name ->
                User(
                    id = UserId(id),
                    name = name,
                )
            }.executeAsOneOrThrow()
        }
    }

    override suspend fun deleteUser(userId: UserId) {
        runQuery {
            database.usersQueries.deleteUser(userId.id)
        }
    }

    override suspend fun deleteElection(electionId: ElectionId) {
        runQuery {
            database.electionsQueries.deleteElection(electionId.id)
        }
    }

    override suspend fun saveRankVoteBallot(
        electionId: ElectionId,
        voterId: UserId,
        ballot: Ballot,
    ): Result<Unit> {
        return runQuery {
            database.transactionWithResult {
                val electionIsClosed = !database.electionsQueries.isElectionOpen(electionId.id).executeAsOneOrThrow()
                if (electionIsClosed) {
                    error("You cannot vote in a closed election.")
                }
                //Insert ballot
                database.ballotsQueries.insertBallot(id = ballot.id.id, electionId = electionId.id)
                //Insert candidate ranking for ballot
                for (ranking in ballot.rankings) {
                    database.ballotRankingsQueries.insertBallotRanking(
                        id = UUID.randomUUID(),
                        ballotId = ballot.id.id,
                        candidateId = ranking.candidateId.id,
                        ranking = ranking.rank,
                    )
                }

                database.votersQueries.insertVoter(
                    id = UUID.randomUUID(),
                    userId = voterId.id,
                    electionId = electionId.id,
                )
            }
        }
    }

    override suspend fun getVoters(electionId: ElectionId): Result<Map<FirebaseUserId, UserId>> {
        return runQuery {
            database.votersQueries.getVoters(electionId.id) { firebaseId, userId ->
                (FirebaseUserId(firebaseId) to UserId(userId))
            }.executeAsListOrThrowIfEmpty().toMap()
        }
    }
}

/**
 * A convenience method for executing blocking queries on `Dispatchers.IO` the result of the query is wrapped in a
 * `Result.Success` or `Result.Failure`.
 *
 * N.B. Never run a suspending function in [Database.transaction]! You can get deadlocking if the transaction resumes on
 * a new thread.
 */
private suspend inline fun <T> runQuery(
    context: CoroutineContext = Dispatchers.IO,
    crossinline block: () -> T,
): Result<T> {
    return withContext(context) {
        runCatching {
            block()
        }
    }
}

class EmptyResultSetException: Exception("Query result is empty.")

private fun <RowType: Any> ExecutableQuery<RowType>.executeAsOneOrThrow(): RowType {
    return executeAsOneOrNull() ?: throw EmptyResultSetException()
}

private fun <RowType: Any> ExecutableQuery<RowType>.executeAsListOrThrowIfEmpty(): List<RowType> {
    return executeAsList().also { if (it.isEmpty()) throw EmptyResultSetException() }
}