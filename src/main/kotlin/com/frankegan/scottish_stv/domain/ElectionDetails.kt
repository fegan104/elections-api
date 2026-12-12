package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.model.CandidateRequest
import java.time.Instant

/** Longest candidate description, in characters: room for a sentence or two, or a link. */
internal const val MAX_DESCRIPTION_LENGTH = 280

/** An election's name, candidates, seats and end time, checked and tidied. */
internal data class ElectionDetails(
    val name: String,
    val candidates: List<CandidateRequest>,
    val numWinners: Int,
    val closesAt: Instant?,
)

/**
 * Checks the details of an election being created or edited: it needs a name, at least one
 * candidate, between one seat and as many seats as there are candidates, short descriptions, and
 * (when [closesAtChanged]) an end time in the future. Names and descriptions are trimmed, blank
 * candidates dropped and repeated names kept once.
 */
internal fun validateElectionDetails(
    name: String,
    candidates: List<CandidateRequest>,
    numWinners: Int,
    closesAt: Instant?,
    now: Instant,
    closesAtChanged: Boolean = true,
): ElectionDetails {
    val trimmedName = name.trim()
    if (trimmedName.isEmpty()) throw InvalidElection("An election needs a name.")
    val tidied = candidates
        .map { it.copy(name = it.name.trim(), description = it.description?.trim()?.takeIf(String::isNotEmpty)) }
        .filter { it.name.isNotEmpty() }
        .distinctBy { it.name }
    if (tidied.isEmpty()) throw InvalidElection("An election needs at least one candidate.")
    if (tidied.any { (it.description?.length ?: 0) > MAX_DESCRIPTION_LENGTH }) {
        throw InvalidElection("Candidate descriptions can be at most $MAX_DESCRIPTION_LENGTH characters.")
    }
    if (numWinners !in 1..tidied.size) {
        throw InvalidElection("The number of seats must be between 1 and the number of candidates.")
    }
    if (closesAtChanged && closesAt != null && !closesAt.isAfter(now)) {
        throw InvalidElection("The closing time must be in the future.")
    }
    return ElectionDetails(trimmedName, tidied, numWinners, closesAt)
}
