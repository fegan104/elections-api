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
)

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
/** A browser's push subscription, as `PushSubscription.toJSON()` gives it. */
@Serializable
data class PushSubscription(val endpoint: String, val keys: Keys) {
    @Serializable
    data class Keys(val p256dh: String, val auth: String)
}

/** Identifies a browser's push subscription, for turning notifications off or checking them. */
@Serializable
data class PushEndpoint(val endpoint: String)

@Serializable
data class PushSubscriptionStatus(val subscribed: Boolean)

@Serializable
data class PushPublicKey(val publicKey: String)
