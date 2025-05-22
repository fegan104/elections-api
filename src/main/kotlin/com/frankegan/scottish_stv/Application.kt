package com.frankegan.scottish_stv

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.plugins.*
import com.frankegan.scottish_stv.sqldelight.Database
import io.ktor.server.application.*
import io.ktor.server.netty.*

fun main(args: Array<String>) = EngineMain.main(args)

fun Application.module() {
    val connection = connectToPostgres()
    val driver: SqlDriver = connection.asJdbcDriver()
    val database = Database(driver)
    val electionsDataSource: ElectionsDataSource = SqlDelightElectionsDataSource(database)
//    val database = PostgresDatabase(connection)
//    val electionsDataSource: ElectionsDataSource = PostgresElectionsDataSource(database)
    val authDataSource: AuthenticationDataSource = FirebaseAdmin
    configureContentNegotiation()
    configureFirebaseAuth(authDataSource)
    configureRouting(routePrefix = "/api/v1", electionsDataSource, authDataSource)
    configureCors()
}
