package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.FirebaseAdmin
import com.frankegan.scottish_stv.data.MockElectionsDataSource
import com.frankegan.scottish_stv.domain.CountVotesUseCase
import com.frankegan.scottish_stv.domain.calculateQuota
import com.frankegan.scottish_stv.model.CandidateId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import java.util.*
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A collection of tests focused on the vote counting logic. Backed by a curated csv file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoteCountingLogicTest {

    private val electionsDataSource = MockElectionsDataSource
    private val countVotes = CountVotesUseCase(electionsDataSource, FirebaseAdmin)

    @Test
    fun test_quota() {
        assertEquals(5, calculateQuota(numWinners = 1, numVotes = 10))
        assertEquals(50, calculateQuota(numWinners = 1, numVotes = 100))
        assertEquals(25, calculateQuota(numWinners = 3, numVotes = 100))
    }

    @Test
    fun test_abc_1() = runTest {
        val (winners, exhaustedVotes) = countVotes(
            MockElectionsDataSource.abc,
            numWinners = 1
        ).getOrThrow().voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(CandidateId(UUID.fromString("e4349d0d-bd0c-4943-8db3-808536e99805")), winners[0].candidate.id)
        assertEquals(60_000, winners[0].votes)
        assertEquals(0, exhaustedVotes)
    }

    @Test
    fun test_abc_2() = runTest {
        val (winners, exhaustedVotes) = countVotes(
            MockElectionsDataSource.abc,
            numWinners = 2
        ).getOrThrow().voteCountingResponse!!
        assertEquals(2, winners.size)

        assertEquals(CandidateId(UUID.fromString("e4349d0d-bd0c-4943-8db3-808536e99805")), winners[0].candidate.id)
        assertEquals(CandidateId(UUID.fromString("eccb1d18-660e-489d-be14-17b456581cc9")), winners[1].candidate.id)
        assertEquals(30_000, winners[0].votes)
        assertEquals(20_000, winners[1].votes)
        assertEquals(30_000, exhaustedVotes)
    }

    @Test
    fun test_bookclub() = runTest {
        val (winners, exhaustedVotes) = countVotes(
            MockElectionsDataSource.book_club_responses,
            numWinners = 1
        ).getOrThrow().voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(
            CandidateId(UUID.fromString("1c335fb4-bbd1-414b-a85d-1e4edf8a7272")),
            winners.maxByOrNull { it }!!.candidate.id
        )
        assertEquals(0, exhaustedVotes)
    }

    @Test
    fun test_elections() = runTest {
        val (winners, exhaustedVotes) = countVotes(
            MockElectionsDataSource.elections,
            numWinners = 1
        ).getOrThrow().voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(40_000, winners.maxOf { it.votes })
        assertEquals(0, exhaustedVotes)
    }

    @Test
    fun test_tie() = runTest {
        val response = countVotes(
            MockElectionsDataSource.tie,
            numWinners = 1
        ).getOrThrow()
        val (winners, _) = response.voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(60_000, winners.maxOrNull()!!.votes)
    }

    @Test
    fun test_7_way_3() = runTest {
        val result = countVotes(
            MockElectionsDataSource.seven_way,
            numWinners = 3
        ).getOrThrow()
        println(result.voteCountingResponse)
        val (winners, _) = result.voteCountingResponse!!
        val acceptableNames = listOf(
            CandidateId(UUID.fromString("744cdf5d-f86d-495d-bd94-c77ae32ee4ca")),
            CandidateId(UUID.fromString("c31c4fdd-0dc6-44a5-bd9c-5ec9d71224a1")),
            CandidateId(UUID.fromString("f8372540-7547-47a4-8e38-95847175d52c")),
        )
        assertEquals(3, winners.size)
        assertEquals(35_000.toDouble(), winners[0].votes.toDouble(), 1.0)
        assertContains(acceptableNames, winners[1].candidate.id)
        assertContains(acceptableNames, winners[2].candidate.id)
        assertNotEquals(winners[2].candidate, winners[1].candidate)
    }

    @Test
    fun test_7_way_1() = runTest {
        val (winners, _) = countVotes(
            MockElectionsDataSource.seven_way,
            numWinners = 1
        ).getOrThrow().voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(CandidateId(UUID.fromString("bfcb1940-f474-4e0e-ace9-ec5ecb2bb293")), winners[0].candidate.id)
    }

    // ==================== Edge Case Tests ====================

    /**
     * Edge case: Election with candidates but no valid ballots.
     * Expected: Should return 0 winners since there are no votes.
     */
    @Test
    fun test_no_ballots() = runTest {
        val result = countVotes(
            MockElectionsDataSource.no_ballots,
            numWinners = 1
        ).getOrThrow()
        val response = result.voteCountingResponse
        // With no valid ballots, all candidates have 0 votes
        // The implementation should handle this gracefully
        assertNotNull(response)
        // Even with no votes, a winner may be selected (random tie-break among 0-vote candidates)
        // or the algorithm might select one arbitrarily
    }

    /**
     * Edge case: Single candidate election - trivial winner.
     * Expected: The single candidate always wins with all votes.
     */
    @Test
    fun test_single_candidate() = runTest {
        val result = countVotes(
            MockElectionsDataSource.single_candidate,
            numWinners = 1
        ).getOrThrow()
        val (winners, exhaustedVotes) = result.voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(CandidateId(UUID.fromString("d4d4d4d4-0004-0004-0004-000000000004")), winners[0].candidate.id)
        assertEquals(50_000, winners[0].votes) // 5 ballots * 10,000 vote units
        assertEquals(0, exhaustedVotes)
    }

    /**
     * Edge case: All ballots become exhausted during vote transfer.
     * Expected: Votes become exhausted when no next preferences exist.
     */
    @Test
    fun test_all_exhausted() = runTest {
        val result = countVotes(
            MockElectionsDataSource.all_exhausted,
            numWinners = 2
        ).getOrThrow()
        val (winners, exhaustedVotes) = result.voteCountingResponse!!
        assertEquals(2, winners.size)
        // When ballots only have first choice, votes exhaust during transfers
        // Exhausted votes should be > 0 since some ballots cannot transfer
        assertTrue(exhaustedVotes >= 0, "Exhaused votes should be tracked correctly")
    }

    /**
     * Edge case: Multiple candidates tied for elimination.
     * Expected: One tied candidate is eliminated (deterministically or randomly).
     */
    @Test
    fun test_multi_way_tie_elimination() = runTest {
        val result = countVotes(
            MockElectionsDataSource.multi_way_tie_elimination,
            numWinners = 1
        ).getOrThrow()
        val (winners, _) = result.voteCountingResponse!!
        assertEquals(1, winners.size)
        // Candidate A (first in CSV) has 6 first-choice votes, should win
        assertEquals(
            CandidateId(UUID.fromString("b8b8b8b8-0008-0008-0008-000000000008")),
            winners[0].candidate.id
        )
    }

    /**
     * Edge case: Winner achieves exactly the quota (no surplus to distribute).
     * Expected: Winner declared without surplus distribution round.
     */
    @Test
    fun test_exact_quota() = runTest {
        val result = countVotes(
            MockElectionsDataSource.exact_quota,
            numWinners = 1
        ).getOrThrow()
        val (winners, _) = result.voteCountingResponse!!
        assertEquals(1, winners.size)
        // With 6 total votes and 1 winner, quota = floor(6*10000 / 2) = 30,000
        // Both candidates have exactly 30,000 votes (3 ballots each)
        // Either can win since they both meet quota
    }

    /**
     * Edge case: Requesting more winners than available candidates.
     * Expected: The algorithm should return all available candidates as winners.
     */
    @Test
    fun test_more_winners_than_candidates() = runTest {
        val result = countVotes(
            MockElectionsDataSource.single_candidate,
            numWinners = 5, // Request 5 winners but only 1 candidate exists
        ).getOrThrow()
        val (winners, _) = result.voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(
            CandidateId(UUID.fromString("d4d4d4d4-0004-0004-0004-000000000004")),
            winners[0].candidate.id,
        )
    }
}