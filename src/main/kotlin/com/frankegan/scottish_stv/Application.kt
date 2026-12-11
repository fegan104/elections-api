package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.plugins.*
import io.ktor.server.application.*
import io.ktor.server.netty.*

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    val sqlDelightDatabase = connectToPostgres()
    val electionsDataSource: ElectionsDataSource = SqlDelightElectionsDataSource(sqlDelightDatabase)
    val authDataSource: AuthenticationDataSource = FirebaseAdmin
    configureContentNegotiation()
    configureStatusPages()
    configureFirebaseAuth(authDataSource)
    configureRouting(routePrefix = "/api/v1", electionsDataSource, authDataSource)
    configureCors()
}
