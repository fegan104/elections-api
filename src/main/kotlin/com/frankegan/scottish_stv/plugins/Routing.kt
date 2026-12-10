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
            runCatching {
                ElectionId(UUID.fromString(call.parameters["electionId"]))
            }.flatMap { electionId ->
                electionsDataSource.getElectionById(electionId)
            }.fold(
                onSuccess = { election ->
                    call.response.header("Cache-Control", "public, max-age=604800")
                    call.respond(election)
                },
                onFailure = {
                    call.respond(HttpStatusCode.NoContent)
                }
            )
        }
        get("$routePrefix/elections/results") {
            val numWinners = call.request.queryParameters["numWinners"]?.toIntOrNull()?.takeIf { it >= 1 }
                ?: return@get call.respond(HttpStatusCode.BadRequest)
            val electionId = ElectionId(call.request.queryParameters["electionId"]) ?: return@get call.respond(
                HttpStatusCode.BadRequest
            )

            countVotes(electionId, numWinners).fold(
                onSuccess = { winnersResponse ->
                    if (!winnersResponse.election.isOpen) {
                        call.response.header("Cache-Control", "public, max-age=604800")
                    }
                    call.respond(winnersResponse)
                },
                onFailure = {
                    application.log.error(it)
                    call.respond(HttpStatusCode.InternalServerError)
                }
            )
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
                    return@post call.respond(HttpStatusCode.BadRequest)
                }
                val electionId = ElectionId()
                val newElection = Election(
                    id = electionId,
                    name = createElectionRequest.name,
                    candidates = createElectionRequest.candidates.map { candidateName ->
                        ElectionCandidate(
                            electionId = electionId,
                            name = candidateName,
                        )
                    }.toSet(),
                    administrators = setOf(user.id),
                )
                electionsDataSource.saveElection(newElection)
                call.respond(HttpStatusCode.Created, newElection)
            }
            post("$routePrefix/elections/vote") {
                val firebaseUser: FirebaseUser =
                    call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                val electionId = call.request.queryParameters["electionId"]
                    ?.let { ElectionId(UUID.fromString(it)) }
                    ?: return@post call.respond(HttpStatusCode.BadRequest)

                val voteRequests: List<RankedVoteRequest> = try {
                    call.receive()
                } catch (e: ContentTransformationException) {
                    return@post call.respond(HttpStatusCode.BadRequest)
                }
                val ballot = Ballot(
                    rankings = voteRequests.map { vote ->
                        BallotRanking(
                            candidateId = vote.candidateId,
                            rank = vote.rank,
                        )
                    }
                )
                saveBallot(electionId, user.id, ballot).fold(
                    onSuccess = { call.respond(it) },
                    onFailure = { call.respond(HttpStatusCode.InternalServerError) }
                )
            }
            post("$routePrefix/elections/close") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@post call.respond(
                    HttpStatusCode.Unauthorized
                )
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                val electionId = call.request.queryParameters["electionId"]
                    ?.let { ElectionId(UUID.fromString(it)) }
                    ?: return@post call.respond(HttpStatusCode.BadRequest)
                val numWinners = call.request.queryParameters["numWinners"]?.toIntOrNull()?.takeIf { it >= 1 }

                electionsDataSource.getElectionsForUser(user.id).mapCatching { elections ->
                    elections.first { it.id == electionId }
                }.mapCatching { election ->
                    if (election.isOpen) {
                        electionsDataSource.closeElection(election.id)
                    }
                    // Draw the tie-break lot as the election closes, before anyone sees a count.
                    electionsDataSource.getOrStoreTieBreakSeed(election.id, ::drawTieBreakSeed).getOrThrow()
                }.fold(
                    onSuccess = {
                        if (numWinners != null) {
                            countVotes(electionId, numWinners).fold(
                                onSuccess = { winners -> call.respond(winners) },
                                onFailure = {
                                    application.log.error(it)
                                    call.respond(HttpStatusCode.Forbidden)
                                }
                            )
                        } else {
                            call.respond(HttpStatusCode.OK)
                        }
                    },
                    onFailure = {
                        application.log.error(it)
                        call.respond(HttpStatusCode.InternalServerError)
                    },
                )
            }
        }
    }
}
