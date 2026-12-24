package com.frankegan.scottish_stv.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonIgnoreUnknownKeys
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
    /**
     * Invite-only: only guest links (invites) can vote. Signed-in accounts can't, administrators
     * included, so an administrator who wants to vote makes a link for themselves.
     */
    val isPrivate: Boolean = false,
    /**
     * Whether the results list who voted. When false they only say how many voted, to everyone,
     * administrators included (who still see which invites were used).
     */
    val showVoters: Boolean = true,
    /**
     * Hidden from the administrators' elections list unless they ask to see archived elections.
     * Archiving changes nothing else: an archived election can still be voted in and its results seen.
     */
    val isArchived: Boolean = false,
    /**
     * Public voting: anyone with the voting link can vote without signing in, once per browser.
     * Never true for an [isPrivate] election.
     */
    val allowsAnonymous: Boolean = false,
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

/** An uploaded photo. The image is the file `<id>.jpg` in the photos bucket. */
@Serializable
@JvmInline
value class PhotoId(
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
    /** The candidate's photo, if the administrator added one. */
    val photoId: PhotoId? = null,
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
    /** True for someone who voted through a guest link instead of an account. */
    val isGuest: Boolean = false,
)
/**
 * Someone who votes without an account, through a link carrying [code]. Their [id] is listed among
 * an election's voters alongside account ids once they have voted.
 */
@Serializable
data class GuestVoter(
    val id: UserId = UserId(),
    val electionId: ElectionId,
    /** The one-time code in the guest's voting link. Only the election's administrators see it. */
    val code: String,
    /** How the guest appears in the list of voters. */
    val label: String,
    val hasVoted: Boolean = false,
    /** Where the link was emailed, if it was. Only the election's administrators see it. */
    val email: String? = null,
    /** True once the link was sent to [email]. */
    val emailed: Boolean = false,
)

/** A guest link to make: shown as [label] (or a numbered name if null), and emailed to [email] if given. */
data class NewGuestVoter(val label: String?, val email: String? = null)

/**
 * A browser's push subscription, as `PushSubscription.toJSON()` gives it. Browsers also send
 * `expirationTime` (usually null) and may add other fields, so unknown keys are ignored.
 */
@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys
@Serializable
data class PushSubscription(val endpoint: String, val keys: Keys) {
    @OptIn(ExperimentalSerializationApi::class)
    @JsonIgnoreUnknownKeys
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
