package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.ElectionId
import com.google.auth.oauth2.GoogleCredentials
import io.ktor.client.*
import io.ktor.client.engine.apache.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant

/** Wakes the API at a given time to close an election. */
interface CloseTaskQueue {
    /**
     * Asks for a call to close [electionId] at [at]. [taskId] names the task: asking again with
     * the same id does nothing, so retries never make a second task.
     */
    suspend fun enqueue(taskId: String, electionId: ElectionId, at: Instant)
}

/**
 * A Cloud Tasks queue (https://cloud.google.com/tasks/docs/reference/rest/v2/projects.locations.queues.tasks/create).
 * Each task is an HTTP POST to [closeUrl] with the election's id and the scheduler secret, sent at
 * its scheduled time and retried by Cloud Tasks if the API fails. Authenticates as the Cloud Run
 * service's own account, which needs the Cloud Tasks Enqueuer role.
 */
class CloudTasksCloseQueue(
    /** projects/PROJECT/locations/REGION/queues/QUEUE */
    private val queuePath: String,
    /** The full URL of the close-scheduled route. */
    private val closeUrl: String,
    private val schedulerSecret: String,
    private val client: HttpClient = HttpClient(Apache),
    private val accessToken: suspend () -> String = ::defaultAccessToken,
) : CloseTaskQueue {

    @Serializable
    private data class CreateTask(val task: Task)

    @Serializable
    private data class Task(val name: String, val scheduleTime: String, val httpRequest: HttpRequest)

    @Serializable
    private data class HttpRequest(val url: String, val httpMethod: String, val headers: Map<String, String>)

    override suspend fun enqueue(taskId: String, electionId: ElectionId, at: Instant) {
        val body = CreateTask(
            Task(
                name = "$queuePath/tasks/$taskId",
                scheduleTime = at.toString(),
                httpRequest = HttpRequest(
                    url = "$closeUrl?electionId=${electionId.id}",
                    httpMethod = "POST",
                    headers = mapOf(SCHEDULER_SECRET_HEADER to schedulerSecret),
                ),
            )
        )
        val response = client.post("https://cloudtasks.googleapis.com/v2/$queuePath/tasks") {
            bearerAuth(accessToken())
            contentType(ContentType.Application.Json)
            setBody(Json.encodeToString(body))
        }
        // 409: a task with this id was already made, which is what we want.
        if (!response.status.isSuccess() && response.status != HttpStatusCode.Conflict) {
            error("Cloud Tasks refused task $taskId: ${response.status} ${response.bodyAsText()}")
        }
    }

    private companion object {
        private val credentials by lazy {
            GoogleCredentials.getApplicationDefault().createScoped("https://www.googleapis.com/auth/cloud-platform")
        }

        /** The Cloud Run service account's token, from the metadata server. */
        suspend fun defaultAccessToken(): String = withContext(Dispatchers.IO) {
            credentials.refreshIfExpired()
            credentials.accessToken.tokenValue
        }
    }
}

/** The header the scheduler secret is sent in, by Cloud Tasks and by a manual call. */
const val SCHEDULER_SECRET_HEADER = "X-Scheduler-Secret"
