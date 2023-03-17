package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.UserId
import io.ktor.http.*
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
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
        }
    }
}
