package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.PostgresDatabase
import com.frankegan.scottish_stv.data.PostgresElectionsDataSource
import com.frankegan.scottish_stv.data.createTables
import com.frankegan.scottish_stv.plugins.*
import io.ktor.server.application.*
import io.ktor.server.netty.*
import kotlinx.coroutines.launch

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    val connection = connectToPostgres()
    val database = PostgresDatabase(connection)
    launch {
        database.createTables()
    }
    val electionsDataSource: ElectionsDataSource = PostgresElectionsDataSource(database)
    configureContentNegotiation()
    configureFirebaseAuth()
    configureRouting(electionsDataSource)
    configureCors()
}
