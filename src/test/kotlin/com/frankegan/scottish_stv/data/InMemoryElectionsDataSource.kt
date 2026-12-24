package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.*

/**
 * An [ElectionsDataSource] backed by elections declared in code, for counting tests.
 *
 * Ballots are written as lists of candidate names in preference order, e.g. `listOf("A", "C")`
 * means A first, C second. Use [rawBallot] to build ballots with arbitrary (possibly invalid) ranks.
 */
class InMemoryElectionsDataSource : ElectionsDataSource {

    private val elections = mutableMapOf<ElectionId, Election>()
    private val candidatesByElection = mutableMapOf<ElectionId, List<ElectionCandidate>>()
    private val ballotsByElection = mutableMapOf<ElectionId, List<Ballot>>()
    val tieBreakSeeds = mutableMapOf<ElectionId, Long>()
    val storedResults = mutableMapOf<Pair<ElectionId, Int>, VoteCountingResponse>()
    /** App users by their Firebase uid. */
    val users = mutableMapOf<FirebaseUserId, User>()

    /** Declares an election and returns its id. */
    fun election(
        candidateNames: List<String>,
        ballots: List<List<String>>,
        isOpen: Boolean = false,
        numWinners: Int = 1,
    ): ElectionId {
        val electionId = ElectionId()
        val candidates = candidateNames.map { ElectionCandidate(electionId = electionId, name = it) }
        val byName = candidates.associateBy { it.name }
        candidatesByElection[electionId] = candidates
        ballotsByElection[electionId] = ballots.map { names ->
            rawBallot(names.mapIndexed { index, name -> byName.getValue(name).id to index + 1 })
        }
        elections[electionId] = Election(
            id = electionId,
            name = "Test election",
            isOpen = isOpen,
            administrators = emptySet(),
            candidates = candidates.toSet(),
            numWinners = numWinners,
        )
        return electionId
    }

    /** Adds ballots as-is, e.g. malformed ones built with [rawBallot]. */
    fun addBallots(electionId: ElectionId, ballots: List<Ballot>) {
        ballotsByElection[electionId] = ballotsByElection.getValue(electionId) + ballots
    }

    fun candidateId(electionId: ElectionId, name: String): CandidateId =
        candidatesByElection.getValue(electionId).first { it.name == name }.id

    override suspend fun getElectionBallots(electionId: ElectionId) =
        runCatching { ballotsByElection.getValue(electionId) }

    override suspend fun getElectionById(electionId: ElectionId) =
        runCatching { elections.getValue(electionId) }

    override suspend fun getElectionCandidates(electionId: ElectionId) =
        runCatching { candidatesByElection.getValue(electionId) }

    override suspend fun getVoters(electionId: ElectionId): Result<Map<FirebaseUserId, UserId>> =
        Result.success(emptyMap())

    override suspend fun getOrStoreTieBreakSeed(electionId: ElectionId, draw: () -> Long) =
        runCatching { tieBreakSeeds.getOrPut(electionId, draw) }

    override suspend fun getElectionResult(electionId: ElectionId, numWinners: Int) =
        runCatching { storedResults[electionId to numWinners] }

    override suspend fun saveElectionResult(electionId: ElectionId, numWinners: Int, result: VoteCountingResponse) =
        runCatching { storedResults.getOrPut(electionId to numWinners) { result } }

    override suspend fun getUncountedClosedElections(limit: Int): Result<List<ElectionId>> =
        Result.success(
            elections.values
                .filter { !it.isOpen && (it.id to it.numWinners) !in storedResults }
                .take(limit)
                .map { it.id }
        )

    override suspend fun closeElection(electionId: ElectionId): Boolean {
        val election = elections.getValue(electionId)
        elections[electionId] = election.copy(isOpen = false)
        return election.isOpen
    }

    override suspend fun setElectionArchived(electionId: ElectionId, isArchived: Boolean): Result<Unit> =
        runCatching { elections[electionId] = elections.getValue(electionId).copy(isArchived = isArchived) }

