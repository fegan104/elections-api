package com.frankegan.scottish_stv.model

import com.frankegan.scottishstv.sqldelight.GetElectionById

/**
 * Created by @author frankegan on 2/3/23.
 */


/**
 *
 */
fun Collection<List<Election>>.reduceByElection(): List<Election> {
    return this.fold(emptyList()) { acc, ballotGroup ->
        acc + ballotGroup.reduce { sink, ballot ->
            sink.copy(
                administrators = sink.administrators + ballot.administrators,
                candidates = sink.candidates + ballot.candidates,
                voters = sink.voters + ballot.voters,
            )
        }
    }
}

inline fun <T, R> Result<T>.flatMap(transform: (T) -> Result<R>): Result<R> {
    return fold(
        onSuccess = { value ->
            try {
                transform(value)
            } catch (err: Exception) {
                Result.failure(err)
            }
        },
        onFailure = { err ->
            Result.failure(err)
        }
    )
}