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
        isOpen = getBoolean(3),
        administrators = setOf(
            UserId(UUID.fromString(getString(4)))
        ),
        voters = getString(5)?.let { voterId ->
            setOf(UserId(UUID.fromString(voterId)))
        } ?: emptySet(),
        candidates = setOf(
            ElectionCandidate(
                id = CandidateId(UUID.fromString(getString(6))),
                electionId = ElectionId(UUID.fromString(getString(7))),
                name = getString(8),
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

fun ResultSet.parseToFirebaseUserPair(): Pair<FirebaseUserId, UserId> {
    return (FirebaseUserId(getString(1)) to UserId(UUID.fromString(getString(2))))
}

fun ResultSet.parseToVoteCountingRound(): VoteCountingRound {
    val candidateResult = CandidateResult(
        candidate = ElectionCandidate(
            id = CandidateId(UUID.fromString(getString("c_id"))),
            electionId = ElectionId(UUID.fromString(getString("c_electionId"))),
            name = getString("c_name"),
        ),
        getLong("cr_votes")
    )
    val isRoundWinner = getBoolean("cr_isWinner")
    return VoteCountingRound(
        roundNumber = getInt("vcr_roundNumber"),
        quota = getLong("vcr_quota"),
        action = RoundAction.valueOf(getString("vcr_action")),
        exhausted = getLong("vcr_exhaustedVotes"),
        winners = buildList {
            if (isRoundWinner) add(candidateResult)
        },
        candidates = buildList {
            if (!isRoundWinner) add(candidateResult)
        }
    )
}