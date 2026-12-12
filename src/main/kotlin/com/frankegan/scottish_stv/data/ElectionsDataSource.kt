package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.*

/**
 * Created by @author frankegan on 8/4/22.
 */
interface ElectionsDataSource {

    suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>>

    suspend fun getElectionsForUser(userId: UserId): Result<List<Election>>

    suspend fun getElectionById(electionId: ElectionId): Result<Election>

    suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>>

    suspend fun saveElection(election: Election)

    /**
     * Closes the election if it's still open. Returns true only for the call that closed it, so
     * when two close at once (an admin and a scheduled close, say) only one of them sees true.
     */
    suspend fun closeElection(electionId: ElectionId): Boolean

    suspend fun saveUser(user: User)

    suspend fun saveUser(user: FirebaseUser)

    suspend fun getUser(userId: UserId): Result<User>

    suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User>

    suspend fun deleteUser(userId: UserId)

    suspend fun deleteElection(electionId: ElectionId)

    suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot): Result<Unit>

    suspend fun getVoters(electionId: ElectionId): Result<Map<FirebaseUserId, UserId>>

    /**
     * Returns the election's tie-break seed, storing [draw]'s value first if none is stored yet.
     * Once stored, a seed never changes, even if two callers race to store one.
     */
    suspend fun getOrStoreTieBreakSeed(electionId: ElectionId, draw: () -> Long): Result<Long>

    /** The stored count of a closed election for [numWinners] seats, or null if it hasn't been counted yet. */
    suspend fun getElectionResult(electionId: ElectionId, numWinners: Int): Result<VoteCountingResponse?>

    /**
     * Stores [result] as the count for [numWinners] seats unless one is already stored, and returns
     * whichever is stored: the first count saved is the one everybody sees.
     */
    suspend fun saveElectionResult(
        electionId: ElectionId,
        numWinners: Int,
        result: VoteCountingResponse,
    ): Result<VoteCountingResponse>
}
