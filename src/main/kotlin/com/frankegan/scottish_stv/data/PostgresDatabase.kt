package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.DatabaseIdEncoder
import com.frankegan.scottish_stv.model.FirebaseUserId
import kotlinx.coroutines.*
import java.io.Closeable
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/**
 * Created by @author frankegan on 8/5/22.
 */
class PostgresDatabase(private val connectionPool: DataSource): Closeable {

    @OptIn(DelicateCoroutinesApi::class)
    private val Dispatchers.TXN: CoroutineDispatcher by lazy {
        newSingleThreadContext("TXN")
    }

    private var txnCount = AtomicInteger(0)

    private suspend fun <R> withConnection(block: suspend Connection.() -> R): R {
        return withContext(Dispatchers.IO) {
            val connection = connectionPool.connection
            try {
                connection.block()
            } finally {
                connection.close()
            }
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
        val connection = connectionPool.connection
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
            connection.close()
        }
    }

    private fun Any?.databaseEncode(): Any? {
        return when(this) {
            is DatabaseIdEncoder -> this.id
            is Instant -> Timestamp(toEpochMilli())
            is FirebaseUserId -> this.id
            else -> this
        }
    }

    override fun close() = connectionPool.connection.close()
}