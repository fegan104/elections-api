package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.domain.EmailGuestLinks
import com.frankegan.scottish_stv.plugins.*
import io.ktor.server.application.*
import io.ktor.server.netty.*

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    val sqlDelightDatabase = connectToPostgres()
    val electionsDataSource: ElectionsDataSource = SqlDelightElectionsDataSource(sqlDelightDatabase)
    val authDataSource: AuthenticationDataSource = FirebaseAdmin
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
    configureRouting(routePrefix = "/api/v1", electionsDataSource, authDataSource, emailGuestLinks = emailGuestLinks)
    configureCors()
}
