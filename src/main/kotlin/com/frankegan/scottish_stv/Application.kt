package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.plugins.*
import com.google.firebase.auth.FirebaseAuth
import io.ktor.server.application.*
import io.ktor.server.netty.*

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    val connection = connectToPostgres()
    val database = PostgresDatabase(connection)
    val electionsDataSource: ElectionsDataSource = PostgresElectionsDataSource(database)
    val authDataSource: AuthenticationDataSource = FirebaseAdmin
    configureContentNegotiation()
    configureFirebaseAuth(authDataSource)
    configureRouting(routePrefix = "", electionsDataSource, authDataSource)
    configureRouting(routePrefix = "/api/v1", electionsDataSource, authDataSource)
    configureCors()
}
