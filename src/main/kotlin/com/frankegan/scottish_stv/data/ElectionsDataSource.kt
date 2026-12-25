package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.*
import java.time.Instant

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
     * Marks the election closed. Returns true only if this call closed it, so when several callers
     * race (a scheduled close and an administrator, say) exactly one of them gets true.
     */
    suspend fun closeElection(electionId: ElectionId): Boolean

    /** Archives or unarchives the election, which only changes whether it shows in elections lists. */
    suspend fun setElectionArchived(electionId: ElectionId, isArchived: Boolean): Result<Unit>

    /** Open elections whose end time is at or before [now]. */
    suspend fun getElectionsDueToClose(now: Instant): Result<List<ElectionId>>

    /**
     * Saves an open election's new name, seats, end time and candidates in one transaction.
     * [candidates] is the full new list: existing candidates (matched by id) are updated, missing
     * ones deleted and unknown ids inserted.
     *
     * Fails with [com.frankegan.scottish_stv.domain.ElectionClosed] if the election has closed and,
     * when [detailsChanged], with [com.frankegan.scottish_stv.domain.ElectionHasVotes] if any ballot
     * is in. Both are checked inside the transaction, so a ballot arriving at the same moment can't
     * slip in under changed candidates.
     */
    suspend fun updateElection(
        electionId: ElectionId,
        name: String,
        numWinners: Int,
        closesAt: Instant?,
        isPrivate: Boolean,
        showVoters: Boolean,
        allowsAnonymous: Boolean,
        candidates: List<ElectionCandidate>,
        detailsChanged: Boolean,
    ): Result<Unit>

    suspend fun saveUser(user: User)

    suspend fun saveUser(user: FirebaseUser)

    suspend fun getUser(userId: UserId): Result<User>

    suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User>

    suspend fun deleteUser(userId: UserId)

    suspend fun deleteElection(electionId: ElectionId)

    suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot): Result<Unit>

    /** Creates one guest voting link per entry, in order. */
    suspend fun createGuestVoters(electionId: ElectionId, guests: List<NewGuestVoter>): Result<List<GuestVoter>>

    /** Records that a guest's link was emailed to them. */
    suspend fun markGuestEmailed(guestVoterId: UserId): Result<Unit>

    /** The election's guest voting links, in the order they were made. */
    suspend fun getGuestVoters(electionId: ElectionId): Result<List<GuestVoter>>

    /** The guest with this code in the election, or null if there is none. */
    suspend fun getGuestVoter(electionId: ElectionId, code: String): Result<GuestVoter?>

    /**
     * Saves a guest's one ballot. Fails with [AlreadyVoted] if their link has been used, and with
     * [ElectionClosed] once the election is closed.
     */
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

    /**
     * Up to [limit] closed elections with no stored result for their own number of seats yet,
     * oldest first.
     */
    suspend fun getUncountedClosedElections(limit: Int): Result<List<ElectionId>>
}

