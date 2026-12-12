package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.domain.*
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

    suspend fun closeElection(electionId: ElectionId)

    suspend fun saveUser(user: User)

    suspend fun saveUser(user: FirebaseUser)

    suspend fun getUser(userId: UserId): Result<User>

    suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User>

    suspend fun deleteUser(userId: UserId)

    suspend fun deleteElection(electionId: ElectionId)

    /**
     * Saves [voterId]'s ballot, replacing the one they cast before. Fails with [ElectionClosed] once
     * the election is closed, and with [AlreadyVoted] if their earlier ballot predates changeable
     * ballots.
     */
    suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot): Result<Unit>

    /** The ballot [voterId] cast in the election, or null if they haven't voted. */
    suspend fun getVoterBallot(electionId: ElectionId, voterId: UserId): Result<StoredVote?>

    /** Creates one guest voting link per label, in order. */
    suspend fun createGuestVoters(electionId: ElectionId, labels: List<String?>): Result<List<GuestVoter>>

    /** The election's guest voting links, in the order they were made. */
    suspend fun getGuestVoters(electionId: ElectionId): Result<List<GuestVoter>>

    /** The guest with this code in the election, or null if there is none. */
    suspend fun getGuestVoter(electionId: ElectionId, code: String): Result<GuestVoter?>

    /** The ballot a guest cast, or null if they haven't voted. */
    suspend fun getGuestVoterBallot(guestVoter: GuestVoter): Result<StoredVote?>

    /** Saves a guest's ballot, replacing the one they cast before. Fails with [ElectionClosed] once the election is closed. */
    suspend fun saveGuestBallot(electionId: ElectionId, guestVoterId: UserId, ballot: Ballot): Result<Unit>

    /** Removes a guest link that hasn't been used. Fails with [GuestVoterUsed] if it has, or [GuestVoterNotFound]. */
    suspend fun deleteGuestVoter(electionId: ElectionId, guestVoterId: UserId): Result<Unit>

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

/**
 * A voter's ballot as stored. [rankings] is null for a ballot cast before ballots were linked to
 * their voter: it is counted, but can't be shown or changed.
 */
data class StoredVote(val rankings: List<BallotRanking>?)
