package com.frankegan.scottish_stv.model

import kotlin.math.ceil
import kotlin.math.floor

typealias CandidateRankings = List<ElectionCandidate>

/**
 *A model for representing vote counts.
 * @param name String key for the candidate.
 * @param _ballots A 2D array where each element is a string list of candidate
 * names sorted in preferences order.
 */
data class Candidate(val name: ElectionCandidate, private var _ballots: List<CandidateRankings>) : Comparable<Candidate> {

    private var _votes: Long = 10_000L * ballots.size

    val votes: Long
        get() = _votes

    val ballots: List<CandidateRankings>
        get() = _ballots

    fun surplusForCandidate(surplus: Double, candidateName: CandidateId): Long {
        val surplusPerVote = (surplus / ballots.size)
        val votesForCandidate = ballots.count { ballot ->
            ballot.firstOrNull()?.id == candidateName
        }
        val result = ceil(votesForCandidate * surplusPerVote).toLong()
        _votes -= result
        return result
    }

    fun exhaustedBallots(surplus: Double): Long {
        // Same per-ballot share as surplusForCandidate, so a surplus splits without gaining or losing votes.
        val surplusPerVote = surplus / ballots.size
        val exhaustedVotes = ballots.count { it.isEmpty() }
        val result = ceil(exhaustedVotes * surplusPerVote).toLong()
        _votes -= result
        return result
    }

    fun addSurplus(surplus: Double) {
        _votes += floor(surplus).toLong()
    }

    fun surplus(quota: Long): Double {
        return maxOf(_votes - quota, 0L).toDouble()
    }

    fun addBallot(newBallot: CandidateRankings, votesPerBallot: Double) {
        _ballots = (ballots + listOf(newBallot))
        _votes += floor(votesPerBallot).toLong()
    }

    fun dropCandidate(candidate: Candidate) {
        _ballots = ballots.map { ballot ->
            ballot.filter { name ->
                name.id != candidate.name.id
            }
        }
    }

    override operator fun compareTo(other: Candidate): Int {
        return this._votes.compareTo(other._votes)
    }

    override fun equals(other: Any?): Boolean {
        return other is Candidate && this.name == other.name
    }

    override fun hashCode(): Int = name.hashCode()

    override fun toString(): String {
        return "Candidate(name=${name.name}, votes=$votes)"
    }
}
