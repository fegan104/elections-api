package com.frankegan.scottish_stv.push

import com.frankegan.scottish_stv.data.PushSubscriptionsDataSource
import com.frankegan.scottish_stv.domain.ElectionClosedListener
import com.frankegan.scottish_stv.model.Election
import io.ktor.util.logging.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What the service worker shows (see sw/sw.ts in the web app). */
@Serializable
data class ResultsNotification(val title: String, val body: String, val url: String, val tag: String)

private fun String.ellipsize(max: Int): String = if (length <= max) this else take(max - 1).trimEnd() + "…"

internal fun resultsNotificationFor(election: Election) = ResultsNotification(
    title = "Results are in",
    // Keep the payload well under Apple's 4 KB limit, whatever the election is called.
    body = "${election.name.ellipsize(120)} has closed. See who won.",
    url = "/view-results?electionId=${election.id.id}",
    // Replaces any earlier notification for the same election instead of stacking.
    tag = "results-${election.id.id}",
)

/**
 * Sends "results are in" to every browser that asked for it, once, when an election closes. The
 * subscriptions are then deleted: an election only closes once.
 */
class ResultsNotifier(
    private val subscriptions: PushSubscriptionsDataSource,
    private val sender: PushSender,
    private val log: Logger? = null,
    private val timeoutMillis: Long = 20_000,
) : ElectionClosedListener {
    override suspend fun onElectionClosed(election: Election) {
        // A notification failing must never fail the close itself.
        runCatching { notify(election) }.onFailure { log?.error("Sending results notifications failed", it) }
    }

    private suspend fun notify(election: Election) {
        val targets = subscriptions.subscriptions(election.id)
        if (targets.isEmpty()) return
        val payload = Json.encodeToString(ResultsNotification.serializer(), resultsNotificationFor(election)).toByteArray()
        val parallel = Semaphore(16)
        val outcomes = withTimeoutOrNull(timeoutMillis) {
            coroutineScope {
                targets.map { subscription ->
                    async {
                        parallel.withPermit {
                            runCatching { sender.send(subscription, payload) }.getOrDefault(PushOutcome.Failed)
                        }
                    }
                }.awaitAll()
            }
        }
        subscriptions.deleteSubscriptions(election.id)
        log?.info(
            "Results notifications for ${election.id.id}: " +
                (outcomes?.groupingBy { it }?.eachCount()?.toString() ?: "timed out after ${timeoutMillis}ms")
        )
    }
}
