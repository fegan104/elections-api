package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.model.ElectionCandidate
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.RoundAction.*
import com.frankegan.scottish_stv.model.TieBreakMethod
import com.frankegan.scottish_stv.model.VoteCountingResponse
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * Ties must be broken the same way every time: by the most recent earlier round where the tied
 * candidates differed, and failing that by a lot drawn from the election's recorded seed.
 */
class TieBreakingTest {

    private val data = InMemoryElectionsDataSource()

    private fun ballots(vararg groups: Pair<Int, List<String>>): List<List<String>> =
        groups.flatMap { (count, ranking) -> List(count) { ranking } }

    /** Counts directly, bypassing storage, with the inputs in the order given. */
    private suspend fun countWithSeed(id: ElectionId, seats: Int, seed: Long, shuffle: Boolean = false): VoteCountingResponse {
        val candidates = data.getElectionCandidates(id).getOrThrow()
        val ballots = data.getElectionBallots(id).getOrThrow()
        return countVotes(
            id,
            if (shuffle) candidates.shuffled() else candidates,
            if (shuffle) ballots.shuffled() else ballots,
            seats,
            seed,
        )
    }

    private fun VoteCountingResponse.winnerNames() = winners.map { it.candidate.name }

    private fun lotLoser(id: ElectionId, seed: Long, among: Set<String>): String {
        val candidates = data.candidates(id)
        return TieBreaker(candidates, seed).lotOrder.last { it.name in among }.name
    }

    private fun InMemoryElectionsDataSource.candidates(id: ElectionId): List<ElectionCandidate> =
        kotlinx.coroutines.runBlocking { getElectionCandidates(id).getOrThrow() }

    // ==================== Look back at earlier rounds ====================

    @Test
    fun `a tie for last place is broken by the most recent earlier round where they differed`() = runTest {
        // Round 1: A 5, B 3, C 2, D 1. D goes, and D's ballot lifts C to 3, level with B.
        // In round 1 B had more than C, so C is excluded, and C's ballots elect B.
        // (Excluding B instead would hand the seat to A.)
        val id = data.election(
            listOf("A", "B", "C", "D"),
            ballots(
                5 to listOf("A"),
                3 to listOf("B"),
                2 to listOf("C", "B"),
                1 to listOf("D", "C", "B"),
            ),
        )
        repeat(20) { seed ->
            val result = countWithSeed(id, seats = 1, seed = seed.toLong(), shuffle = true)

            assertEquals(listOf("B"), result.winnerNames(), "seed $seed")
            assertEquals(listOf(RedistributeLoser, RedistributeLoser, FinishCounting), result.rounds.map { it.action })
            val tieBreak = result.rounds[1].tieBreaks.single()
            assertEquals(setOf("B", "C"), tieBreak.candidates.map { it.name }.toSet())
            assertEquals(TieBreakMethod.EarlierRound, tieBreak.method)
            assertEquals(1, tieBreak.decidingRound)
            assertTrue(result.rounds[0].tieBreaks.isEmpty())
        }
    }

    @Test
    fun `rounds where the tied candidates were level are skipped when looking back`() = runTest {
        // One seat, 16 ballots, quota 9.
        //   round 1: A 6, B 4, C 3, D 2, E 1 -> E out, to D
        //   round 2: A 6, B 4, C 3, D 3      -> C/D tie; C led in round 1, so D out, to C
        //   round 3: A 6, C 6, B 4           -> B out, exhausts
        //   round 4: A 6, C 6                -> tie; level in round 3 too, but A led in round 2, so C out
        val id = data.election(
            listOf("A", "B", "C", "D", "E"),
            ballots(
                6 to listOf("A"),
                4 to listOf("B"),
                3 to listOf("C"),
                2 to listOf("D", "C"),
                1 to listOf("E", "D", "C"),
            ),
        )
        val result = countWithSeed(id, seats = 1, seed = 0, shuffle = true)

        assertEquals(listOf("A"), result.winnerNames())
        val dTie = result.rounds[1].tieBreaks.single()
        assertEquals(setOf("C", "D"), dTie.candidates.map { it.name }.toSet())
        assertEquals(1, dTie.decidingRound)
        val finalTie = result.rounds[3].tieBreaks.single()
        assertEquals(setOf("A", "C"), finalTie.candidates.map { it.name }.toSet())
        assertEquals(TieBreakMethod.EarlierRound, finalTie.method)
        assertEquals(2, finalTie.decidingRound)
    }

    @Test
    fun `when tied candidates differed in several earlier rounds, the latest one counts`() {
        // Direct check of the rule: X led Y in round 1 but trailed in round 2; they're level in round 3.
        val electionId = ElectionId()
        val x = ElectionCandidate(electionId = electionId, name = "X")
        val y = ElectionCandidate(electionId = electionId, name = "Y")
        val tieBreaker = TieBreaker(listOf(x, y), seed = 0)
        fun stage(xVotes: Int, yVotes: Int) = listOf(
            candidate(x, xVotes),
            candidate(y, yVotes),
        )
        tieBreaker.recordStage(stage(5, 3))
        tieBreaker.recordStage(stage(4, 6))
        val now = stage(7, 7)
        tieBreaker.recordStage(now)

        var decidedBy: Int? = null
        val weakest = tieBreaker.weakest(now) { decidedBy = it.decidingRound }
        assertEquals("X", weakest.name.name)
        assertEquals(2, decidedBy)
    }

