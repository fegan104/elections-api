package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.CloseTaskQueue
import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.CloseDueResponse
import com.frankegan.scottish_stv.model.Election
import com.frankegan.scottish_stv.model.ElectionId
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant

/**
 * Closes each election at its end time with a one-off task, instead of a job that runs on a clock:
 * nothing runs, and the database stays asleep, unless an election is actually closing.
 *
 * Whenever an election with an end time is created or its end time changes, [schedule] asks the
 * queue for a task at that time. When the task arrives, [runTask] closes the election (sending
 * the "results are in" notifications) and counts it, so the first viewer gets the results at once.
 *
 * A task that arrives early, because the end time was moved later, schedules the new time instead.
 * A task for an election that was already closed or deleted does nothing. Task ids come from the
 * election and the time, so asking twice for the same time makes one task. Elections still close
 * the moment anyone opens them after their end time, so a lost task only delays notifications.
 */
class ScheduleElectionClose(
    private val electionsDataSource: ElectionsDataSource,
    /** Null when no queue is configured: then elections close only when someone opens them. */
    private val queue: CloseTaskQueue?,
    private val closeElection: CloseElection,
    private val countVotes: CountVotesUseCase,
    private val clock: () -> Instant = Instant::now,
) {

    /**
     * Makes sure a task will close [election] at its end time. Never fails: if the queue can't be
     * reached, the election still closes when someone next opens it.
     */
    suspend fun schedule(election: Election) {
        val queue = queue ?: return
        if (!election.isOpen) return
        val closesAt = election.closesAt ?: return
        // A little after the end time, so the election is due when the task arrives. Cloud Tasks
        // can't schedule more than 30 days ahead, so a later end time gets a task that reschedules.
        val at = minOf(closesAt.plus(DELAY_AFTER_CLOSE), clock().plus(MAX_SCHEDULE_AHEAD))
        val taskId = "close-${election.id.id}-${at.epochSecond}"
        runCatching { queue.enqueue(taskId, election.id, at) }
            .onFailure { log.error("Couldn't schedule closing election ${election.id.id} at $at", it) }
    }

    /** Handles a task: closes and counts the election if its end time has passed. */
    suspend fun runTask(electionId: ElectionId): CloseDueResponse {
        var election = electionsDataSource.getElectionById(electionId).getOrNull()
            ?: return CloseDueResponse(closed = 0) // Deleted since.
        val closesAt = election.closesAt
        if (election.isOpen && closesAt != null && closesAt.isAfter(clock())) {
            val wait = Duration.between(clock(), closesAt)
            if (wait > ALMOST_DUE) {
                // The end time moved later: schedule that instead.
                schedule(election)
                return CloseDueResponse(closed = 0)
            }
            // Arrived a moment early (clocks differ a little): wait for the end time.
            delay(wait.toMillis())
            election = electionsDataSource.getElectionOrNotFound(electionId)
        }
        val closed = if (election.isDueToClose(clock())) closeElection(electionId) else false
        val counted = countVotes.precount(electionId).getOrThrow()
        return CloseDueResponse(closed = if (closed) 1 else 0, counted = if (counted) 1 else 0)
    }

    private companion object {
        val log = LoggerFactory.getLogger(ScheduleElectionClose::class.java)
        val DELAY_AFTER_CLOSE: Duration = Duration.ofSeconds(2)
        val MAX_SCHEDULE_AHEAD: Duration = Duration.ofDays(29)
        val ALMOST_DUE: Duration = Duration.ofSeconds(30)
    }
}
