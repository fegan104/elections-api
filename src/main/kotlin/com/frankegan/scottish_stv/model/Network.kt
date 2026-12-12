package com.frankegan.scottish_stv.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.Instant
import java.util.*


@Serializable
data class CreateElectionRequest(
    val name: String,
    val candidates: Set<String>,
    /** Number of seats to fill. Older clients don't send it, so it defaults to one. */
    val numWinners: Int = 1,
)

/** The JSON body of every 4xx response, so clients can tell failures apart. */
@Serializable
data class ApiErrorResponse(
    /** A stable machine-readable code, e.g. `already_voted`. */
    val error: String,
    /** A sentence a person can read. */
    val message: String,
)

@Serializable
data class RankedVoteRequest(
    val candidateId: CandidateId = CandidateId(),
    val rank: Int,
)

object UUIDSerializer : KSerializer<UUID> {
    override val descriptor = PrimitiveSerialDescriptor("UUID", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): UUID {
        return UUID.fromString(decoder.decodeString())
    }

    override fun serialize(encoder: Encoder, value: UUID) {
        encoder.encodeString(value.toString())
    }
}

/**
 * A kotlinx.serializer for [Instant].
 */
object InstantSerializer: KSerializer<Instant> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Instant", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Instant) {
        encoder.encodeLong(value.toEpochMilli())
    }

    override fun deserialize(decoder: Decoder): Instant {
        return Instant.ofEpochMilli(decoder.decodeLong())
    }
}

enum class RoundAction {
    FinishCounting,
    DistributeSurplus,
    RedistributeLoser,
}

@Serializable
data class VoteCountingRound(
    val roundNumber: Int,
    val quota: Long,
    val winners: List<CandidateResult>,
    val candidates: List<CandidateResult>,
    val exhausted: Long,
    val action: RoundAction,
    /** Ties that had to be broken to decide this round's action, if any. */
    val tieBreaks: List<TieBreak> = emptyList(),
)

enum class TieBreakMethod {
    /** Decided by who had more votes at the most recent earlier round where they differed. */
    EarlierRound,
    /** Equal at every round, so decided by the lot drawn from [VoteCountingResponse.tieBreakSeed]. */
    Lot,
}

@Serializable
data class TieBreak(
    /** The tied candidates. */
    val candidates: List<ElectionCandidate>,
    val method: TieBreakMethod,
    /** For [TieBreakMethod.EarlierRound], the round that decided it. */
    val decidingRound: Int? = null,
)

@Serializable
data class VoteCountingResponse(
    val winners: List<CandidateResult>,
    val exhausted: Long,
    val rounds: List<VoteCountingRound>,
    /**
     * The seed the lot was drawn from for this election. Recorded so anyone can re-run the count
     * and get the same tie-breaks. Kept below 2^53 so it survives a round trip through JavaScript.
     */
    val tieBreakSeed: Long? = null,
)

@Serializable
data class ElectionsWinnersResponse(
    val election: Election,
    val voters: List<User>,
    val voteCountingResponse: VoteCountingResponse? = null,
)
/**
 * Asks for guest voting links. Each label becomes one link; blank labels get "Guest 1", "Guest 2"…
 * Each invitee gets a link that is emailed to them. [count] adds that many more unlabelled links.
 */
@Serializable
data class CreateGuestVotersRequest(
    val labels: List<String> = emptyList(),
    val invitees: List<GuestInvitee> = emptyList(),
    val count: Int = 0,
)

/** Someone to email a guest link to. Without a [name] they are listed as "Guest N", never by email. */
@Serializable
data class GuestInvitee(
    val email: String,
    val name: String? = null,
)

/** What a guest's voting link shows before they vote. */
@Serializable
data class GuestVoterResponse(
    /** The guest's name as the administrator wrote it. */
    val label: String,
    val hasVoted: Boolean,
)
