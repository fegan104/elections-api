package com.frankegan.scottish_stv.plugins

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.sqldelight.Database
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.server.application.*

/**
 * Makes a connection to a Postgres database.
 *
 * In order to connect to your running Postgres process,
 * please specify the following parameters in your configuration file:
 * - postgres.url -- Url of your running database process.
 * - postgres.user -- Username for database connection
 * - postgres.password -- Password for database connection
 *
 * Before returning, creates any table or index from the `.sq` files that doesn't exist yet (every
 * statement there is `CREATE ... IF NOT EXISTS`), so a deploy that adds a table needs no manual step.
 *
 * @return An instance of the generated SQLDelight [Database].
 * */
fun Application.connectToPostgres(): Database {
    val config = HikariConfig().apply {
        driverClassName = "org.postgresql.Driver"
        jdbcUrl = environment.config.property("postgres.url").getString()
        username = environment.config.property("postgres.user").getString()
        password = environment.config.property("postgres.password").getString()
        maximumPoolSize = 10
    }
    val connectionPool = HikariDataSource(config)
    val driver = connectionPool.asJdbcDriver()
    createMissingTables(driver)
    return Database(driver)
}

/**
 * Runs the schema from the `.sq` files. Every statement is `IF NOT EXISTS`, so existing tables and
 * their data are left alone and only new ones are added.
 *
 * Only additive changes work this way: a new column on an existing table needs its own
 * `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` statement in a `.sq` file.
 *
 * Two instances starting at once can collide in Postgres even with IF NOT EXISTS, so retry a few
 * times; by then the other instance has created the tables. If it still fails, startup fails, and
 * Cloud Run keeps serving the previous revision instead of one with missing tables.
 */
private fun Application.createMissingTables(driver: SqlDriver, attempts: Int = 3) {
    repeat(attempts) { attempt ->
        try {
            Database.Schema.create(driver)
            log.info("Database schema is up to date")
            return
        } catch (e: Exception) {
            if (attempt == attempts - 1) throw e
            log.warn("Creating missing tables failed (attempt ${attempt + 1} of $attempts), retrying", e)
            Thread.sleep(1_000L * (attempt + 1))
        }
    }
}