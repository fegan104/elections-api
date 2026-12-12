package com.frankegan.scottish_stv.data

import app.cash.sqldelight.ExecutableQuery
import com.frankegan.scottish_stv.domain.AlreadyVoted
import com.frankegan.scottish_stv.domain.ElectionClosed
import com.frankegan.scottish_stv.domain.ElectionHasVotes
import com.frankegan.scottish_stv.domain.ElectionNotFound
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
import com.frankegan.scottish_stv.model.VoteCountingResponse
import com.frankegan.scottish_stv.model.reduceByBallot
import com.frankegan.scottish_stv.model.reduceByElection
import com.frankegan.scottish_stv.model.reduceToElection
import com.frankegan.scottish_stv.sqldelight.Database
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.sql.SQLException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.coroutines.CoroutineContext


/**
 * A [ElectionsDataSource] that uses SqlDelight to interact with a Postgres database.
 */
class SqlDelightElectionsDataSource(private val database: Database) : ElectionsDataSource {

    override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
        return runQuery {
            database.ballotsQueries.getElectionBallots(electionId.id).executeAsListOrThrowIfEmpty().map { row ->
                Ballot(
                    id = BallotId(row.ballotId),
                    rankings = listOf(
                        BallotRanking(
                            id = BallotRankingId(row.ballotRankingId),
                            ballotId = BallotId(row.ballotId),
                            candidateId = CandidateId(row.ballotRankingCandidateId),
                            rank = row.ranking,
                        )
                    ),
                )
            }.groupBy { ballot ->
                ballot.id
            }.values.reduceByBallot()
        }
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> {
        return runQuery {
            database.electionsQueries.getElectionsForUser(userId.id).executeAsListOrThrowIfEmpty().map { row ->
                Election(
                    id = ElectionId(row.electionId),
                    isOpen = row.electionIsOpen,
                    name = row.electionName,
                    createdAt = row.createdAt.toInstant(),
                    numWinners = row.numWinners,
                    closesAt = row.closesAt?.toInstant(),
                    administrators = setOf(UserId(row.administratorUserId)),
                    voters = row.voterUserId?.let { setOf(UserId(it)) }.orEmpty(),
                    candidates = setOf(
                        ElectionCandidate(
                            id = CandidateId(row.candidateId),
                            name = row.candidateName,
                            electionId = ElectionId(row.electionId),
                            description = row.candidateDescription,
                        )
                    ),
                )
            }.groupBy { election ->
                election.id
            }.values.reduceByElection()
        }
    }

    override suspend fun getElectionById(electionId: ElectionId): Result<Election> {
        return runQuery {
            database.electionsQueries.getElectionById(electionId.id).executeAsListOrThrowIfEmpty().map { row ->
                Election(
                    id = ElectionId(row.electionId),
                    isOpen = row.electionIsOpen,
                    name = row.electionName,
                    createdAt = row.createdAt.toInstant(),
                    numWinners = row.numWinners,
                    closesAt = row.closesAt?.toInstant(),
                    administrators = setOf(UserId(row.administratorUserId)),
                    voters = row.voterUserId?.let { setOf(UserId(it)) }.orEmpty(),
                    candidates = setOf(
                        ElectionCandidate(
                            id = CandidateId(row.candidateId),
                            name = row.candidateName,
                            electionId = ElectionId(row.electionId),
                            description = row.candidateDescription,
                        )
                    ),
                )
            }.reduceToElection()
        }
    }

