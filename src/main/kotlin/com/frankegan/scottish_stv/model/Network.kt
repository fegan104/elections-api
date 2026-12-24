package com.frankegan.scottish_stv.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*
import java.time.Instant
import java.util.*


@Serializable
data class CreateElectionRequest(
    val name: String,
    /** Each candidate as a name string (older clients) or a [CandidateRequest] object. */
    val candidates: List<@Serializable(with = CandidateRequestSerializer::class) CandidateRequest>,
    /** Number of seats to fill. Older clients don't send it, so it defaults to one. */
    val numWinners: Int = 1,
    /** When the election closes itself, in milliseconds since the epoch, or null to close it by hand. */
    @Serializable(with = InstantSerializer::class)
    val closesAt: Instant? = null,
    /** Invite-only: only guest links can vote. Older clients don't send it, so it defaults to open. */
    val isPrivate: Boolean = false,
    /** Whether the results list who voted. Older clients don't send it, so names are shown, as before. */
    val showVoters: Boolean = true,
    /** Whether people can vote without signing in. Ignored when [isPrivate], which is stricter. */
    val allowsAnonymous: Boolean = false,
)

/**
 * The new details of an election that hasn't had any votes yet. Every field is the election's full
 * new state, not a patch. Only [closesAt] can still change once ballots are in.
 */
@Serializable
data class EditElectionRequest(
    val name: String,
    /** Candidates with an [CandidateRequest.id] are kept (and renamed); ones left out are removed. */
    val candidates: List<@Serializable(with = CandidateRequestSerializer::class) CandidateRequest>,
    val numWinners: Int,
    @Serializable(with = InstantSerializer::class)
    val closesAt: Instant? = null,
    /** Whether only guest links can vote. Like the candidates, locked once ballots are in. Null keeps it as is. */
    val isPrivate: Boolean? = null,
    /**
     * Whether the results list who voted. Can be turned off at any time, but only turned on before
     * the first ballot, since people may have voted expecting their name to stay hidden. Null keeps it.
     */
    val showVoters: Boolean? = null,
    /**
     * Whether people can vote without signing in. Locked once ballots are in, and ignored when the
     * election is private. Null keeps it as is.
     */
    val allowsAnonymous: Boolean? = null,
)

/** A candidate as sent by a client creating or editing an election. */
@Serializable
data class CandidateRequest(
    val name: String,
    val description: String? = null,
    /** A photo the administrator uploaded, or null for none. */
    val photoId: PhotoId? = null,
    /** An existing candidate's id, when editing. New candidates have none. */
    val id: CandidateId? = null,
)

/** Reads a candidate given either as a plain name string or as a [CandidateRequest] object. */
object CandidateRequestSerializer :
    JsonTransformingSerializer<CandidateRequest>(CandidateRequest.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonPrimitive && element.isString) buildJsonObject { put("name", element) } else element
}

/** A newly uploaded photo. */
@Serializable
data class PhotoResponse(val id: PhotoId)

@Serializable
data class CloseDueResponse(
    /** How many elections this call closed. */
    val closed: Int,
    /** How many closed elections this call counted and stored the results of. */
    val counted: Int = 0,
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
    /** Who voted. Always empty when the election doesn't show voters ([Election.showVoters]). */
    val voters: List<User>,
    /** How many people voted, whether or not the election shows who. */
    val voterCount: Int = voters.size,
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
