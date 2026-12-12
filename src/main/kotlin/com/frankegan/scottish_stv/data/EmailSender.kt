package com.frankegan.scottish_stv.data

import io.ktor.client.*
import io.ktor.client.engine.apache.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/** An email to send. */
data class OutgoingEmail(
    val to: String,
    val subject: String,
    val text: String,
    val html: String,
)

/** Sends emails. */
interface EmailSender {
    /** Sends [emails] and returns, for each one in order, whether it was accepted for delivery. */
    suspend fun send(emails: List<OutgoingEmail>): List<Boolean>
}

/**
 * Sends email through Resend's REST API (https://resend.com/docs/api-reference/emails/send-batch-emails),
 * up to 100 emails per request. A request that fails (bad key, unverified domain, daily quota
 * reached…) marks its emails as not sent, and the reason is logged.
 */
class ResendEmailSender(
    private val apiKey: String,
    private val from: String,
    private val client: HttpClient = HttpClient(Apache),
    private val baseUrl: String = "https://api.resend.com",
) : EmailSender {

    private val log = LoggerFactory.getLogger(ResendEmailSender::class.java)

    @Serializable
    private data class ResendEmail(val from: String, val to: List<String>, val subject: String, val text: String, val html: String)

    override suspend fun send(emails: List<OutgoingEmail>): List<Boolean> =
        emails.chunked(BATCH_SIZE).flatMap { chunk ->
            val body = chunk.map { ResendEmail(from, listOf(it.to), it.subject, it.text, it.html) }
            val sent = runCatching {
                val response = client.post("$baseUrl/emails/batch") {
                    bearerAuth(apiKey)
                    contentType(ContentType.Application.Json)
                    setBody(Json.encodeToString(body))
                }
                if (!response.status.isSuccess()) {
                    log.warn("Resend refused ${chunk.size} emails: ${response.status} ${response.bodyAsText()}")
                }
                response.status.isSuccess()
            }.getOrElse { error ->
                log.warn("Sending ${chunk.size} emails through Resend failed", error)
                false
            }
            List(chunk.size) { sent }
        }

    companion object {
        /** The most emails Resend accepts in one batch request. */
        const val BATCH_SIZE = 100
    }
}
