package com.frankegan.scottish_stv.model

import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.*

@Serializable
@JvmInline
value class ElectionId(
    @Serializable(with = UUIDSerializer::class)
    val id: UUID = UUID.randomUUID()
) {
    companion object {
        operator fun invoke(rawUUID: String?): ElectionId? {
            return try {
                ElectionId(UUID.fromString(rawUUID))
            } catch (e: Exception) {
                null
            }
        }
    }
}

@Serializable
data class Election(
    val id: ElectionId = ElectionId(),
    val name: String,
    val isOpen: Boolean = true,
    val administrators: Set<UserId>,
    val candidates: Set<ElectionCandidate>,
    val voters: Set<UserId> = emptySet(),
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant = Instant.now(),
    /** Number of seats, chosen when the election is created. */
    val numWinners: Int = 1,
    /** When the election closes itself, or null if it only closes when an administrator closes it. */
    @Serializable(with = InstantSerializer::class)
    val closesAt: Instant? = null,
) {
    /** Whether the election is still marked open but its end time has passed, so it should be closed now. */
    fun isDueToClose(now: Instant = Instant.now()): Boolean =
        isOpen && closesAt != null && !closesAt.isAfter(now)
}

@Serializable
@JvmInline
value class CandidateId(
    @Serializable(with = UUIDSerializer::class)
    val id: UUID = UUID.randomUUID()
)

@Serializable
data class ElectionCandidate(
    val id: CandidateId = CandidateId(),
    val electionId: ElectionId,
    val name: String,
    /** A short blurb or link shown to voters, if the administrator added one. */
    val description: String? = null,
)

@Serializable
data class CandidateResult(
    val candidate: ElectionCandidate,
    val votes: Long,
): Comparable<CandidateResult> {
    override fun compareTo(other: CandidateResult): Int {
        return this.votes.compareTo(other.votes)
    }
}

@Serializable
@JvmInline
value class BallotId(
    @Serializable(with = UUIDSerializer::class)
    val id: UUID = UUID.randomUUID()
)

@Serializable
data class Ballot(
    val id: BallotId = BallotId(),
    val rankings: List<BallotRanking> = emptyList(),
)

@Serializable
@JvmInline
value class BallotRankingId(
    @Serializable(with = UUIDSerializer::class)
    val id: UUID = UUID.randomUUID()
)

@Serializable
data class BallotRanking(
    val id: BallotRankingId = BallotRankingId(),
    val ballotId: BallotId = BallotId(),
    val candidateId: CandidateId = CandidateId(),
    val rank: Int,
)

@Serializable
@JvmInline
value class UserId(
    @Serializable(with = UUIDSerializer::class)
    val id: UUID = UUID.randomUUID()
)

@Serializable
data class User(
    val id: UserId = UserId(),
    val name: String,
)