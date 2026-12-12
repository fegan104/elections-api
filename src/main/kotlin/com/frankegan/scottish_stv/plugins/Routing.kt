package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.data.AuthenticationDataSource
import com.frankegan.scottish_stv.data.ElectionsDataSource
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
import java.util.*

fun Application.configureRouting(
    routePrefix: String,
    electionsDataSource: ElectionsDataSource,
    authDataSource: AuthenticationDataSource,
    getUser: GetUser = GetUser(electionsDataSource),
    getElections: GetElections = GetElections(electionsDataSource, getUser),
    countVotes: CountVotesUseCase = CountVotesUseCase(electionsDataSource, authDataSource),
    saveBallot: SaveBallotUseCase = SaveBallotUseCase(electionsDataSource)
) {
    /** The signed-in caller's account. */
    suspend fun RoutingContext.authenticatedUser(): User {
        val firebaseUser: FirebaseUser = call.principal() ?: throw NotSignedIn()
        return getUser(firebaseUser).getOrNull() ?: throw NotSignedIn()
    }

    /** The request's election, which [user] must administer. */
    suspend fun RoutingContext.administeredElectionId(user: User): ElectionId {
        val electionId = parseElectionId(call.request.queryParameters["electionId"])
        val election = electionsDataSource.getElectionOrNotFound(electionId)
        if (user.id !in election.administrators) throw NotAdministrator()
        return electionId
    }

    routing {
        get("$routePrefix/") {
            call.respondText("Hello, 🌎!")
        }
        get("$routePrefix/elections/{electionId}") {
            val electionId = parseElectionId(call.parameters["electionId"])
            val election = electionsDataSource.getElectionOrNotFound(electionId)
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
        get("$routePrefix/elections/guest-ballot") {
            val electionId = parseElectionId(call.request.queryParameters["electionId"])
            val code = call.request.queryParameters["code"] ?: throw InvalidRequest("code is required.")
            val election = electionsDataSource.getElectionOrNotFound(electionId)
            val guest = electionsDataSource.getGuestVoter(electionId, code).getOrThrow() ?: throw GuestVoterNotFound()
            val vote = electionsDataSource.getGuestVoterBallot(guest).getOrThrow()
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(voterBallotResponse(election, vote, guestLabel = guest.label))
        }
        post("$routePrefix/elections/guest-vote") {
            val electionId = parseElectionId(call.request.queryParameters["electionId"])
            val code = call.request.queryParameters["code"] ?: throw InvalidRequest("code is required.")
            call.respond(saveBallot.asGuest(electionId, code, receiveBallot()).getOrThrow())
        }
        authenticate(FIREBASE_AUTH) {
            get("$routePrefix/users/authenticated") {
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
                val newElection = newElection(createElectionRequest, administrator = user.id)
                electionsDataSource.saveElection(newElection)
                call.respond(HttpStatusCode.Created, newElection)
            }
            post("$routePrefix/elections/vote") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser).getOrNull()
                    ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val electionId = parseElectionId(call.request.queryParameters["electionId"])
                call.respond(saveBallot(electionId, user.id, receiveBallot()).getOrThrow())
            }
            get("$routePrefix/elections/ballot") {
                val user = authenticatedUser()
                val electionId = parseElectionId(call.request.queryParameters["electionId"])
                val election = electionsDataSource.getElectionOrNotFound(electionId)
                val vote = electionsDataSource.getVoterBallot(electionId, user.id).getOrThrow()
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(voterBallotResponse(election, vote))
            }
            get("$routePrefix/elections/guest-voters") {
                val electionId = administeredElectionId(authenticatedUser())
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(electionsDataSource.getGuestVoters(electionId).getOrThrow())
            }
            post("$routePrefix/elections/guest-voters") {
                val electionId = administeredElectionId(authenticatedUser())
                val request: CreateGuestVotersRequest = try {
                    call.receive()
                } catch (e: ContentTransformationException) {
                    throw InvalidRequest("The guest list couldn't be read.")
                }
                val labels = guestLabels(request)
                val existing = electionsDataSource.getGuestVoters(electionId).getOrThrow().size
                if (existing + labels.size > MAX_GUEST_VOTERS) {
                    throw InvalidRequest("An election can have at most $MAX_GUEST_VOTERS guest links.")
                }
                call.respond(HttpStatusCode.Created, electionsDataSource.createGuestVoters(electionId, labels).getOrThrow())
            }
            delete("$routePrefix/elections/guest-voters/{guestVoterId}") {
                val electionId = administeredElectionId(authenticatedUser())
                val guestVoterId = runCatching { UserId(UUID.fromString(call.parameters["guestVoterId"])) }
                    .getOrElse { throw GuestVoterNotFound() }
                electionsDataSource.deleteGuestVoter(electionId, guestVoterId).getOrThrow()
                call.respond(HttpStatusCode.NoContent)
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
                if (election.isOpen) {
                    electionsDataSource.closeElection(election.id)
                }
                // Draw the tie-break lot as the election closes, before anyone sees a count.
                electionsDataSource.getOrStoreTieBreakSeed(election.id, ::drawTieBreakSeed).getOrThrow()

                call.respond(countVotes(electionId).getOrThrow())
            }
        }
    }
}

/** The most guest links one election can have. */
internal const val MAX_GUEST_VOTERS = 500

/** The longest guest label, so the list of voters stays readable. */
internal const val MAX_GUEST_LABEL_LENGTH = 60

/**
 * The labels for a request's new guest links: one per label (blank ones get a numbered name), then
 * [CreateGuestVotersRequest.count] more numbered ones.
 */
internal fun guestLabels(request: CreateGuestVotersRequest): List<String?> {
    if (request.count < 0) throw InvalidRequest("count can't be negative.")
    val labels = request.labels.map { it.trim().ifEmpty { null } } + List(request.count) { null }
    if (labels.isEmpty()) throw InvalidRequest("Ask for at least one guest link.")
    if (labels.size > MAX_GUEST_VOTERS) throw InvalidRequest("An election can have at most $MAX_GUEST_VOTERS guest links.")
    if (labels.any { it != null && it.length > MAX_GUEST_LABEL_LENGTH }) {
        throw InvalidRequest("Guest names can be at most $MAX_GUEST_LABEL_LENGTH characters.")
    }
    return labels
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

/** Parses an election id from a request, failing with a 400 instead of a 500 when it's malformed. */
private fun parseElectionId(raw: String?): ElectionId {
    if (raw == null) throw InvalidRequest("electionId is required.")
    return runCatching { ElectionId(UUID.fromString(raw)) }.getOrElse {
        throw InvalidRequest("electionId isn't a valid election id.")
    }
}

/**
 * Builds a new election from a request, checking that it has a name, at least one candidate, and
 * between one seat and as many seats as there are candidates.
 */
internal fun newElection(request: CreateElectionRequest, administrator: UserId): Election {
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidElection("An election needs a name.")
    val candidateNames = request.candidates.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    if (candidateNames.isEmpty()) throw InvalidElection("An election needs at least one candidate.")
    if (request.numWinners !in 1..candidateNames.size) {
        throw InvalidElection("The number of seats must be between 1 and the number of candidates.")
    }
    val electionId = ElectionId()
    return Election(
        id = electionId,
        name = name,
        candidates = candidateNames.map { candidateName ->
            ElectionCandidate(
                electionId = electionId,
                name = candidateName,
            )
        }.toSet(),
        administrators = setOf(administrator),
        numWinners = request.numWinners,
    )
}
