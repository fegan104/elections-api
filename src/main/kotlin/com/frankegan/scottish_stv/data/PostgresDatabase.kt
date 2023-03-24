package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.DatabaseIdEncoder
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.frankegan.scottish_stv.model.toPgUUID
import kotlinx.coroutines.*
import java.io.Closeable
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Created by @author frankegan on 8/5/22.
 */
class PostgresDatabase: Closeable {
    private val jdbcUrl = "jdbc:postgresql://localhost:5432/elections"

    // get the connection
    private val connection by lazy { DriverManager.getConnection(jdbcUrl, "postgres", "password") }

    @OptIn(DelicateCoroutinesApi::class)
    private val Dispatchers.TXN: CoroutineDispatcher by lazy {
        newSingleThreadContext("TXN")
    }

    private var txnCount = AtomicInteger(0)

    private suspend fun <R> withConnection(block: suspend Connection.() -> R): R {
        return withContext(Dispatchers.IO) {
            connection.block()
        }
    }

    suspend fun <T> createQuery(query: String, vararg args: Any?, mapper: suspend (ResultSet) -> T): Result<T> {
        return withConnection {
            prepareStatement(query).use { statement ->
                for ((index, arg) in args.withIndex()) {
                    statement.setObject(index + 1, arg.databaseEncode())
                }
                runCatching {
                    val resultSet = statement.executeQuery()
                    mapper(resultSet)
                }
            }
        }
    }

    /**
     * Returns true if the first result is a ResultSet object; false if the
     * first result is an update count or there is no result.
     */
    suspend fun executeQuery(query: String, vararg args: Any?): Boolean {
        return withConnection {
            prepareStatement(query).use { statement ->
                for ((index, arg) in args.withIndex()) {
                    statement.setObject(index + 1, arg.databaseEncode())
                }
                statement.execute()
            }
        }
    }

    /**
     * A suspending SQL transaction, I can't believe that this actually works
     * given the lack of thread guarantees in the coroutine's implementation.
     */
    suspend fun <T> withTransaction(block: suspend PostgresDatabase.() -> T): T = withContext(Dispatchers.TXN) {
        connection.autoCommit = (txnCount.incrementAndGet() == 0)
        try {
            val result = this@PostgresDatabase.block()
            try {
                connection.commit()
            } catch (ex: SQLException) {
                ex.printStackTrace()
                connection.rollback()
            }
            result
        } finally {
            connection.autoCommit = (txnCount.decrementAndGet() == 0)
        }
    }

    private fun Any?.databaseEncode(): Any? {
        return when(this) {
            is DatabaseIdEncoder -> this.id.toPgUUID()
            is Instant -> Timestamp(toEpochMilli())
            is FirebaseUserId -> this.id
            else -> this
        }
    }

    override fun close() = connection.close()
}