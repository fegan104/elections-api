package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionId
import org.slf4j.LoggerFactory
import java.time.Instant

/** Told once, synchronously, each time an election closes, whether by hand or on schedule. */
fun interface ElectionClosedListener {
    suspend fun onElectionClosed(election: Election)

    companion object {
        val None = ElectionClosedListener { }
    }
}

/**
 * The one place an election is closed, so every way of closing (an administrator, the end time
 * passing) draws the tie-break lot and tells [onClosed] the same way.
 *
 * [onClosed] runs before this returns, not in the background: Cloud Run throttles the CPU once a
 * response has been sent, so work left running after it might never finish.
 */
class CloseElection(
    private val electionsDataSource: ElectionsDataSource,
    private val onClosed: ElectionClosedListener = ElectionClosedListener.None,
    private val clock: () -> Instant = Instant::now,
) {

    /**
     * Closes the election if it's open. Returns true only if this call closed it: of several callers
     * racing to close the same election, one gets true and [onClosed] runs once.
     */
    suspend operator fun invoke(electionId: ElectionId): Boolean {
        val closedNow = electionsDataSource.closeElection(electionId)
        // Draw the tie-break lot as the election closes, before anyone sees a count. Safe to repeat.
        electionsDataSource.getOrStoreTieBreakSeed(electionId, ::drawTieBreakSeed).getOrThrow()
        if (closedNow) {
            val election = electionsDataSource.getElectionOrNotFound(electionId)
            runCatching { onClosed.onElectionClosed(election) }.onFailure { error ->
                log.error("Election ${electionId.id} closed, but telling listeners failed", error)
            }
        }
        return closedNow
    }

    /**
     * Closes [election] if its end time has passed and returns it as it is now. Called wherever an
     * election is read, so a scheduled close takes effect the moment anybody looks, even without
     * the [closeDue] sweep.
     */
    suspend fun closeIfDue(election: Election): Election {
        if (!election.isDueToClose(clock())) return election
        invoke(election.id)
        return election.copy(isOpen = false)
    }

    /** Closes every election whose end time has passed. Returns how many this call closed. */
    suspend fun closeDue(): Int {
        val due = electionsDataSource.getElectionsDueToClose(clock()).getOrThrow()
        return due.count { invoke(it) }
    }

    private companion object {
        val log = LoggerFactory.getLogger(CloseElection::class.java)
    }
}
