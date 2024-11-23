package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.FirebaseAdmin
import com.frankegan.scottish_stv.data.PostgresDatabase
import com.frankegan.scottish_stv.data.PostgresElectionsDataSource
import com.frankegan.scottish_stv.plugins.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    println(environment.config.property("postgres.url").getString())
    log.debug(environment.config.property("postgres.url").getString())
    val connection = connectToPostgres()
    val database = PostgresDatabase(connection)
    val electionsDataSource: ElectionsDataSource = PostgresElectionsDataSource(database)
    configureContentNegotiation()
    configureFirebaseAuth()
    configureRouting(electionsDataSource)
}