    // ==================== Lot from a recorded seed ====================

    @Test
    fun `a tie at every round is decided by the lot from the seed, the same way every time`() = runTest {
        // A and B are level from the start, so only the lot can separate them.
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(2 to listOf("A", "C"), 2 to listOf("B", "C"), 3 to listOf("C")),
        )
        val outcomes = mutableSetOf<String>()
        for (seed in 0L until 40L) {
            val expectedOut = lotLoser(id, seed, among = setOf("A", "B"))
            val first = countWithSeed(id, seats = 1, seed = seed)
            val tieBreak = first.rounds[0].tieBreaks.single()
            assertEquals(TieBreakMethod.Lot, tieBreak.method)
            assertNull(tieBreak.decidingRound)
            assertFalse(first.rounds[1].candidates.any { it.candidate.name == expectedOut }, "seed $seed")
            outcomes += expectedOut

            // Same seed, inputs in any order: identical result.
            repeat(5) { assertEquals(first, countWithSeed(id, seats = 1, seed = seed, shuffle = true)) }
            assertEquals(seed, first.tieBreakSeed)
        }
        assertEquals(setOf("A", "B"), outcomes, "Different seeds should be able to exclude either candidate")
    }

    @Test
    fun `an exact tie for a single seat picks the same winner for the same seed`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(2 to listOf("A"), 2 to listOf("B")))
        for (seed in 0L until 10L) {
            val winner = countWithSeed(id, seats = 1, seed = seed).winnerNames().single()
            assertEquals(lotLoser(id, seed, setOf("A", "B")).let { if (it == "A") "B" else "A" }, winner)
            repeat(5) { assertEquals(winner, countWithSeed(id, seats = 1, seed = seed, shuffle = true).winnerNames().single()) }
        }
    }

    @Test
    fun `the lot draw is pinned so a recorded seed means the same thing in every release`() {
        // If this fails, the lot algorithm changed and old seeds would no longer reproduce old counts.
        assertEquals(listOf(2, 3, 4, 5, 1), TieBreaker.drawLots(listOf(1, 2, 3, 4, 5), seed = 42))
        assertEquals(listOf(5, 4, 1, 3, 2), TieBreaker.drawLots(listOf(1, 2, 3, 4, 5), seed = 7))
    }

    @Test
    fun `seeds fit in a JavaScript number`() {
        repeat(1_000) {
            val seed = drawTieBreakSeed()
            assertTrue(seed in 0..(1L shl 53) - 1)
        }
    }

    // ==================== Count once, store, and serve the stored result ====================

    private val countVotes = CountVotesUseCase(data, NoOpAuthenticationDataSource)

    @Test
    fun `a closed election is counted once and later requests get the stored result`() = runTest {
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(2 to listOf("A", "C"), 2 to listOf("B", "C"), 3 to listOf("C")),
        )
        val first = countVotes(id, 1).getOrThrow().voteCountingResponse!!
        assertEquals(first, data.storedResults[id to 1])
        val seed = data.tieBreakSeeds.getValue(id)
        assertEquals(seed, first.tieBreakSeed)

        // Even if the inputs somehow changed, viewers keep seeing the stored count.
        data.addBallots(id, ballots(5 to listOf("A")).map { names ->
            InMemoryElectionsDataSource.rawBallot(names.mapIndexed { i, n -> data.candidateId(id, n) to i + 1 })
        })
        repeat(5) { assertEquals(first, countVotes(id, 1).getOrThrow().voteCountingResponse) }
    }

    @Test
    fun `every number of seats uses the election's one seed`() = runTest {
        val id = data.election(listOf("A", "B", "C"), ballots(2 to listOf("A"), 2 to listOf("B"), 2 to listOf("C")))
        val oneSeat = countVotes(id, 1).getOrThrow().voteCountingResponse!!
        val twoSeats = countVotes(id, 2).getOrThrow().voteCountingResponse!!
        assertEquals(oneSeat.tieBreakSeed, twoSeats.tieBreakSeed)
        assertEquals(setOf(id to 1, id to 2), data.storedResults.keys)
    }

    @Test
    fun `a seed recorded at close is the one the count uses`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(1 to listOf("A"), 1 to listOf("B")), isOpen = true)
        assertNull(countVotes(id, 1).getOrThrow().voteCountingResponse, "Open elections aren't counted")
        assertTrue(data.storedResults.isEmpty())

        data.closeElection(id)
        data.getOrStoreTieBreakSeed(id) { 123L }
        assertEquals(123L, countVotes(id, 1).getOrThrow().voteCountingResponse!!.tieBreakSeed)
    }

    @Test
    fun `more seats than candidates is counted but not stored`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(1 to listOf("A")))
        countVotes(id, 5).getOrThrow()
        assertTrue(data.storedResults.isEmpty())
        assertTrue(data.tieBreakSeeds.containsKey(id))
    }

    @Test
    fun `zero seats is rejected`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(1 to listOf("A")))
        assertTrue(countVotes(id, 0).isFailure)
    }
}

/** A candidate holding [votes] ballot-units of 10,000, i.e. [votes] whole ballots. */
private fun candidate(c: ElectionCandidate, votes: Int) =
    com.frankegan.scottish_stv.model.Candidate(c, List(votes) { emptyList() })
