package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.CloseDueResponse
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The work a Cloud Scheduler job does every so often, so people don't wait for it in their requests:
 *
 * 1. Closes every election whose end time has passed. That draws the tie-break lot and sends the
 *    "results are in" notifications on time, instead of whenever somebody next opens the election.
 * 2. Counts closed elections that have no stored result yet (the ones just closed, and any closed
 *    by hand that nobody has looked at), so the first person to open the results gets them at once.
 *
 * Safe to run any number of times, even two at once: closing and storing a result both happen at
 * most once per election. When nothing is due it makes two small queries and nothing else.
 */
class RunScheduledWork(
    private val electionsDataSource: ElectionsDataSource,
    private val closeElection: CloseElection,
    private val countVotes: CountVotesUseCase,
    /** The most elections counted in one run. The rest wait for the next run. */
    private val maxCounts: Int = 20,
    /** No new count starts after this long, so a run ends well inside Cloud Scheduler's deadline. */
    private val timeBudget: Duration = 60.seconds,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    suspend operator fun invoke(): CloseDueResponse {
        val started = timeSource.markNow()
        val closed = closeElection.closeDue()
        val uncounted = electionsDataSource.getUncountedClosedElections(maxCounts).getOrThrow()
        var counted = 0
        for (electionId in uncounted) {
            if (started.elapsedNow() > timeBudget) break
            countVotes.precount(electionId)
                .onSuccess { if (it) counted++ }
                // One bad election mustn't stop the others; it's tried again next run.
                .onFailure { log.error("Counting election ${electionId.id} failed", it) }
        }
        if (closed > 0 || counted > 0) log.info("Scheduled run closed $closed and counted $counted elections")
        return CloseDueResponse(closed = closed, counted = counted)
    }

    private companion object {
        val log = LoggerFactory.getLogger(RunScheduledWork::class.java)
    }
}
