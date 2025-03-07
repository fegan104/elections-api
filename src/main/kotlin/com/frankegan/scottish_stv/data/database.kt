package com.frankegan.scottish_stv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

suspend fun PostgresDatabase.createTables() = withContext(Dispatchers.IO) {
    try {
        val classLoader = this::class.java.classLoader
        val inputStream = classLoader.getResourceAsStream("create_tables.sql")

        val sql: String? = if (inputStream != null) {
            BufferedReader(InputStreamReader(inputStream)).use { reader ->
                reader.readLines().joinToString("\n")
            }
        } else {
            null
        }
        withTransaction {
            // Split by semicolons to handle multiple statements
            sql?.split(";")?.forEach { query ->
                val trimmedQuery = query.trim()
                if (trimmedQuery.isNotEmpty()) {
                    executeQuery(trimmedQuery)
                }
            }
        }
    } catch (reason: Exception) {
        reason.printStackTrace()
    }
}