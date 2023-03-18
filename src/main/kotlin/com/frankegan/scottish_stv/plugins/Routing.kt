package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.domain.CountVotesUseCase
import com.frankegan.scottish_stv.model.*
import io.ktor.http.*
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.request.*
import java.util.*

fun Application.configureRouting(electionsDataSource: ElectionsDataSource) {
    routing {
        get("/") {
            call.respondText("Hello, 🌎!")
        }
        authenticate(FIREBASE_AUTH) {
            get("/users/{userId}") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                val pathUserId = call.parameters["userId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                if (user.id != UserId(UUID.fromString(pathUserId))) {
                    return@get call.respond(HttpStatusCode.Forbidden)
                }
                call.respond(user.toString())
            }
            get("/users/authenticated") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                call.respond(user.toString())
            }
            post("/users/create") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val userAlreadyExists = electionsDataSource.getUser(firebaseUser.id).isSuccess
                if (userAlreadyExists) {
                    return@post call.respond(HttpStatusCode.Conflict)
                }
                electionsDataSource.saveUser(firebaseUser)
                val newUser = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                call.respond(newUser.toString())
            }
            get("/elections") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                val election = electionsDataSource.getElectionsForUser(user.id).getOrNull() ?: return@get call.respond(HttpStatusCode.NoContent)
                call.respond(election)
            }
            post("/elections/create") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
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
                    administrators = createElectionRequest.administrators + user.id,
                )
                electionsDataSource.saveElection(newElection)
                call.respond(HttpStatusCode.Created, newElection)
            }
            post("/elections/{electionId}/vote") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                val electionId = ElectionId(UUID.fromString(call.parameters["electionId"]))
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
                electionsDataSource.saveRankVoteBallot(
                    electionId,
                    user.id,
                    ballot
                )
                call.respond(ballot)
            }
            get("/elections/{electionId}/results") {
                val firebaseUser: FirebaseUser = call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                val user = electionsDataSource.getUser(firebaseUser.id).getOrThrow()
                val usersElections = electionsDataSource.getElectionsForUser(user.id).getOrThrow()
                val electionId = ElectionId(UUID.fromString(call.parameters["electionId"]))
                if (electionId !in usersElections.map { it.id }) {
                    return@get call.respond(HttpStatusCode.Unauthorized)
                }
                val numWinners = call.request.queryParameters["numWinners"]?.toIntOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest)
                val countVotes = CountVotesUseCase(electionsDataSource)
                val resultReceipt = ResultReceipt()
                electionsDataSource.updateReceipt(electionId, resultReceipt)
                val electionResult = countVotes(electionId, numWinners)
                call.respond(electionResult)
            }
        }
    }
}
