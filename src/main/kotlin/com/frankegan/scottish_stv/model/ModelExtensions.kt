package com.frankegan.scottish_stv.model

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