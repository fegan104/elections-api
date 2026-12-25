package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.data.AuthenticationDataSource
import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.PushSubscriptionsDataSource
import com.frankegan.scottish_stv.data.SCHEDULER_SECRET_HEADER
import com.frankegan.scottish_stv.push.pushSubscriptionProblem
import com.frankegan.scottish_stv.domain.*
import com.frankegan.scottish_stv.model.*
import com.google.firebase.auth.FirebaseAuth
import io.ktor.http.*
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.request.*
import io.ktor.util.logging.*
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import java.time.Instant
import java.util.*

fun Application.configureRouting(
    routePrefix: String,
    electionsDataSource: ElectionsDataSource,
    authDataSource: AuthenticationDataSource,
    /** The current time. Tests replace it to move past an election's end time. */
    clock: () -> Instant = Instant::now,
    /** Every way an election closes goes through this one instance. */
    closeElection: CloseElection = CloseElection(electionsDataSource, clock = clock),
    getUser: GetUser = GetUser(electionsDataSource),
    getElections: GetElections = GetElections(electionsDataSource, getUser, closeElection),
    countVotes: CountVotesUseCase = CountVotesUseCase(electionsDataSource, authDataSource, closeElection),
    saveBallot: SaveBallotUseCase = SaveBallotUseCase(electionsDataSource, closeElection),
    /** Uploaded photos. Null turns those routes off. */
    photos: Photos? = null,
    editElection: EditElection = EditElection(electionsDataSource, closeElection, clock, photos),
    emailGuestLinks: EmailGuestLinks = EmailGuestLinks(electionsDataSource, emailSender = null, webUrl = DEFAULT_WEB_URL),
    /** Where "results are in" subscriptions are kept. Null turns those routes off. */
    pushSubscriptions: PushSubscriptionsDataSource? = null,
    /** The server's VAPID public key, which browsers subscribe with. */
    vapidPublicKey: String? = null,
    /**
     * The secret Cloud Tasks (or a person) sends in the [SCHEDULER_SECRET_HEADER] header to run the
     * close routes. Null turns those routes off.
     */
    schedulerSecret: String? = null,
    /** Schedules each election's close. Without a queue, elections close only when someone looks. */
    scheduleClose: ScheduleElectionClose =
        ScheduleElectionClose(electionsDataSource, queue = null, closeElection, countVotes, clock),
    runScheduledWork: RunScheduledWork = RunScheduledWork(electionsDataSource, closeElection, countVotes),
) {
    /** The signed-in caller's account. */
    suspend fun RoutingContext.authenticatedUser(): User {
        val firebaseUser: FirebaseUser = call.principal() ?: throw NotSignedIn()
        return getUser(firebaseUser).getOrNull() ?: throw NotSignedIn()
    }

    /** The request's election, which [user] must administer. */
    suspend fun RoutingContext.administeredElection(user: User): Election {
        val electionId = parseElectionId(call.request.queryParameters["electionId"])
        val election = electionsDataSource.getElectionOrNotFound(electionId)
        if (user.id !in election.administrators) throw NotAdministrator()
        return election
    }

    /** The id of the request's election, which [user] must administer. */
    suspend fun RoutingContext.administeredElectionId(user: User): ElectionId = administeredElection(user).id

    routing {
        get("$routePrefix/") {
            call.respondText("Hello, 🌎!")
        }
        get("$routePrefix/elections/{electionId}") {
            val electionId = parseElectionId(call.parameters["electionId"])
            val election = closeElection.closeIfDue(electionsDataSource.getElectionOrNotFound(electionId))
            // An election changes while it's open (status, voters), and Firebase Hosting's CDN would
            // keep serving a publicly cached copy after it closes, so never cache it.
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(election)
        }
        get("$routePrefix/elections/results") {
            val electionId = parseElectionId(call.request.queryParameters["electionId"])

            val winnersResponse = countVotes(electionId).getOrThrow()
            // A closed election's results never change, so they can be cached; an open one's can't.
            call.response.header(
                HttpHeaders.CacheControl,
                if (winnersResponse.election.isOpen) "no-store" else "public, max-age=604800",
            )
            call.respond(winnersResponse)
        }
        // Guests vote through a link with a one-time code instead of signing in.
        get("$routePrefix/elections/guest-voter") {
            val electionId = parseElectionId(call.request.queryParameters["electionId"])
            val code = call.request.queryParameters["code"] ?: throw InvalidRequest("code is required.")
            electionsDataSource.getElectionOrNotFound(electionId)
            val guest = electionsDataSource.getGuestVoter(electionId, code).getOrThrow() ?: throw GuestVoterNotFound()
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(GuestVoterResponse(label = guest.label, hasVoted = guest.hasVoted))
        }
        post("$routePrefix/elections/guest-vote") {
            val electionId = parseElectionId(call.request.queryParameters["electionId"])
            val code = call.request.queryParameters["code"] ?: throw InvalidRequest("code is required.")
            call.respond(saveBallot.asGuest(electionId, code, receiveBallot()).getOrThrow())
        }
        // Called by the Cloud Tasks task scheduled for an election's end time: closes the election
        // (sending "results are in" notifications on time) and counts it, so nobody waits for the
        // count. Only callers with the secret: counting is the slowest thing the API does.
        post("$routePrefix/elections/close-scheduled") {
            val secret = schedulerSecret ?: return@post call.respond(HttpStatusCode.NotFound)
            if (!secretsMatch(call.request.headers[SCHEDULER_SECRET_HEADER], secret)) {
                return@post call.respond(HttpStatusCode.Unauthorized)
            }
            val electionId = parseElectionId(call.request.queryParameters["electionId"])
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(scheduleClose.runTask(electionId))
        }
        // A catch-up sweep, for running by hand if tasks were ever lost: closes every election past
        // its end time and counts closed elections that have no stored result. Same secret.
        post("$routePrefix/elections/close-due") {
            val secret = schedulerSecret ?: return@post call.respond(HttpStatusCode.NotFound)
            if (!secretsMatch(call.request.headers[SCHEDULER_SECRET_HEADER], secret)) {
                return@post call.respond(HttpStatusCode.Unauthorized)
            }
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(runScheduledWork())
        }
        get("$routePrefix/push/public-key") {
            val publicKey = vapidPublicKey ?: return@get call.respond(HttpStatusCode.NotFound)
            // The key never changes once generated.
            call.response.header(HttpHeaders.CacheControl, "public, max-age=86400")
            call.respond(PushPublicKey(publicKey))
        }
        authenticate(FIREBASE_AUTH) {
            get("$routePrefix/users/authenticated") {
                // Anonymous voters ask too, to find out whether they've already voted.
                val anonymousUser: AnonymousFirebaseUser? = call.principal()
                if (anonymousUser != null) return@get call.respond(getUser(anonymousUser).getOrThrow())
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser).onFailure { reason ->
                    this@configureRouting.log.debug("FirebaseId = ${firebaseUser.id}")
                    this@configureRouting.log.error("Failed to get authenticated user", reason)
                }.getOrNull() ?: return@get call.respond(HttpStatusCode.Forbidden)
                return@get call.respond(HttpStatusCode.OK, user)
            }
            post("$routePrefix/users/create") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                // Signed-in users are registered on their first request, so the sign-up form's call
                // can arrive after that. Answer it with the existing user instead of a conflict.
                val user = getUser(firebaseUser).getOrThrow()
                call.respond(user)
            }
            // The body is the image itself (JPEG or PNG). The photo can then be given to a candidate
            // by its id; one that isn't used within a day is deleted.
            post("$routePrefix/photos") {
                val user = authenticatedUser()
                val id = (photos ?: throw PhotosNotConfigured()).upload(user.id, receivePhoto())
                call.respond(HttpStatusCode.Created, PhotoResponse(id))
            }
            // Same body, but the photo becomes the caller's profile photo.
            post("$routePrefix/users/photo") {
                val user = authenticatedUser()
                val id = (photos ?: throw PhotosNotConfigured()).uploadProfilePhoto(user.id, receivePhoto())
                call.respond(HttpStatusCode.Created, PhotoResponse(id))
            }
            delete("$routePrefix/users/photo") {
                val user = authenticatedUser()
                photos?.removeProfilePhoto(user.id)
                call.respond(HttpStatusCode.NoContent)
            }
            get("$routePrefix/users/{userId}") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser).getOrNull() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val pathUserId = call.parameters["userId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                if (user.id != UserId(UUID.fromString(pathUserId))) {
                    return@get call.respond(HttpStatusCode.Forbidden)
                }
                call.respond(user)
            }
            get("$routePrefix/elections") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                getElections(firebaseUser).fold(
                    onSuccess = { elections ->
                        call.respond(elections)
                    },
                    onFailure = {
                        call.respond(HttpStatusCode.NoContent)
                    }
                )
            }
            post("$routePrefix/elections/create") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser).getOrNull() ?: return@post call.respond(
                    HttpStatusCode.Unauthorized
                )
                val createElectionRequest: CreateElectionRequest = try {
                    call.receive()
                } catch (e: ContentTransformationException) {
                    throw InvalidRequest("The election couldn't be read.")
                }
                val newElection = newElection(createElectionRequest, administrator = user.id, now = clock())
                photos.requireUsable(newElection.candidates.mapNotNull { it.photoId }, user.id)
                electionsDataSource.saveElection(newElection)
                scheduleClose.schedule(newElection)
                call.respond(HttpStatusCode.Created, newElection)
            }
            post("$routePrefix/elections/edit") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser).getOrNull()
                    ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val electionId = parseElectionId(call.request.queryParameters["electionId"])
                val request: EditElectionRequest = try {
                    call.receive()
                } catch (e: ContentTransformationException) {
                    throw InvalidRequest("The election couldn't be read.")
                }
                val edited = editElection(electionId, user.id, request).getOrThrow()
                scheduleClose.schedule(edited)
                call.respond(edited)
            }
            post("$routePrefix/elections/vote") {
                val anonymousUser: AnonymousFirebaseUser? = call.principal()
                val user = if (anonymousUser != null) {
                    getUser(anonymousUser).getOrThrow()
                } else {
                    val firebaseUser: FirebaseUser =
                        call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    getUser(firebaseUser).getOrNull() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                }
                val electionId = parseElectionId(call.request.queryParameters["electionId"])
                val ballot = receiveBallot()
                call.respond(saveBallot(electionId, user.id, ballot, isAnonymous = anonymousUser != null).getOrThrow())
            }
            get("$routePrefix/elections/guest-voters") {
                val electionId = administeredElectionId(authenticatedUser())
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(electionsDataSource.getGuestVoters(electionId).getOrThrow())
            }
            post("$routePrefix/elections/guest-voters") {
                val election = administeredElection(authenticatedUser())
                val request: CreateGuestVotersRequest = try {
                    call.receive()
                } catch (e: ContentTransformationException) {
                    throw InvalidRequest("The guest list couldn't be read.")
                }
                val newGuests = newGuestVoters(request)
                if (newGuests.any { it.email != null } && !emailGuestLinks.isConfigured) throw EmailNotConfigured()
                val existing = electionsDataSource.getGuestVoters(election.id).getOrThrow().size
                if (existing + newGuests.size > MAX_GUEST_VOTERS) {
                    throw InvalidRequest("An election can have at most $MAX_GUEST_VOTERS guest links.")
                }
                val created = electionsDataSource.createGuestVoters(election.id, newGuests).getOrThrow()
                // The links exist even if some emails fail; those show as not emailed and can be sent again.
                val result = if (created.any { it.email != null }) emailGuestLinks(election, created) else created
                call.respond(HttpStatusCode.Created, result)
            }
            post("$routePrefix/elections/guest-voters/{guestVoterId}/email") {
                val election = administeredElection(authenticatedUser())
                val guestVoterId = runCatching { UserId(UUID.fromString(call.parameters["guestVoterId"])) }
                    .getOrElse { throw GuestVoterNotFound() }
                val guest = electionsDataSource.getGuestVoters(election.id).getOrThrow().firstOrNull { it.id == guestVoterId }
                    ?: throw GuestVoterNotFound()
                if (guest.email == null) throw GuestHasNoEmail()
                if (guest.hasVoted) throw GuestVoterUsed()
                call.respond(emailGuestLinks(election, listOf(guest)).single())
            }
            delete("$routePrefix/elections/guest-voters/{guestVoterId}") {
                val electionId = administeredElectionId(authenticatedUser())
                val guestVoterId = runCatching { UserId(UUID.fromString(call.parameters["guestVoterId"])) }
                    .getOrElse { throw GuestVoterNotFound() }
                electionsDataSource.deleteGuestVoter(electionId, guestVoterId).getOrThrow()
                call.respond(HttpStatusCode.NoContent)
            }
            // Archiving hides an election from its administrators' elections list (the web app shows
            // archived ones on request). It changes nothing else, so it works on open elections too.
            post("$routePrefix/elections/archive") {
                val election = administeredElection(authenticatedUser())
                electionsDataSource.setElectionArchived(election.id, isArchived = true).getOrThrow()
                call.respond(election.copy(isArchived = true))
            }
            post("$routePrefix/elections/unarchive") {
                val election = administeredElection(authenticatedUser())
                electionsDataSource.setElectionArchived(election.id, isArchived = false).getOrThrow()
                call.respond(election.copy(isArchived = false))
            }
            post("$routePrefix/elections/close") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@post call.respond(
                    HttpStatusCode.Unauthorized
                )
                val user = getUser(firebaseUser).getOrNull()
                    ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val electionId = parseElectionId(call.request.queryParameters["electionId"])

                val election = electionsDataSource.getElectionOrNotFound(electionId)
                if (user.id !in election.administrators) throw NotAdministrator()
                closeElection(election.id)

                call.respond(countVotes(electionId).getOrThrow())
            }
            if (pushSubscriptions != null) {
                // Turn "results are in" notifications on or off for one election, in one browser.
                post("$routePrefix/elections/notifications/subscribe") {
                    val firebaseUser: FirebaseUser =
                        call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val user = getUser(firebaseUser).getOrThrow()
                    val electionId = parseElectionId(call.request.queryParameters["electionId"])
                    val subscription: PushSubscription = try {
                        call.receive()
                    } catch (e: ContentTransformationException) {
                        throw InvalidPushSubscription("The push subscription couldn't be read.")
                    }
                    pushSubscriptionProblem(subscription)?.let { throw InvalidPushSubscription(it) }
                    val election = electionsDataSource.getElectionOrNotFound(electionId)
                    if (!election.isOpen) throw ElectionClosed("This election has already closed, so its results are in.")
                    pushSubscriptions.subscribe(electionId, user.id, subscription)
                    call.respond(PushSubscriptionStatus(subscribed = true))
                }
                post("$routePrefix/elections/notifications/unsubscribe") {
                    call.principal<FirebaseUser>() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val electionId = parseElectionId(call.request.queryParameters["electionId"])
                    pushSubscriptions.unsubscribe(electionId, call.receivePushEndpoint())
                    call.respond(PushSubscriptionStatus(subscribed = false))
                }
                post("$routePrefix/elections/notifications/status") {
                    call.principal<FirebaseUser>() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val electionId = parseElectionId(call.request.queryParameters["electionId"])
                    val subscribed = pushSubscriptions.isSubscribed(electionId, call.receivePushEndpoint())
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respond(PushSubscriptionStatus(subscribed))
                }
            }
        }
    }
}

