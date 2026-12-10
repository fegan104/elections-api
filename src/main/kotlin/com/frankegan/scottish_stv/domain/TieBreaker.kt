package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.model.Candidate
import com.frankegan.scottish_stv.model.CandidateId
import com.frankegan.scottish_stv.model.ElectionCandidate
import com.frankegan.scottish_stv.model.TieBreak
import com.frankegan.scottish_stv.model.TieBreakMethod

/**
 * Breaks ties between candidates the same way every time, following the Scottish STV rule
 * (Scottish Local Government Elections Order 2007, schedule 1, rule 51):
 *
 * 1. Look back at the most recent earlier stage of the count at which the tied candidates had
 *    an unequal number of votes, and treat whoever had more then as ahead.
 * 2. If they were equal at every stage, decide by lot. The lot is drawn once, up front, from [seed]:
 *    the same seed and candidates always give the same lot order, so a count can be repeated and audited.
 *
 * Call [recordStage] at the start of each round so the history is available.
 */
internal class TieBreaker(candidates: List<ElectionCandidate>, val seed: Long) {

    /** Lot order: index 0 is the candidate who wins any lot against everyone else. */
    val lotOrder: List<ElectionCandidate> = drawLots(candidates.sortedBy { it.id.id }, seed)

    private val lotPosition: Map<CandidateId, Int> = lotOrder.withIndex().associate { (index, c) -> c.id to index }

    /** Votes held by each continuing candidate at the start of each stage, oldest first. */
    private val stages = mutableListOf<Map<CandidateId, Long>>()

    fun recordStage(continuing: List<Candidate>) {
        stages += continuing.associate { it.name.id to it.votes }
    }

    /**
     * Of [tied] candidates (equal votes now), returns the weakest one: the one to exclude.
     * [onTieBroken] hears how the tie was decided, for the round's record.
     */
    fun weakest(tied: List<Candidate>, onTieBroken: (TieBreak) -> Unit = {}): Candidate {
        require(tied.isNotEmpty())
        if (tied.size == 1) return tied.single()
        var remaining = tied
        // The newest stage is the current one, where they are all equal, so start one before it.
        for (stageIndex in stages.size - 2 downTo 0) {
            val stage = stages[stageIndex]
            val votes = remaining.associateWith { stage[it.name.id] ?: 0L }
            val lowest = votes.values.min()
            if (votes.values.any { it != lowest }) {
                remaining = remaining.filter { votes.getValue(it) == lowest }
                if (remaining.size == 1) {
                    onTieBroken(TieBreak(tied.names(), TieBreakMethod.EarlierRound, stageIndex + 1))
                    return remaining.single()
                }
            }
        }
        onTieBroken(TieBreak(tied.names(), TieBreakMethod.Lot, null))
        return remaining.maxBy { lotPosition.getValue(it.name.id) }
    }

    /** Of [tied] candidates (equal votes now), returns the strongest one. */
    fun strongest(tied: List<Candidate>, onTieBroken: (TieBreak) -> Unit = {}): Candidate =
        strongestFirst(tied, onTieBroken).first()

    /** Orders [tied] candidates (equal votes now) from strongest to weakest. */
    fun strongestFirst(tied: List<Candidate>, onTieBroken: (TieBreak) -> Unit = {}): List<Candidate> {
        if (tied.size <= 1) return tied
        // Peel off the weakest until one is left; only the first decision is reported.
        val ordered = ArrayDeque<Candidate>()
        var remaining = tied
        var report = onTieBroken
        while (remaining.size > 1) {
            val weakest = weakest(remaining, report)
            report = {}
            ordered.addFirst(weakest)
            remaining = remaining - weakest
        }
        ordered.addFirst(remaining.single())
        return ordered
    }

    /**
     * Sorts [candidates] by votes, most first, breaking every tie with [strongestFirst] so the
     * order never depends on the order the candidates came in.
     */
    fun sortByVotesDescending(candidates: List<Candidate>): List<Candidate> =
        candidates.groupBy { it.votes }
            .toSortedMap(compareByDescending { it })
            .values
            .flatMap { group -> strongestFirst(group) }

    private fun List<Candidate>.names() = map { it.name }.sortedBy { lotPosition.getValue(it.id) }

    companion object {
        /**
         * A Fisher–Yates shuffle driven by [java.util.Random], whose algorithm is fixed by the Java
         * specification, so a recorded seed reproduces the same lot on any JVM and Kotlin version.
         * (kotlin.random.Random only promises the same sequence within one Kotlin version.)
         */
        fun <T> drawLots(items: List<T>, seed: Long): List<T> {
            val random = java.util.Random(seed)
            val result = items.toMutableList()
            for (i in result.size - 1 downTo 1) {
                val j = random.nextInt(i + 1)
                val tmp = result[i]
                result[i] = result[j]
                result[j] = tmp
            }
            return result
        }
    }
}
