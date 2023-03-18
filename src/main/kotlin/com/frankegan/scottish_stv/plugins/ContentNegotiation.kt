package com.frankegan.scottish_stv.plugins

import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*

/**
 * Created by @author frankegan on 3/18/23.
 */
fun Application.configureContentNegotiation() {
    install(ContentNegotiation) {
        json()
    }
}