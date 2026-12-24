package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.domain.*
import com.frankegan.scottish_stv.model.ApiErrorResponse
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.response.*

/** The HTTP status for each [ElectionError]. */
fun ElectionError.httpStatus(): HttpStatusCode = when (this) {
    is InvalidRequest, is InvalidBallot, is InvalidElection, is GuestHasNoEmail, is InvalidPushSubscription, is InvalidPhoto -> HttpStatusCode.BadRequest
    is EmailNotConfigured, is PhotosNotConfigured -> HttpStatusCode.ServiceUnavailable
    is ElectionNotFound, is GuestVoterNotFound -> HttpStatusCode.NotFound
    is PhotoLimitReached -> HttpStatusCode.TooManyRequests
    is NotSignedIn -> HttpStatusCode.Unauthorized
    is NotAdministrator, is InviteOnly, is SignInRequired -> HttpStatusCode.Forbidden
    is ElectionClosed, is AlreadyVoted, is GuestVoterUsed, is ElectionHasVotes -> HttpStatusCode.Conflict
}

/**
 * Turns an [ElectionError] thrown from a route into its status and an [ApiErrorResponse] body.
 * Anything else is logged and answered with a bare 500.
 */
fun Application.configureStatusPages() {
    install(StatusPages) {
        exception<ElectionError> { call, cause ->
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(cause.httpStatus(), ApiErrorResponse(cause.code, cause.message.orEmpty()))
        }
        // A body that doesn't match what the route expects is the client's mistake, not a 500.
        exception<BadRequestException> { call, cause ->
            call.application.log.warn("Bad request on ${call.request.local.uri}", cause)
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HttpStatusCode.BadRequest, ApiErrorResponse("invalid_request", "The request couldn't be read."))
        }
        exception<Throwable> { call, cause ->
            call.application.log.error("Unhandled error on ${call.request.local.uri}", cause)
            call.respond(HttpStatusCode.InternalServerError)
        }
    }
}
