package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionId

/** Told once, right after an election closes. */
fun interface ElectionClosedListener {
    suspend fun onElectionClosed(election: Election)

    companion object {
        val None = ElectionClosedListener { }
    }
}

/**
 * The one way an election closes, whoever closes it. Closes the election if it's still open, draws
 * its tie-break lot, and tells [onClosed] (which sends the "results are in" notifications).
 *
 * [onClosed] runs before this returns, not in the background: Cloud Run throttles the CPU once a
 * response has been sent, so work left running after it might never finish.
 */
class CloseElection(
    private val dataSource: ElectionsDataSource,
    private val onClosed: ElectionClosedListener = ElectionClosedListener.None,
) {
    /** Returns true if this call closed the election, false if it was already closed. */
    suspend operator fun invoke(electionId: ElectionId): Boolean {
        val closedNow = dataSource.closeElection(electionId)
        // Draw the tie-break lot as the election closes, before anyone sees a count.
        dataSource.getOrStoreTieBreakSeed(electionId, ::drawTieBreakSeed).getOrThrow()
        if (closedNow) {
            onClosed.onElectionClosed(dataSource.getElectionById(electionId).getOrThrow())
        }
        return closedNow
    }
}
