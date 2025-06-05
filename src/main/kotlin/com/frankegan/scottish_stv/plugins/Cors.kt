package com.frankegan.scottish_stv.plugins

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.*
import io.ktor.server.plugins.cors.routing.*

fun Application.configureCors() {
    install(CORS) {
        allowHost("elections.frankegan.com", schemes = listOf("https"))
        allowHost("scottish-stv.firebaseapp.com", schemes = listOf("https"))
        allowHost("scottish-stv.web.app", schemes = listOf("https"))
        allowHost("localhost:3000", schemes = listOf("http"))
        allowOrigins { origin ->
            val previewChannelUrl = """^https://scottish-stv--[^/]+\.web\.app(?:/.*)?$""".toRegex()
            origin.matches(previewChannelUrl)
        }
        anyMethod()
        allowHeader(HttpHeaders.Authorization)
        allowHeader(HttpHeaders.ContentType)
        allowCredentials = true
        maxAgeInSeconds = 3600
    }
}