/** Compares in constant time, so response timing doesn't reveal how much of a guess was right. */
private fun secretsMatch(given: String?, expected: String): Boolean =
    given != null && java.security.MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())

/** The most guest links one election can have. */
internal const val MAX_GUEST_VOTERS = 500

/** The longest guest label, so the list of voters stays readable. */
internal const val MAX_GUEST_LABEL_LENGTH = 60

/** Where guest links point when no WEB_URL is configured. */
const val DEFAULT_WEB_URL = "https://elections.frankegan.com"

/** A loose check that catches typos like a missing @ or domain; the email service does the rest. */
private val EMAIL_PATTERN = Regex("^[^@\\s<>]+@[^@\\s<>]+\\.[^@\\s<>]+$")

/**
 * The new guest links a request asks for: one per label (blank ones get a numbered name), one per
 * invitee (emailed to them), then [CreateGuestVotersRequest.count] more numbered ones.
 */
internal fun newGuestVoters(request: CreateGuestVotersRequest): List<NewGuestVoter> {
    if (request.count < 0) throw InvalidRequest("count can't be negative.")
    val invitees = request.invitees.map { invitee ->
        val email = invitee.email.trim()
        if (email.length > 254 || !EMAIL_PATTERN.matches(email)) throw InvalidRequest("\"$email\" isn't an email address.")
        NewGuestVoter(label = invitee.name?.trim()?.ifEmpty { null }, email = email)
    }
    val duplicate = invitees.groupBy { it.email!!.lowercase() }.entries.firstOrNull { it.value.size > 1 }
    if (duplicate != null) throw InvalidRequest("${duplicate.key} is on the list more than once.")
    val guests = request.labels.map { NewGuestVoter(it.trim().ifEmpty { null }) } +
        invitees +
        List(request.count) { NewGuestVoter(null) }
    if (guests.isEmpty()) throw InvalidRequest("Ask for at least one guest link.")
    if (guests.size > MAX_GUEST_VOTERS) throw InvalidRequest("An election can have at most $MAX_GUEST_VOTERS guest links.")
    if (guests.any { it.label != null && it.label.length > MAX_GUEST_LABEL_LENGTH }) {
        throw InvalidRequest("Guest names can be at most $MAX_GUEST_LABEL_LENGTH characters.")
    }
    return guests
}

