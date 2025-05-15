package com.frankegan.scottish_stv.plugins

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.cors.routing.*

fun Application.configureCors() {
    install(CORS) {
        allowHost("elections.frankegan.com", schemes = listOf("https"))
        allowHost("scottish-stv.firebaseapp.com", schemes = listOf("https"))
        allowHost("scottish-stv.web.app", schemes = listOf("https"))
        allowHost("localhost:3000", schemes = listOf("http"))
        allowMethod(HttpMethod.Options)
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowMethod(HttpMethod.Patch)
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        allowCredentials = true // If you need to send cookies or authorization headers.
        maxAgeInSeconds = 3600
    }
}