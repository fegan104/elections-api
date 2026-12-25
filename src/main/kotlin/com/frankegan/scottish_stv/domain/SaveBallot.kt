package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.EmptyResultSetException
import com.frankegan.scottish_stv.model.*

/**
 * Checks a ballot and saves it. Each voter, or guest link, casts one ballot.
 *
 * Fails with [ElectionNotFound], [ElectionClosed], [InviteOnly], [SignInRequired], [AlreadyVoted] or
 * [InvalidBallot] when the ballot can't be accepted, so the API can tell the voter why.
 */
class SaveBallotUseCase(
    private val electionsDataSource: ElectionsDataSource,
    private val closeElection: CloseElection = CloseElection(electionsDataSource),
) {

    /** Saves the ballot of a signed-in voter, or of an anonymous one if the election takes them. */
    suspend operator fun invoke(
        electionId: ElectionId,
        userId: UserId,
        ballot: Ballot,
        isAnonymous: Boolean = false,
    ): Result<Ballot> = runCatching {
        val election = closeElection.closeIfDue(electionsDataSource.getElectionOrNotFound(electionId))
        if (!election.isOpen) throw ElectionClosed()
        if (election.isPrivate) throw InviteOnly()
        if (isAnonymous && !election.allowsAnonymous) throw SignInRequired()
        if (userId in election.voters) throw AlreadyVoted()
        validateBallot(election, ballot)
        // The data source checks open/closed and the one-ballot-per-voter rule again inside its
        // transaction, so two ballots sent at once can't both get in.
        electionsDataSource.saveRankVoteBallot(electionId, userId, ballot).getOrThrow()
        ballot
    }

    /** Saves the ballot of a guest voting through the link with [guestCode]. */
    suspend fun asGuest(
        electionId: ElectionId,
        guestCode: String,
        ballot: Ballot,
    ): Result<Ballot> = runCatching {
        val election = closeElection.closeIfDue(electionsDataSource.getElectionOrNotFound(electionId))
        val guest = electionsDataSource.getGuestVoter(electionId, guestCode).getOrThrow() ?: throw GuestVoterNotFound()
        if (!election.isOpen) throw ElectionClosed()
        if (guest.hasVoted) throw AlreadyVoted()
        validateBallot(election, ballot)
        electionsDataSource.saveGuestBallot(electionId, guest.id, ballot).getOrThrow()
        ballot
    }
}

/**
 * A ballot must rank at least one of the election's own candidates, each at most once, with ranks
 * 1, 2, 3… and no gaps or repeats.
 */
internal fun validateBallot(election: Election, ballot: Ballot) {
    val rankings = ballot.rankings
    if (rankings.isEmpty()) {
        throw InvalidBallot("A ballot must rank at least one candidate.")
    }
    val candidateIds = election.candidates.map { it.id }.toSet()
    if (rankings.any { it.candidateId !in candidateIds }) {
        throw InvalidBallot("A ballot can only rank this election's candidates.")
    }
    if (rankings.map { it.candidateId }.toSet().size != rankings.size) {
        throw InvalidBallot("Each candidate can only be ranked once.")
    }
    if (rankings.map { it.rank }.sorted() != (1..rankings.size).toList()) {
        throw InvalidBallot("Ranks must run 1, 2, 3… with no gaps or repeats.")
    }
}

/** Looks up an election, turning "no such election" into [ElectionNotFound]. */
internal suspend fun ElectionsDataSource.getElectionOrNotFound(electionId: ElectionId): Election =
    getElectionById(electionId).getOrElse { error ->
        if (error is EmptyResultSetException || error is NoSuchElementException) throw ElectionNotFound()
        throw error
    }
