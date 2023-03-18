package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.FirebaseAdmin
import com.frankegan.scottish_stv.data.PostgresDatabase
import com.frankegan.scottish_stv.data.PostgresElectionsDataSource
import com.frankegan.scottish_stv.plugins.configureContentNegotiation
import com.frankegan.scottish_stv.plugins.configureFirebaseAuth
import com.frankegan.scottish_stv.plugins.configureRouting
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*

fun main() {
    val database = PostgresDatabase()
    val electionsDataSource: ElectionsDataSource = PostgresElectionsDataSource(database)

    embeddedServer(
        Netty,
        port = 8080,
        host = "0.0.0.0",
        module = { module(electionsDataSource) }
    ).start(wait = true)
}

fun Application.module(electionsDataSource: ElectionsDataSource) {
    FirebaseAdmin.init()
    configureContentNegotiation()
    configureFirebaseAuth()
    configureRouting(electionsDataSource)
}
