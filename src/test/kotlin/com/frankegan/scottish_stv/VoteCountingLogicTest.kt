package com.frankegan.scottish_stv

import com.frankegan.scottish_stv.data.NoOpAuthenticationDataSource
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

/**
 * A collection of tests focused on the vote counting logic. Backed by a curated csv file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoteCountingLogicTest {

    private val electionsDataSource = MockElectionsDataSource
    private val countVotes = CountVotesUseCase(electionsDataSource, NoOpAuthenticationDataSource)

    @Test
    fun test_quota() {
        assertEquals(6, calculateQuota(numWinners = 1, numVotes = 10))
        assertEquals(51, calculateQuota(numWinners = 1, numVotes = 100))
        assertEquals(26, calculateQuota(numWinners = 3, numVotes = 100))
    }

    @Test
    fun test_abc_1() = runTest {
        val (winners, exhaustedVotes) = countVotes(MockElectionsDataSource.abc, numWinners = 1).getOrThrow().voteCountingResponse!!
        assertEquals(1, winners.size)
        assertEquals(CandidateId(UUID.fromString("e4349d0d-bd0c-4943-8db3-808536e99805")), winners[0].candidate.id)
        assertEquals(60_000, winners[0].votes)
        assertEquals(0, exhaustedVotes)
    }

    @Test
    fun test_abc_2() = runTest {
        val (winners, exhaustedVotes) = countVotes(MockElectionsDataSource.abc, numWinners = 2).getOrThrow().voteCountingResponse!!
        assertEquals(2, winners.size)

        assertEquals(CandidateId(UUID.fromString("e4349d0d-bd0c-4943-8db3-808536e99805")), winners[0].candidate.id)
        assertEquals(CandidateId(UUID.fromString("eccb1d18-660e-489d-be14-17b456581cc9")), winners[1].candidate.id)
        // Droop quota for 90,000 votes and 2 seats is 30,001. The first winner keeps exactly the quota
        // and its 29,999 surplus exhausts. The third candidate is then eliminated (10,000 exhausts),
        // leaving the second winner as the only candidate for the last seat.
        assertEquals(30_001, winners[0].votes)
        assertEquals(20_000, winners[1].votes)
        assertEquals(39_999, exhaustedVotes)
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
        // After the first elimination two candidates tie on 40,000, one short of the 40,001 quota.
        // One is eliminated and every vote transfers to the other.
        assertEquals(80_000, winners.maxOf { it.votes })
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
}