package com.frankegan.scottish_stv.data

import app.cash.sqldelight.ExecutableQuery
import com.frankegan.scottish_stv.domain.*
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
import com.frankegan.scottish_stv.model.GuestVoter
import com.frankegan.scottish_stv.model.NewGuestVoter
import com.frankegan.scottish_stv.model.PhotoId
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
import java.security.SecureRandom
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
                    isPrivate = row.isPrivate,
                    showVoters = row.showVoters,
                    isArchived = row.isArchived,
                    allowsAnonymous = row.allowsAnonymous,
                    administrators = setOf(UserId(row.administratorUserId)),
                    voters = row.voterUserId?.let { setOf(UserId(it)) }.orEmpty(),
                    candidates = setOf(
                        ElectionCandidate(
                            id = CandidateId(row.candidateId),
                            name = row.candidateName,
                            electionId = ElectionId(row.electionId),
                            description = row.candidateDescription,
                            photoId = row.candidatePhotoId?.let { PhotoId(it) },
                        )
                    ),
                )
            }.groupBy { election ->
                election.id
            }.values.reduceByElection().withGuestVoters()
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
                    isPrivate = row.isPrivate,
                    showVoters = row.showVoters,
                    isArchived = row.isArchived,
                    allowsAnonymous = row.allowsAnonymous,
                    administrators = setOf(UserId(row.administratorUserId)),
                    voters = row.voterUserId?.let { setOf(UserId(it)) }.orEmpty(),
                    candidates = setOf(
                        ElectionCandidate(
                            id = CandidateId(row.candidateId),
                            name = row.candidateName,
                            electionId = ElectionId(row.electionId),
                            description = row.candidateDescription,
                            photoId = row.candidatePhotoId?.let { PhotoId(it) },
                        )
                    ),
                )
            }.reduceToElection().let { listOf(it).withGuestVoters().single() }
        }
    }

    override suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>> {
        return runQuery {
            database.candidatesQueries.getElectionCandidates(electionId.id) { candidateId, electionId, candidateName, description, photoId ->
                ElectionCandidate(
                    id = CandidateId(candidateId),
                    electionId = ElectionId(electionId),
                    name = candidateName,
                    description = description,
                    photoId = photoId?.let { PhotoId(it) },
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
                    isPrivate = election.isPrivate,
                    showVoters = election.showVoters,
                    allowsAnonymous = election.allowsAnonymous,
                )

                for (candidate in election.candidates) {
                    database.candidatesQueries.insertCandiddates(
                        candidate.id.id,
                        candidate.name,
                        election.id.id,
                        candidate.description,
                        candidate.photoId?.id,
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

    override suspend fun setElectionArchived(electionId: ElectionId, isArchived: Boolean): Result<Unit> {
        return runQuery {
            database.electionsQueries.setElectionArchived(isArchived = isArchived, electionId = electionId.id)
            Unit
        }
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
        isPrivate: Boolean,
        showVoters: Boolean,
        allowsAnonymous: Boolean,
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
                    isPrivate = isPrivate,
                    showVoters = showVoters,
                    allowsAnonymous = allowsAnonymous,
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
                            photoId = candidate.photoId?.id,
                            id = candidate.id.id,
                            electionId = electionId.id,
                        )
                    } else {
                        database.candidatesQueries.insertCandiddates(
                            candidate.id.id,
                            candidate.name,
                            electionId.id,
                            candidate.description,
                            candidate.photoId?.id,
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
                requireOpen(electionId)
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
                insertBallot(electionId, ballot)
            }
        }
    }

    override suspend fun createGuestVoters(electionId: ElectionId, guests: List<NewGuestVoter>): Result<List<GuestVoter>> {
        return runQuery {
            val queries = database.guestVotersQueries
            database.transactionWithResult {
                val first = queries.nextGuestVoterPosition(electionId.id).executeAsOne().toInt()
                guests.mapIndexed { index, newGuest ->
                    val sortOrder = first + index
                    val guest = GuestVoter(
                        electionId = electionId,
                        code = newGuestCode(),
                        label = newGuest.label ?: "Guest $sortOrder",
                        email = newGuest.email,
                    )
                    queries.insertGuestVoter(guest.id.id, electionId.id, guest.code, guest.label, sortOrder, guest.email)
                    guest
                }
            }
        }
    }

    override suspend fun markGuestEmailed(guestVoterId: UserId): Result<Unit> {
        return runQuery {
            database.guestVotersQueries.markGuestEmailed(guestVoterId.id)
            Unit
        }
    }

    override suspend fun getGuestVoters(electionId: ElectionId): Result<List<GuestVoter>> {
        return runQuery {
            database.guestVotersQueries.getGuestVoters(electionId.id, ::guestVoter).executeAsList()
        }
    }

    override suspend fun getGuestVoter(electionId: ElectionId, code: String): Result<GuestVoter?> {
        return runQuery {
            database.guestVotersQueries.getGuestVoterByCode(electionId.id, code, ::guestVoter).executeAsOneOrNull()
        }
    }

    override suspend fun saveGuestBallot(electionId: ElectionId, guestVoterId: UserId, ballot: Ballot): Result<Unit> {
        return runQuery {
            database.transaction {
                requireOpen(electionId)
                // Only one ballot per link: a used link, or a second ballot sent at the same time,
                // updates no row, and the transaction rolls back.
                val marked = database.guestVotersQueries.markGuestVoted(guestVoterId.id).value
                if (marked != 1L) throw AlreadyVoted()
                insertBallot(electionId, ballot)
            }
        }
    }

    override suspend fun deleteGuestVoter(electionId: ElectionId, guestVoterId: UserId): Result<Unit> {
        return runQuery {
            database.transaction {
                val queries = database.guestVotersQueries
                val guest = queries.getGuestVoters(electionId.id).executeAsList().firstOrNull { it.id == guestVoterId.id }
                    ?: throw GuestVoterNotFound()
                if (guest.hasVoted) throw GuestVoterUsed()
                val deleted = queries.deleteUnusedGuestVoter(id = guest.id, electionId = electionId.id).value
                if (deleted != 1L) throw GuestVoterUsed()
            }
        }
    }

    /** Fails unless the election exists and is open. Call inside a transaction. */
    private fun requireOpen(electionId: ElectionId) {
        val status = database.electionsQueries.isElectionOpen(electionId.id).executeAsOneOrNull()
            ?: throw ElectionNotFound()
        // Past its end time counts as closed even if nobody has marked it closed yet.
        val dueToClose = status.closesAt?.let { !it.toInstant().isAfter(Instant.now()) } ?: false
        if (!status.isOpen || dueToClose) throw ElectionClosed()
    }

    /** Inserts a ballot and its rankings. Call inside a transaction. */
    private fun insertBallot(electionId: ElectionId, ballot: Ballot) {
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

    /** Adds the guests who have voted to each election's voters. */
    private fun List<Election>.withGuestVoters(): List<Election> {
        if (isEmpty()) return this
        val guestIds = database.guestVotersQueries.getGuestVoterIdsForElections(map { it.id.id })
            .executeAsList()
            .groupBy({ it.electionId }, { UserId(it.id) })
        return map { election ->
            val guests = guestIds[election.id.id] ?: return@map election
            election.copy(voters = election.voters + guests)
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

    override suspend fun getUncountedClosedElections(limit: Int): Result<List<ElectionId>> {
        return runQuery {
            database.electionResultsQueries.getUncountedClosedElections(limit.toLong())
                .executeAsList()
                .map { ElectionId(it) }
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

private fun guestVoter(
    id: UUID,
    electionId: UUID,
    code: String,
    label: String,
    hasVoted: Boolean,
    email: String?,
    emailed: Boolean?,
) = GuestVoter(
    id = UserId(id),
    electionId = ElectionId(electionId),
    code = code,
    label = label,
    hasVoted = hasVoted,
    email = email,
    emailed = emailed == true,
)

/** Letters and digits that can't be mistaken for each other when read aloud or copied by hand. */
private const val GUEST_CODE_ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz"
private val guestCodeRandom = SecureRandom()

/** A fresh, unguessable guest code: 12 characters, about 59 bits. */
internal fun newGuestCode(): String =
    String(CharArray(12) { GUEST_CODE_ALPHABET[guestCodeRandom.nextInt(GUEST_CODE_ALPHABET.length)] })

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