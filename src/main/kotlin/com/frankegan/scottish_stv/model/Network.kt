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
)

@Serializable
data class VoteCountingResponse(
    val winners: List<CandidateResult>,
    val exhausted: Long,
    val rounds: List<VoteCountingRound>,
)

@Serializable
data class ElectionsWinnersResponse(
    val election: Election,
    val voters: List<User>,
    val voteCountingResponse: VoteCountingResponse? = null,
)