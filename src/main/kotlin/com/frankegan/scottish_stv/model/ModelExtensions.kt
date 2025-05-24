package com.frankegan.scottish_stv.model

/**
 * When querying [Election] data from a relational database the data is spread out of many rows that need to be reduced
 * into a single instance.
 */
fun List<Election>.reduceToElection(): Election {
    return this.reduce { sink, next ->
        sink.copy(
            administrators = sink.administrators + next.administrators,
            candidates = sink.candidates + next.candidates,
            voters = sink.voters + next.voters,
        )
    }
}

/**
 * When we are querying for a list of [Election]s we have to group by [Election.id] then reduce
 * each to a single [Election] instance.
 */
fun Collection<List<Election>>.reduceByElection(): List<Election> {
    return this.fold(emptyList()) { acc, electionGroup ->
        acc + electionGroup.reduceToElection()
    }
}

/**
 * When querying [Ballot] data from a relational database the data is spread out of many rows that need to be reduced
 * into a single instance.
 */
fun List<Ballot>.reduceToBallot(): Ballot {
    return this.reduce { sink, ballot ->
        sink.copy(rankings = sink.rankings + ballot.rankings)
    }
}

/**
 * When we are querying for a list of [Ballot]s we have to group by [Ballot.id] then reduce
 * each to a single [Ballot] instance.
 */
fun Collection<List<Ballot>>.reduceByBallot(): List<Ballot> {
    return this.fold(emptyList()) { acc, ballotGroup ->
        acc + ballotGroup.reduceToBallot()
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