package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.EmptyResultSetException
import com.frankegan.scottish_stv.model.Ballot
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.UserId

/**
 * Checks a ballot and saves it.
 *
 * Fails with [ElectionNotFound], [ElectionClosed], [AlreadyVoted] or [InvalidBallot] when the
 * ballot can't be accepted, so the API can tell the voter why.
 */
class SaveBallotUseCase(
    private val electionsDataSource: ElectionsDataSource,
    private val closeElection: CloseElection = CloseElection(electionsDataSource),
) {

    suspend operator fun invoke(
        electionId: ElectionId,
        userId: UserId,
        ballot: Ballot,
    ): Result<Ballot> = runCatching {
        val election = closeElection.closeIfDue(electionsDataSource.getElectionOrNotFound(electionId))
        if (!election.isOpen) throw ElectionClosed()
        if (userId in election.voters) throw AlreadyVoted()
        validateBallot(election, ballot)
        // The data source checks open/closed and the one-ballot-per-voter rule again inside its
        // transaction, so two ballots sent at once can't both get in.
        electionsDataSource.saveRankVoteBallot(electionId, userId, ballot).getOrThrow()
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
