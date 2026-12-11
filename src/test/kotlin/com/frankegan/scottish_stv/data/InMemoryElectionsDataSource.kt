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

    /** Declares an election and returns its id. */
    fun election(
        candidateNames: List<String>,
        ballots: List<List<String>>,
        isOpen: Boolean = false,
        numWinners: Int? = null,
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

    override suspend fun closeElection(electionId: ElectionId) {
        elections[electionId] = elections.getValue(electionId).copy(isOpen = false)
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> = TODO()
    override suspend fun saveElection(election: Election) = TODO()
    override suspend fun saveUser(user: User) = TODO()
    override suspend fun saveUser(user: FirebaseUser) = TODO()
    override suspend fun getUser(userId: UserId): Result<User> = TODO()
    override suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User> = TODO()
    override suspend fun deleteUser(userId: UserId) = TODO()
    override suspend fun deleteElection(electionId: ElectionId) = TODO()
    override suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot): Result<Unit> = TODO()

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
