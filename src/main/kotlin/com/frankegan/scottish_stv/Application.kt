package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.domain.EmailGuestLinks
import com.frankegan.scottish_stv.domain.CloseElection
import com.frankegan.scottish_stv.domain.CountVotesUseCase
import com.frankegan.scottish_stv.domain.ScheduleElectionClose
import com.frankegan.scottish_stv.plugins.*
import com.frankegan.scottish_stv.push.HttpPushSender
import com.frankegan.scottish_stv.push.ResultsNotifier
import io.ktor.server.application.*
import io.ktor.server.netty.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    val sqlDelightDatabase = connectToPostgres()
    val electionsDataSource: ElectionsDataSource = SqlDelightElectionsDataSource(sqlDelightDatabase)
    val authDataSource: AuthenticationDataSource = FirebaseAdmin
    val pushSubscriptions: PushSubscriptionsDataSource = SqlDelightPushSubscriptionsDataSource(sqlDelightDatabase)
    // Generated and stored on the very first startup, so there's no key to configure.
    val vapidKeys = runBlocking { pushSubscriptions.getOrCreateVapidKeys() }
    val pushSender = HttpPushSender(
        keys = vapidKeys,
        subject = environment.config.propertyOrNull("push.subject")?.getString() ?: "https://elections.frankegan.com",
        log = log,
    )
    configureContentNegotiation()
    configureStatusPages()
    configureFirebaseAuth(authDataSource)
    val resendApiKey = System.getenv("RESEND_API_KEY")?.takeIf { it.isNotBlank() }
    if (resendApiKey == null) log.warn("RESEND_API_KEY isn't set, so guest links can't be emailed")
    val emailGuestLinks = EmailGuestLinks(
        electionsDataSource,
        emailSender = resendApiKey?.let {
            ResendEmailSender(it, from = System.getenv("EMAIL_FROM") ?: "Cascade Elections <elections@frankegan.com>")
        },
        webUrl = System.getenv("WEB_URL") ?: DEFAULT_WEB_URL,
    )
    val closeElection = CloseElection(electionsDataSource, ResultsNotifier(pushSubscriptions, pushSender, log))
    val countVotes = CountVotesUseCase(electionsDataSource, authDataSource, closeElection)
    // Closing on time: each election with an end time gets a Cloud Tasks task for that time.
    val schedulerSecret = System.getenv("SCHEDULER_SECRET")?.takeIf { it.isNotBlank() }
    val closeTasksQueue = System.getenv("CLOSE_TASKS_QUEUE")?.takeIf { it.isNotBlank() }
    val apiUrl = System.getenv("API_URL")?.takeIf { it.isNotBlank() }?.trimEnd('/')
    val queue = if (schedulerSecret != null && closeTasksQueue != null && apiUrl != null) {
        CloudTasksCloseQueue(closeTasksQueue, "$apiUrl/api/v1/elections/close-scheduled", schedulerSecret)
    } else {
        log.warn("SCHEDULER_SECRET, CLOSE_TASKS_QUEUE or API_URL isn't set, so elections close only when someone opens them")
        null
    }
    val scheduleClose = ScheduleElectionClose(electionsDataSource, queue, closeElection, countVotes)
    configureRouting(
        routePrefix = "/api/v1",
        electionsDataSource = electionsDataSource,
        authDataSource = authDataSource,
        pushSubscriptions = pushSubscriptions,
        vapidPublicKey = vapidKeys.publicKeyBase64Url,
        emailGuestLinks = emailGuestLinks,
        schedulerSecret = schedulerSecret,
        closeElection = closeElection,
        countVotes = countVotes,
        scheduleClose = scheduleClose,
    )
    configureCors()
    // In the background, so startup doesn't wait on Cloud Tasks.
    if (queue != null) launch {
        runCatching { scheduleClose.scheduleAll() }
            .onSuccess { log.info("Checked close tasks for $it open elections with an end time") }
            .onFailure { log.error("Couldn't check close tasks at startup", it) }
    }
}
