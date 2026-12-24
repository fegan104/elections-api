package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.*
import java.time.Instant

/**
 * Lets an administrator fix an open election. The name, candidates (with their descriptions and photos), seats and
 * whether it's invite-only can change until the first ballot is in; the end time can change for
 * as long as it's open.
 */
class EditElection(
    private val electionsDataSource: ElectionsDataSource,
    private val closeElection: CloseElection = CloseElection(electionsDataSource),
    private val clock: () -> Instant = Instant::now,
    private val photos: Photos? = null,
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
        photos.requireUsable(
            details.candidates.mapNotNull { it.photoId },
            userId,
            alreadyUsed = election.candidates.mapNotNull { it.photoId }.toSet(),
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
                photoId = candidate.photoId,
            )
        }
        val isPrivate = request.isPrivate ?: election.isPrivate
        val showVoters = request.showVoters ?: election.showVoters
        // Invite-only is the stricter setting, so making an election private turns public voting off.
        val allowsAnonymous = !isPrivate && (request.allowsAnonymous ?: election.allowsAnonymous)
        val detailsChanged = details.name != election.name ||
            isPrivate != election.isPrivate ||
            allowsAnonymous != election.allowsAnonymous ||
            // Hiding voters is always allowed; showing them is locked once anyone has voted.
            (showVoters && !election.showVoters) ||
            details.numWinners != election.numWinners ||
            candidates.toSet() != election.candidates

        electionsDataSource.updateElection(
            electionId = electionId,
            name = details.name,
            numWinners = details.numWinners,
            closesAt = details.closesAt,
            isPrivate = isPrivate,
            showVoters = showVoters,
            allowsAnonymous = allowsAnonymous,
            candidates = candidates,
            detailsChanged = detailsChanged,
        ).getOrThrow()
        electionsDataSource.getElectionOrNotFound(electionId)
    }
}
