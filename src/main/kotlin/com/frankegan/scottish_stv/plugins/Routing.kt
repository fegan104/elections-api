package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.model.FirebaseUser
import io.ktor.http.*
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.application.*
import io.ktor.server.auth.*

fun Application.configureRouting() {
    routing {
        get("/") {
            call.respondText("Hello, 🌎!")
        }
        authenticate(FIREBASE_AUTH) {
            get("/authenticated") {
                val user: FirebaseUser = call.principal() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                call.respond("User is authenticated: $user")
            }
        }
    }
}
