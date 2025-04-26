package com.frankegan.scottish_stv.plugins

import io.ktor.server.application.*
import java.sql.Connection
import java.sql.DriverManager
import kotlin.reflect.KProperty

/**
 * Makes a connection to a Postgres database.
 *
 * In order to connect to your running Postgres process,
 * please specify the following parameters in your configuration file:
 * - postgres.url -- Url of your running database process.
 * - postgres.user -- Username for database connection
 * - postgres.password -- Password for database connection
 *
 * If you don't have a database process running yet, you may need to [download]((https://www.postgresql.org/download/))
 * and install Postgres and follow the instructions [here](https://postgresapp.com/).
 * Then, you would be able to edit your url,  which is usually "jdbc:postgresql://host:port/database", as well as
 * user and password values.
 *
 * @return [Connection] that represent connection to the database. Please, don't forget to close this connection when
 * your application shuts down by calling [Connection.close]
 * */
fun Application.connectToPostgres(): PostgresConnectionDelegate {
    val url = environment.config.property("postgres.url").getString()
    val user = environment.config.property("postgres.user").getString()
    val password = environment.config.property("postgres.password").getString()

    return PostgresConnectionDelegate(url, user, password)
}

interface ConnectionHolder {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): Connection
}

class PostgresConnectionDelegate(
    private val url: String,
    private val user: String,
    private val password: String
): ConnectionHolder {

    @Volatile
    private var connection: Connection? = null

    private fun getLiveConnection(): Connection {
        return connection?.takeIf { !it.isClosed } ?: synchronized(this) {
            connection?.takeIf { !it.isClosed } ?: DriverManager.getConnection(url, user, password).also {
                connection = it
            }
        }
    }

    override operator fun getValue(thisRef: Any?, property: KProperty<*>): Connection {
        return getLiveConnection()
    }
}