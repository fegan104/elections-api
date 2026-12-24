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
 * Only additive changes work this way. `CREATE TABLE IF NOT EXISTS` skips a table that already
 * exists, so a column added to one goes in the `.sq` file *and* in [ADDED_COLUMNS].
 *
 * Two instances starting at once can collide in Postgres even with IF NOT EXISTS, so retry a few
 * times; by then the other instance has created the tables. If it still fails, startup fails, and
 * Cloud Run keeps serving the previous revision instead of one with missing tables.
 */
private fun Application.createMissingTables(driver: SqlDriver, attempts: Int = 3) {
    repeat(attempts) { attempt ->
        try {
            Database.Schema.create(driver)
            addMissingColumns(driver)
            log.info("Database schema is up to date")
            return
        } catch (e: Exception) {
            if (attempt == attempts - 1) throw e
            log.warn("Creating missing tables failed (attempt ${attempt + 1} of $attempts), retrying", e)
            Thread.sleep(1_000L * (attempt + 1))
        }
    }
}
/**
 * Brings existing tables up to date with columns added after they were first created. SQLDelight
 * doesn't allow `ALTER TABLE` in `.sq` files, and `CREATE TABLE IF NOT EXISTS` won't add a column to
 * an existing table, so each new column is in its table's `.sq` file (for new databases) and here
 * (for existing ones). Every statement must be safe to run on every startup.
 */
internal val ADDED_COLUMNS = listOf(
    // Seats became required. Elections from before seats were saved, and any row from when the
    // column was briefly nullable, count as one seat.
    "ALTER TABLE Elections ADD COLUMN IF NOT EXISTS numWinners integer NOT NULL DEFAULT 1",
    "UPDATE Elections SET numWinners = 1 WHERE numWinners IS NULL",
    "ALTER TABLE Elections ALTER COLUMN numWinners SET DEFAULT 1",
    "ALTER TABLE Elections ALTER COLUMN numWinners SET NOT NULL",
    // Guest links can be emailed to the guest.
    "ALTER TABLE GuestVoters ADD COLUMN IF NOT EXISTS email varchar",
    "ALTER TABLE GuestVoters ADD COLUMN IF NOT EXISTS emailedAt TIMESTAMPTZ",
    // Scheduled close: when an election closes itself. Null for elections closed by hand.
    "ALTER TABLE Elections ADD COLUMN IF NOT EXISTS closesAt TIMESTAMPTZ",
    // A short blurb or link for each candidate.
    "ALTER TABLE Candidates ADD COLUMN IF NOT EXISTS description varchar",
    // Invite-only elections, where only guest links can vote. Existing elections stay open to all.
    "ALTER TABLE Elections ADD COLUMN IF NOT EXISTS isPrivate boolean NOT NULL DEFAULT FALSE",
    // Whether results name who voted. Existing elections keep listing them, as they always did.
    "ALTER TABLE Elections ADD COLUMN IF NOT EXISTS showVoters boolean NOT NULL DEFAULT TRUE",
    // Archived elections are hidden from the elections list. Existing elections start unarchived.
    "ALTER TABLE Elections ADD COLUMN IF NOT EXISTS isArchived boolean NOT NULL DEFAULT FALSE",
    // Public voting, where people vote without signing in. Existing elections keep asking for an account.
    "ALTER TABLE Elections ADD COLUMN IF NOT EXISTS allowsAnonymous boolean NOT NULL DEFAULT FALSE",
    // Uploaded photos of candidates and people.
    "ALTER TABLE Candidates ADD COLUMN IF NOT EXISTS photoId uuid",
    "ALTER TABLE Users ADD COLUMN IF NOT EXISTS photoId uuid",
)

/** Adds any column in [ADDED_COLUMNS] that an existing database doesn't have yet. */
internal fun addMissingColumns(driver: SqlDriver) {
    for (statement in ADDED_COLUMNS) {
        driver.execute(identifier = null, sql = statement, parameters = 0)
    }
}