    override suspend fun getElectionsDueToClose(now: java.time.Instant): Result<List<ElectionId>> =
        Result.success(elections.values.filter { it.isDueToClose(now) }.map { it.id })

    override suspend fun updateElection(
        electionId: ElectionId,
        name: String,
        numWinners: Int,
        closesAt: java.time.Instant?,
        isPrivate: Boolean,
        showVoters: Boolean,
        allowsAnonymous: Boolean,
        candidates: List<ElectionCandidate>,
        detailsChanged: Boolean,
    ): Result<Unit> = runCatching {
        val election = elections.getValue(electionId)
        if (!election.isOpen || election.isDueToClose()) throw com.frankegan.scottish_stv.domain.ElectionClosed()
        if (detailsChanged && ballotsByElection[electionId].orEmpty().isNotEmpty()) {
            throw com.frankegan.scottish_stv.domain.ElectionHasVotes()
        }
        elections[electionId] = election.copy(
            name = name,
            numWinners = numWinners,
            closesAt = closesAt,
            isPrivate = isPrivate,
            showVoters = showVoters,
            allowsAnonymous = allowsAnonymous,
            candidates = if (detailsChanged) candidates.toSet() else election.candidates,
        )
        if (detailsChanged) candidatesByElection[electionId] = candidates
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> =
        Result.success(elections.values.filter { userId in it.administrators })
    override suspend fun saveElection(election: Election) {
        elections[election.id] = election
        candidatesByElection[election.id] = election.candidates.toList()
        ballotsByElection[election.id] = emptyList()
    }
    override suspend fun saveUser(user: User) = TODO()
    override suspend fun saveUser(user: FirebaseUser) {
        check(user.id !in users) { "duplicate key: ${user.id}" }
        users[user.id] = User(name = user.displayName)
    }
    override suspend fun getUser(userId: UserId): Result<User> = TODO()
    override suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User> =
        users[firebaseUserId]?.let { Result.success(it) } ?: Result.failure(EmptyResultSetException())
    override suspend fun deleteUser(userId: UserId) = TODO()
    override suspend fun deleteElection(electionId: ElectionId) = TODO()
    override suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot): Result<Unit> =
        runCatching {
            val election = elections.getValue(electionId)
            if (!election.isOpen || election.isDueToClose()) throw com.frankegan.scottish_stv.domain.ElectionClosed()
            addBallots(electionId, listOf(ballot))
            elections[electionId] = election.copy(voters = election.voters + voterId)
        }

    override suspend fun createGuestVoters(electionId: ElectionId, guests: List<NewGuestVoter>): Result<List<GuestVoter>> = TODO()
    override suspend fun markGuestEmailed(guestVoterId: UserId): Result<Unit> = TODO()
    override suspend fun getGuestVoters(electionId: ElectionId): Result<List<GuestVoter>> = Result.success(emptyList())
    override suspend fun getGuestVoter(electionId: ElectionId, code: String): Result<GuestVoter?> = Result.success(null)
    override suspend fun saveGuestBallot(electionId: ElectionId, guestVoterId: UserId, ballot: Ballot): Result<Unit> = TODO()
    override suspend fun deleteGuestVoter(electionId: ElectionId, guestVoterId: UserId): Result<Unit> = TODO()

    companion object {
        /** A ballot with explicit (candidate, rank) pairs, for building malformed ballots. */
        fun rawBallot(rankings: List<Pair<CandidateId, Int>>): Ballot {
            val ballotId = BallotId()
            return Ballot(
                id = ballotId,
                rankings = rankings.map { (candidateId, rank) ->
                    BallotRanking(ballotId = ballotId, candidateId = candidateId, rank = rank)
                },
            )
        }
    }
}

/** Counting never looks up voters' Firebase profiles when there are no voters. */
object NoOpAuthenticationDataSource : AuthenticationDataSource {
    override suspend fun verifyIdToken(idToken: String) = TODO()
    override suspend fun getUsers(identifiers: List<com.google.firebase.auth.UserIdentifier>) =
        emptySet<com.google.firebase.auth.UserRecord>()
}
