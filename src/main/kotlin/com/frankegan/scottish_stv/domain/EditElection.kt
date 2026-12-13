package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.*
import java.time.Instant

/**
 * Lets an administrator fix an open election. The name, candidates, descriptions, seats and
 * whether it's invite-only can change until the first ballot is in; the end time can change for
 * as long as it's open.
 */
class EditElection(
    private val electionsDataSource: ElectionsDataSource,
    private val closeElection: CloseElection = CloseElection(electionsDataSource),
    private val clock: () -> Instant = Instant::now,
) {

    suspend operator fun invoke(
        electionId: ElectionId,
        userId: UserId,
        request: EditElectionRequest,
    ): Result<Election> = runCatching {
        val election = closeElection.closeIfDue(electionsDataSource.getElectionOrNotFound(electionId))
        if (userId !in election.administrators) throw NotAdministrator()
        if (!election.isOpen) throw ElectionClosed()

        val details = validateElectionDetails(
            name = request.name,
            candidates = request.candidates,
            numWinners = request.numWinners,
            closesAt = request.closesAt,
            now = clock(),
            closesAtChanged = request.closesAt != election.closesAt,
        )
        val existing = election.candidates.associateBy { it.id }
        val candidates = details.candidates.map { candidate ->
            if (candidate.id != null && candidate.id !in existing) {
                throw InvalidElection("A candidate in the request isn't part of this election.")
            }
            ElectionCandidate(
                id = candidate.id ?: CandidateId(),
                electionId = electionId,
                name = candidate.name,
                description = candidate.description,
            )
        }
        val isPrivate = request.isPrivate ?: election.isPrivate
        val detailsChanged = details.name != election.name ||
            isPrivate != election.isPrivate ||
            details.numWinners != election.numWinners ||
            candidates.toSet() != election.candidates

        electionsDataSource.updateElection(
            electionId = electionId,
            name = details.name,
            numWinners = details.numWinners,
            closesAt = details.closesAt,
            isPrivate = isPrivate,
            candidates = candidates,
            detailsChanged = detailsChanged,
        ).getOrThrow()
        electionsDataSource.getElectionOrNotFound(electionId)
    }
}
