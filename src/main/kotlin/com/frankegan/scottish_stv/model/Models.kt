package com.frankegan.scottish_stv.model

import io.ktor.server.auth.*
import org.postgresql.util.PGobject
import java.time.Instant
import java.util.*

@JvmInline
value class ElectionId(override val id: UUID = UUID.randomUUID()): DatabaseIdEncoder

data class Election(
    val id: ElectionId = ElectionId(),
    val name: String,
    val administrators: Set<UserId>,
    val candidates: Set<ElectionCandidate>,
    val voters: Set<UserId> = emptySet(),
)

@JvmInline
value class CandidateId(override val id: UUID =  UUID.randomUUID()): DatabaseIdEncoder

data class ElectionCandidate(
    val id: CandidateId = CandidateId(),
    val electionId: ElectionId,
    val name: String,
)

@JvmInline
value class ResultReceiptId(override val id: UUID = UUID.randomUUID()): DatabaseIdEncoder

data class ResultReceipt(
    val id: ResultReceiptId = ResultReceiptId(),
    val timestamp: Instant = Instant.now(),
)

@JvmInline
value class BallotId(override val id: UUID = UUID.randomUUID()): DatabaseIdEncoder

data class Ballot(
    val id: BallotId = BallotId(),
    val rankings: List<BallotRanking> = emptyList(),
    val resultReceiptId: ResultReceiptId? = null,
)

@JvmInline
value class BallotRankingId(override val id: UUID = UUID.randomUUID()): DatabaseIdEncoder

data class BallotRanking(
    val id: BallotRankingId = BallotRankingId(),
    val ballotId: BallotId = BallotId(),
    val candidateId: CandidateId = CandidateId(),
    val rank: Int,
)

@JvmInline
value class UserId(override val id: UUID = UUID.randomUUID()): DatabaseIdEncoder

data class User(
    val id: UserId = UserId(),
    val name: String,
): Principal

fun UUID.toPgUUID(): PGobject {
    return PGobject().apply {
        type = "uuid"
        value = this@toPgUUID.toString()
    }
}

interface DatabaseIdEncoder {
    val id: UUID
}