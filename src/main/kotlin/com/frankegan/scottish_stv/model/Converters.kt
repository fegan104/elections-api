package com.frankegan.scottish_stv.model

import java.sql.ResultSet
import java.util.UUID

class EmptyResultSetException: Exception("Query result is empty.")

fun ResultSet.parseToBallot(): Ballot {
    val ballotId = BallotId(UUID.fromString(getString(1)))
    return Ballot(
        id = ballotId,
        rankings = listOf(
            BallotRanking(
                id = BallotRankingId(UUID.fromString(getString(2))),
                ballotId = ballotId,
                candidateId = CandidateId(UUID.fromString(getString(3))),
                rank = getInt(4),
            )
        ),
        resultReceiptId = getString(5)?.let { uuid ->
            ResultReceiptId(UUID.fromString(uuid))
        },
    )
}

fun ResultSet.parseToCandidate(): ElectionCandidate {
    return ElectionCandidate(
        id = CandidateId(UUID.fromString(getString(1))),
        electionId = ElectionId(UUID.fromString(getString(2))),
        name = getString(3),
    )
}

fun ResultSet.parseToElection(): Election {
    return Election(
        id = ElectionId(UUID.fromString(getString(1))),
        name = getString(2),
        administrators = setOf(
            UserId(UUID.fromString(getString(3)))
        ),
        voters = getString(4)?.let { voterId ->
            setOf(UserId(UUID.fromString(voterId)))
        } ?: emptySet(),
        candidates = setOf(
            ElectionCandidate(
                id = CandidateId(UUID.fromString(getString(5))),
                electionId = ElectionId(UUID.fromString(getString(6))),
                name = getString(7),
            )
        )
    )
}

fun <T> ResultSet.buildResultList(mapper: ResultSet.() -> T): List<T> {
    val resultList = buildList {
        while (next()) {
            add(mapper())
        }
    }

    if (resultList.isEmpty()) {
        throw EmptyResultSetException()
    }

    return resultList
}

fun <T> ResultSet.buildSingleResult(mapper: ResultSet.() -> T): T {
    if (next()) return mapper()
    throw EmptyResultSetException()
}

fun ResultSet.parseToUser(): User {
    return User(
        id = UserId(UUID.fromString(getString(1))),
        name = getString(2),
    )
}

fun ResultSet.parseToResultReceipt(): ResultReceipt {
    return ResultReceipt(
        id = ResultReceiptId(UUID.fromString(getString(1))),
        timestamp = getTimestamp(2).toInstant(),
    )
}
