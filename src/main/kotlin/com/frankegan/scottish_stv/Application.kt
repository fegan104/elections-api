package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.FirebaseAdmin
import com.frankegan.scottish_stv.plugins.configureFirebaseAuth
import com.frankegan.scottish_stv.plugins.configureRouting
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*

fun main() {
    embeddedServer(
        Netty,
        port = 8080,
        host = "0.0.0.0",
        module = Application::module
    ).start(wait = true)
}

fun Application.module() {
    FirebaseAdmin.init()
    configureFirebaseAuth()
    configureRouting()
}