/** Reads a ballot from the request body. */
private suspend fun RoutingContext.receiveBallot(): Ballot {
    val voteRequests: List<RankedVoteRequest> = try {
        call.receive()
    } catch (e: ContentTransformationException) {
        throw InvalidBallot("The ballot couldn't be read.")
    }
    return Ballot(
        rankings = voteRequests.map { vote ->
            BallotRanking(candidateId = vote.candidateId, rank = vote.rank)
        }
    )
}

/** Reads an uploaded photo, stopping as soon as it's too large instead of holding all of it. */
private suspend fun RoutingContext.receivePhoto(): ByteArray {
    val bytes = call.receiveChannel().readRemaining(MAX_PHOTO_BYTES + 1L).readByteArray()
    if (bytes.size > MAX_PHOTO_BYTES) throw InvalidPhoto("That photo is too large.")
    return bytes
}

/** Reads a `{"endpoint": ...}` body. The endpoint goes in the body because it's a long URL. */
private suspend fun ApplicationCall.receivePushEndpoint(): String = try {
    receive<PushEndpoint>().endpoint
} catch (e: ContentTransformationException) {
    throw InvalidPushSubscription("The push subscription couldn't be read.")
}

/** Parses an election id from a request, failing with a 400 instead of a 500 when it's malformed. */
private fun parseElectionId(raw: String?): ElectionId {
    if (raw == null) throw InvalidRequest("electionId is required.")
    return runCatching { ElectionId(UUID.fromString(raw)) }.getOrElse {
        throw InvalidRequest("electionId isn't a valid election id.")
    }
}

/**
 * Builds a new election from a request, checking it with [validateElectionDetails].
 */
internal fun newElection(request: CreateElectionRequest, administrator: UserId, now: Instant = Instant.now()): Election {
    val details = validateElectionDetails(
        name = request.name,
        candidates = request.candidates,
        numWinners = request.numWinners,
        closesAt = request.closesAt,
        now = now,
    )
    val electionId = ElectionId()
    return Election(
        id = electionId,
        name = details.name,
        candidates = details.candidates.map { candidate ->
            ElectionCandidate(
                electionId = electionId,
                name = candidate.name,
                description = candidate.description,
                photoId = candidate.photoId,
            )
        }.toSet(),
        administrators = setOf(administrator),
        numWinners = details.numWinners,
        closesAt = details.closesAt,
        isPrivate = request.isPrivate,
        showVoters = request.showVoters,
        allowsAnonymous = request.allowsAnonymous && !request.isPrivate,
    )
}
