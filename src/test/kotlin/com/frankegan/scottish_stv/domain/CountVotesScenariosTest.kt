package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource
import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource.Companion.rawBallot
import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.RoundAction.*
import com.frankegan.scottish_stv.model.VoteCountingResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * Scenario tests for [CountVotesUseCase] using small elections declared in code.
 *
 * Every valid ballot is worth 10,000 vote units, so "A 40,000" means four ballots' worth.
 * Ballots are written as candidate names in preference order: `listOf("C", "B")` ranks C first, B second.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CountVotesScenariosTest {

    private val data = InMemoryElectionsDataSource()
    private val countVotes = CountVotesUseCase(data, NoOpAuthenticationDataSource)

    private fun ballots(vararg groups: Pair<Int, List<String>>): List<List<String>> =
        groups.flatMap { (count, ranking) -> List(count) { ranking } }

    private suspend fun count(electionId: ElectionId, seats: Int): VoteCountingResponse =
        countVotes(electionId, seats).getOrThrow().voteCountingResponse!!

    private fun VoteCountingResponse.winnerNames() = winners.map { it.candidate.name }
    private fun VoteCountingResponse.actions() = rounds.map { it.action }

    // ==================== Single seat (instant run-off) ====================

    @Test
    fun `single seat - a first-round majority wins immediately`() = runTest {
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(6 to listOf("A"), 3 to listOf("B"), 1 to listOf("C")),
        )
        val result = count(id, seats = 1)

        assertEquals(listOf("A"), result.winnerNames())
        assertEquals(60_000, result.winners.single().votes)
        assertEquals(listOf(FinishCounting), result.actions())
        assertEquals(50_001, result.rounds.single().quota)
        assertEquals(0, result.exhausted)
    }

    @Test
    fun `run-off - the last-place candidate's votes transfer and decide the winner`() = runTest {
        // A leads on first preferences, but C's voters prefer B, so B overtakes A.
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(4 to listOf("A"), 3 to listOf("B"), 2 to listOf("C", "B")),
        )
        val result = count(id, seats = 1)

        assertEquals(listOf("B"), result.winnerNames())
        assertEquals(50_000, result.winners.single().votes)
        assertEquals(listOf(RedistributeLoser, FinishCounting), result.actions())
        // Round 1 shows everyone still in; round 2 shows C gone and A unchanged.
        assertEquals(setOf("A", "B", "C"), result.rounds[0].candidates.map { it.candidate.name }.toSet())
        assertEquals(listOf("A" to 40_000L), result.rounds[1].candidates.map { it.candidate.name to it.votes })
        assertEquals(0, result.exhausted)
    }

    @Test
    fun `run-off - several eliminations in a row`() = runTest {
        // D is eliminated (to C), then B (to C), and C goes from third to first.
        val id = data.election(
            listOf("A", "B", "C", "D"),
            ballots(
                6 to listOf("A"),
                4 to listOf("B", "C"),
                3 to listOf("C"),
                2 to listOf("D", "C"),
            ),
        )
        val result = count(id, seats = 1)

        assertEquals(listOf("C"), result.winnerNames())
        assertEquals(90_000, result.winners.single().votes)
        assertEquals(listOf(RedistributeLoser, RedistributeLoser, FinishCounting), result.actions())
        assertEquals(setOf("A", "B", "C"), result.rounds[1].candidates.map { it.candidate.name }.toSet())
        assertEquals(0, result.exhausted)
    }

    @Test
    fun `run-off - ballots with no further preference are exhausted at their real value`() = runTest {
        // C's two voters ranked nobody else, so 20,000 votes exhaust when C is eliminated.
        // Neither A nor B then reaches the fixed quota, so B is eliminated too (exhausting 30,000).
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(4 to listOf("A"), 3 to listOf("B"), 2 to listOf("C")),
        )
        val result = count(id, seats = 1)

        assertEquals(listOf("A"), result.winnerNames())
        assertEquals(20_000, result.rounds[1].exhausted)
        assertEquals(50_000, result.exhausted)
    }

    @Test
    fun `run-off - a candidate nobody ranked first is eliminated first`() = runTest {
        val id = data.election(
            listOf("A", "B", "C", "D"),
            ballots(2 to listOf("A"), 2 to listOf("B"), 1 to listOf("C", "A")),
        )
        val result = count(id, seats = 1)

        assertEquals(listOf("A"), result.winnerNames())
        val round1 = result.rounds[0].candidates.associate { it.candidate.name to it.votes }
        assertEquals(0, round1["D"])
        assertFalse(result.rounds[1].candidates.any { it.candidate.name == "D" }, "D should be eliminated first")
        assertEquals(30_000, result.winners.single().votes)
    }

    @Test
    fun `single seat - an exact two-way tie still produces exactly one winner`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(2 to listOf("A"), 2 to listOf("B")))
        val result = count(id, seats = 1)

        assertEquals(1, result.winners.size)
        assertContains(listOf("A", "B"), result.winnerNames().single())
        assertEquals(20_000, result.winners.single().votes)
    }

    // ==================== Multiple seats (STV) ====================

    @Test
    fun `two seats - both candidates over quota are elected in round one`() = runTest {
        // A 6:4 split between two slates elects one from each; the majority does not take both seats.
        val id = data.election(
            listOf("X1", "X2", "Y1", "Y2"),
            ballots(6 to listOf("X1", "X2"), 4 to listOf("Y1", "Y2")),
        )
        val result = count(id, seats = 2)

        assertEquals(setOf("X1", "Y1"), result.winnerNames().toSet())
        assertEquals(listOf(FinishCounting), result.actions())
    }

    @Test
    fun `two seats - a winner's surplus transfers to elect the second seat`() = runTest {
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(6 to listOf("A", "B"), 3 to listOf("C"), 1 to listOf("B")),
        )
        val result = count(id, seats = 2)

        assertEquals(listOf("A", "B"), result.winnerNames())
        assertEquals(listOf(DistributeSurplus, FinishCounting), result.actions())
        // Quota is 33,334; A's surplus of 26,666 moves to B (rounding may lose a few units).
        assertEquals(33_334, result.rounds[0].quota)
        val b = result.winners.first { it.candidate.name == "B" }.votes
        assertTrue(b in 36_660..36_666, "B should have about 36,666 votes but had $b")
    }

    @Test
    fun `two seats - a surplus is split by next preference and the rest exhausts`() = runTest {
        // Half of A's voters continue to B and half ranked only A. A's 26,666 surplus should
        // split about evenly: ~13,333 to B and ~13,333 exhausted. No votes should be lost.
        val id = data.election(
            listOf("A", "B", "C", "D"),
            ballots(3 to listOf("A", "B"), 3 to listOf("A"), 3 to listOf("C"), 1 to listOf("D")),
        )
        val result = count(id, seats = 2)

        val afterSurplus = result.rounds[1]
        val b = afterSurplus.candidates.first { it.candidate.name == "B" }.votes
        assertTrue(b in 13_330..13_334, "B should receive about 13,333 votes but had $b")
        assertTrue(afterSurplus.exhausted in 13_330..13_334, "About 13,333 votes should exhaust but ${afterSurplus.exhausted} did")
    }

    // ==================== Quota ====================
    // The Droop quota, floor(total valid votes / (seats + 1)) + 1, is set once from the first-round
    // votes and never recalculated. When only as many candidates remain as there are seats left,
    // they are all elected even if below quota.

    @Test
    fun `quota is the Droop quota`() {
        assertEquals(50_001, calculateQuota(numWinners = 1, numVotes = 100_000))
        assertEquals(33_334, calculateQuota(numWinners = 2, numVotes = 100_000))
        assertEquals(30_001, calculateQuota(numWinners = 3, numVotes = 120_000))
        assertEquals(1, calculateQuota(numWinners = 1, numVotes = 0))
    }

    @Test
    fun `quota stays fixed after ballots exhaust`() = runTest {
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(4 to listOf("A"), 3 to listOf("B"), 2 to listOf("C")),
        )
        val result = count(id, seats = 1)

        // 90,000 valid votes -> 45,001 in every round, even after 50,000 votes exhaust.
        assertTrue(result.rounds.size > 1)
        assertEquals(setOf(45_001L), result.rounds.map { it.quota }.toSet())
    }

    @Test
    fun `quota stays fixed after a winner is elected`() = runTest {
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(6 to listOf("A", "B"), 3 to listOf("C"), 1 to listOf("B")),
        )
        val result = count(id, seats = 2)

        assertEquals(listOf(33_334L, 33_334L), result.rounds.map { it.quota })
    }

    @Test
    fun `the last remaining candidate fills the seat below quota`() = runTest {
        // A wins one seat outright. Everyone voted for one candidate only, so C's votes exhaust
        // when C is eliminated and B, the only candidate left, is elected with 30,000 < 30,001.
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(4 to listOf("A"), 3 to listOf("B"), 2 to listOf("C")),
        )
        val result = count(id, seats = 2)

        assertEquals(listOf("A", "B"), result.winnerNames())
        val quota = result.rounds.first().quota
        assertEquals(30_001, quota)
        val b = result.winners.first { it.candidate.name == "B" }.votes
        assertTrue(b < quota, "B should be elected below quota but had $b")
        assertEquals(FinishCounting, result.rounds.last().action)
    }

    @Test
    fun `candidates are elected without a count when they equal the seats left`() = runTest {
        // Three candidates for three seats: all are elected in the first round, whatever their votes.
        val id = data.election(
            listOf("A", "B", "C"),
            ballots(8 to listOf("A"), 1 to listOf("B"), 1 to listOf("C")),
        )
        val result = count(id, seats = 3)

        assertEquals(setOf("A", "B", "C"), result.winnerNames().toSet())
        assertEquals(listOf(FinishCounting), result.actions())
    }

    @Test
    fun `no more candidates than seats can reach a static quota`() = runTest {
        // With a fixed Droop quota at most two candidates can reach it for two seats,
        // so the count never elects extra winners that have to be dropped.
        val id = data.election(
            listOf("A", "B", "C", "D"),
            ballots(4 to listOf("A", "B"), 3 to listOf("B", "C"), 3 to listOf("C", "D"), 2 to listOf("D", "A")),
        )
        val result = count(id, seats = 2)

        assertEquals(2, result.winners.size)
        result.rounds.forEach { round -> assertTrue(round.winners.size <= 2) }
    }

    @Test
    fun `three seats - elimination and surplus transfers fill every seat`() = runTest {
        val id = data.election(
            listOf("A", "B", "C", "D", "E"),
            ballots(
                4 to listOf("A", "D"),
                3 to listOf("B"),
                3 to listOf("C"),
                1 to listOf("D", "B"),
                1 to listOf("E", "C"),
            ),
        )
        val result = count(id, seats = 3)

        assertEquals(3, result.winners.size)
        assertEquals(setOf("A", "B", "C"), result.winnerNames().toSet())
        assertEquals("A", result.winnerNames().first())
    }

    @Test
    fun `more seats than candidates elects every candidate instead of failing`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(3 to listOf("A"), 1 to listOf("B")))
        val result = countVotes(id, numWinners = 3)

        assertTrue(result.isSuccess, "Counting failed: ${result.exceptionOrNull()}")
        assertEquals(setOf("A", "B"), result.getOrThrow().voteCountingResponse!!.winnerNames().toSet())
    }

    // ==================== Ballot validity and election state ====================

    @Test
    fun `invalid ballots are ignored`() = runTest {
        val id = data.election(listOf("A", "B", "C"), ballots(2 to listOf("A"), 1 to listOf("B")))
        val (a, b, c) = listOf("A", "B", "C").map { data.candidateId(id, it) }
        // Malformed ballots that would hand B the win if they were counted.
        data.addBallots(
            id,
            listOf(
                rawBallot(emptyList()), // empty
                rawBallot(listOf(b to 1, a to 1)), // duplicate rank
                rawBallot(listOf(b to 1, a to 3)), // gap in ranks
                rawBallot(listOf(b to 2)), // doesn't start at 1
                rawBallot(listOf(b to 1, a to 2, c to 3, b to 4)), // more rankings than candidates
            ),
        )
        val result = count(id, seats = 1)

        assertEquals(listOf("A"), result.winnerNames())
        val round1 = result.rounds[0]
        assertEquals(30_000, round1.candidates.sumOf { it.votes } + round1.winners.sumOf { it.votes })
    }

    @Test
    fun `an open election is not counted`() = runTest {
        val id = data.election(listOf("A", "B"), ballots(1 to listOf("A")), isOpen = true)
        val response = countVotes(id, numWinners = 1).getOrThrow()
        assertNull(response.voteCountingResponse)
        assertEquals(id, response.election.id)
    }

    @Test
    fun `a closed election with no ballots counts without failing`() = runTest {
        val id = data.election(listOf("A", "B"), ballots())
        val result = countVotes(id, numWinners = 1)
        assertTrue(result.isSuccess, "Counting failed: ${result.exceptionOrNull()}")
        assertTrue(result.getOrThrow().voteCountingResponse!!.winners.all { it.votes == 0L })
    }

    @Test
    fun `counting is deterministic in outcome across repeated runs`() = runTest {
        // Each run stores nothing new after the first, and the stored result must not change.
        val id = data.election(
            listOf("A", "B", "C", "D"),
            ballots(6 to listOf("A"), 4 to listOf("B", "C"), 3 to listOf("C"), 2 to listOf("D", "C")),
        )
        repeat(25) {
            assertEquals(listOf("C"), count(id, seats = 1).winnerNames())
        }
    }
}
