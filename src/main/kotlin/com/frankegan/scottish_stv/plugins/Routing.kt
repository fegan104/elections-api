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
    createUser: CreateUser = CreateUser(electionsDataSource),
    getElections: GetElections = GetElections(electionsDataSource),
    countVotes: CountVotesUseCase = CountVotesUseCase(electionsDataSource, authDataSource),
    saveBallot: SaveBallotUseCase = SaveBallotUseCase(electionsDataSource)
) {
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
            val requestedNumWinners = call.request.queryParameters["numWinners"]?.let {
                it.toIntOrNull() ?: throw InvalidRequest("numWinners must be a number.")
            }
            val electionId = parseElectionId(call.request.queryParameters["electionId"])

            val winnersResponse = countVotes(electionId, requestedNumWinners).getOrThrow()
            // A closed election's results never change, so they can be cached; an open one's can't.
            call.response.header(
                HttpHeaders.CacheControl,
                if (winnersResponse.election.isOpen) "no-store" else "public, max-age=604800",
            )
            call.respond(winnersResponse)
        }
        authenticate(FIREBASE_AUTH) {
            get("$routePrefix/users/authenticated") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser.id).onFailure { reason ->
                    this@configureRouting.log.debug("FirebaseId = ${firebaseUser.id}")
                    this@configureRouting.log.error("Failed to get authenticated user", reason)
                }.getOrNull() ?: return@get call.respond(HttpStatusCode.Forbidden)
                return@get call.respond(HttpStatusCode.OK, user)
            }
            post("$routePrefix/users/create") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                createUser(firebaseUser).fold(
                    onSuccess = { user ->
                        call.respond(user)
                    },
                    onFailure = {
                        call.respond(HttpStatusCode.Conflict)
                    }
                )
            }
            get("$routePrefix/users/{userId}") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = getUser(firebaseUser.id).getOrNull() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val pathUserId = call.parameters["userId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                if (user.id != UserId(UUID.fromString(pathUserId))) {
                    return@get call.respond(HttpStatusCode.Forbidden)
                }
                call.respond(user)
            }
            get("$routePrefix/elections") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                getElections(firebaseUser.id).fold(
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
                val user = electionsDataSource.getUser(firebaseUser.id).getOrNull() ?: return@post call.respond(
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
                val user = electionsDataSource.getUser(firebaseUser.id).getOrNull()
                    ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val electionId = parseElectionId(call.request.queryParameters["electionId"])

                val voteRequests: List<RankedVoteRequest> = try {
                    call.receive()
                } catch (e: ContentTransformationException) {
                    throw InvalidBallot("The ballot couldn't be read.")
                }
                val ballot = Ballot(
                    rankings = voteRequests.map { vote ->
                        BallotRanking(
                            candidateId = vote.candidateId,
                            rank = vote.rank,
                        )
                    }
                )
                call.respond(saveBallot(electionId, user.id, ballot).getOrThrow())
            }
            post("$routePrefix/elections/close") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@post call.respond(
                    HttpStatusCode.Unauthorized
                )
                val user = electionsDataSource.getUser(firebaseUser.id).getOrNull()
                    ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val electionId = parseElectionId(call.request.queryParameters["electionId"])
                val requestedNumWinners = call.request.queryParameters["numWinners"]?.toIntOrNull()

                val election = electionsDataSource.getElectionOrNotFound(electionId)
                if (user.id !in election.administrators) throw NotAdministrator()
                if (election.isOpen) {
                    electionsDataSource.closeElection(election.id)
                }
                // Draw the tie-break lot as the election closes, before anyone sees a count.
                electionsDataSource.getOrStoreTieBreakSeed(election.id, ::drawTieBreakSeed).getOrThrow()

                if (election.numWinners != null || requestedNumWinners != null) {
                    call.respond(countVotes(electionId, requestedNumWinners).getOrThrow())
                } else {
                    call.respond(HttpStatusCode.OK)
                }
            }
        }
    }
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