    override suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>> {
        return runQuery {
            database.candidatesQueries.getElectionCandidates(electionId.id) { candidateId, electionId, candidateName, description ->
                ElectionCandidate(
                    id = CandidateId(candidateId),
                    electionId = ElectionId(electionId),
                    name = candidateName,
                    description = description,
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
                    numWinners = election.numWinners,
                    closesAt = election.closesAt?.toOffsetDateTime(),
                )

                for (candidate in election.candidates) {
                    database.candidatesQueries.insertCandiddates(
                        candidate.id.id,
                        candidate.name,
                        election.id.id,
                        candidate.description,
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

    override suspend fun closeElection(electionId: ElectionId): Boolean {
        return runQuery {
            database.electionsQueries.closeElection(electionId.id).value > 0
        }.getOrThrow()
    }

    override suspend fun getElectionsDueToClose(now: Instant): Result<List<ElectionId>> {
        return runQuery {
            database.electionsQueries.getElectionsDueToClose(now.toOffsetDateTime())
                .executeAsList()
                .map { ElectionId(it) }
        }
    }

    override suspend fun updateElection(
        electionId: ElectionId,
        name: String,
        numWinners: Int,
        closesAt: Instant?,
        candidates: List<ElectionCandidate>,
        detailsChanged: Boolean,
    ): Result<Unit> {
        return runQuery {
            database.transaction {
                val status = database.electionsQueries.isElectionOpen(electionId.id).executeAsOneOrNull()
                    ?: throw ElectionNotFound()
                val dueToClose = status.closesAt?.let { !it.toInstant().isAfter(Instant.now()) } ?: false
                if (!status.isOpen || dueToClose) throw ElectionClosed()
                if (detailsChanged &&
                    database.ballotsQueries.countElectionBallots(electionId.id).executeAsOne() > 0
                ) {
                    throw ElectionHasVotes()
                }
                database.electionsQueries.updateElection(
                    name = name,
                    numWinners = numWinners,
                    closesAt = closesAt?.toOffsetDateTime(),
                    electionId = electionId.id,
                )
                if (!detailsChanged) return@transaction
                val existingIds = database.candidatesQueries.getElectionCandidates(electionId.id)
                    .executeAsList().map { it.id }.toSet()
                val keptIds = candidates.map { it.id.id }.toSet()
                for (id in existingIds - keptIds) {
                    database.candidatesQueries.deleteCandidate(id = id, electionId = electionId.id)
                }
                for (candidate in candidates) {
                    if (candidate.id.id in existingIds) {
                        database.candidatesQueries.updateCandidate(
                            name = candidate.name,
                            description = candidate.description,
                            id = candidate.id.id,
                            electionId = electionId.id,
                        )
                    } else {
                        database.candidatesQueries.insertCandiddates(
                            candidate.id.id,
                            candidate.name,
                            electionId.id,
                            candidate.description,
                        )
                    }
                }
            }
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
            database.transaction {
                val status = database.electionsQueries.isElectionOpen(electionId.id).executeAsOneOrNull()
                    ?: throw ElectionNotFound()
                // Past its end time counts as closed even if nobody has marked it closed yet.
                val dueToClose = status.closesAt?.let { !it.toInstant().isAfter(Instant.now()) } ?: false
                if (!status.isOpen || dueToClose) throw ElectionClosed()
                // Record the voter first: a second ballot from the same person fails here on the
                // unique (userId, electionId) key, and the transaction rolls back.
                try {
                    database.votersQueries.insertVoter(
                        id = UUID.randomUUID(),
                        userId = voterId.id,
                        electionId = electionId.id,
                    )
                } catch (e: Exception) {
                    if (e.isUniqueViolation()) throw AlreadyVoted()
                    throw e
                }
                database.ballotsQueries.insertBallot(id = ballot.id.id, electionId = electionId.id)
                for (ranking in ballot.rankings) {
                    database.ballotRankingsQueries.insertBallotRanking(
                        id = UUID.randomUUID(),
                        ballotId = ballot.id.id,
                        candidateId = ranking.candidateId.id,
                        ranking = ranking.rank,
                    )
                }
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

    override suspend fun getOrStoreTieBreakSeed(electionId: ElectionId, draw: () -> Long): Result<Long> {
        return runQuery {
            val queries = database.electionResultsQueries
            queries.getTieBreakSeed(electionId.id).executeAsOneOrNull()
                ?: insertOnce { queries.insertTieBreakSeed(electionId.id, draw()) }
                    .let { queries.getTieBreakSeed(electionId.id).executeAsOne() }
        }
    }

    override suspend fun getElectionResult(electionId: ElectionId, numWinners: Int): Result<VoteCountingResponse?> {
        return runQuery {
            database.electionResultsQueries.getElectionResult(electionId.id, numWinners)
                .executeAsOneOrNull()
                ?.let { storedResultJson.decodeFromString<VoteCountingResponse>(it) }
        }
    }

    override suspend fun saveElectionResult(
        electionId: ElectionId,
        numWinners: Int,
        result: VoteCountingResponse,
    ): Result<VoteCountingResponse> {
        return runQuery {
            val queries = database.electionResultsQueries
            insertOnce {
                queries.insertElectionResult(electionId.id, numWinners, storedResultJson.encodeToString(result))
            }
            storedResultJson.decodeFromString<VoteCountingResponse>(
                queries.getElectionResult(electionId.id, numWinners).executeAsOne()
            )
        }
    }

    /**
     * Runs an insert that may lose a race with another server instance inserting the same key.
     * The loser's insert fails on the primary key, which is fine: the caller then reads the winner's row.
     */
    private inline fun insertOnce(insert: () -> Unit) {
        try {
            insert()
        } catch (e: Exception) {
            if (!e.isUniqueViolation()) throw e
        }
    }
}

/** Stored results are read back with whatever model is current, so tolerate fields that were removed since. */
private val storedResultJson = Json { ignoreUnknownKeys = true }

private fun Instant.toOffsetDateTime(): OffsetDateTime = atOffset(ZoneOffset.UTC)

/** Postgres and H2 both report a duplicate key as SQLState 23505. */
private fun Throwable.isUniqueViolation(): Boolean =
    generateSequence(this) { it.cause }.any { (it as? SQLException)?.sqlState == "23505" }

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

class EmptyResultSetException : Exception("Query result is empty.")

private fun <RowType : Any> ExecutableQuery<RowType>.executeAsOneOrThrow(): RowType {
    return executeAsOneOrNull() ?: throw EmptyResultSetException()
}

private fun <RowType : Any> ExecutableQuery<RowType>.executeAsListOrThrowIfEmpty(): List<RowType> {
    return executeAsList().also { if (it.isEmpty()) throw EmptyResultSetException() }
}