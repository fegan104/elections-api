package com.frankegan.scottish_stv.data

import java.io.File

/**
 * Created by @author frankegan on 11/17/24.
 */
suspend fun PostgresDatabase.createTables() {
    val filepath = "src/test/resources/create_tables.sql"
    val sql = File(filepath).readText()
    withTransaction {
        // Split by semicolons to handle multiple statements
        sql.split(";").forEach { query ->
            val trimmedQuery = query.trim()
            if (trimmedQuery.isNotEmpty()) {
                executeQuery(trimmedQuery)
            }
        }
    }
}