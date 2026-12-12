package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.InMemoryElectionsDataSource.Companion.rawBallot
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.plugins.newElection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ValidationTest {
    private val electionId = ElectionId()
    private val a = ElectionCandidate(electionId = electionId, name = "A")
    private val b = ElectionCandidate(electionId = electionId, name = "B")
    private val election = Election(electionId, name = "E", administrators = emptySet(), candidates = setOf(a, b))

    @Test
    fun `a full or partial ballot ranked 1, 2, 3 is accepted`() {
        validateBallot(election, rawBallot(listOf(a.id to 1, b.id to 2)))
        validateBallot(election, rawBallot(listOf(b.id to 1)))
        // Order in the request doesn't matter, only the ranks.
        validateBallot(election, rawBallot(listOf(b.id to 2, a.id to 1)))
    }

    @Test
    fun `bad ballots are rejected with a reason`() {
        assertFailsWith<InvalidBallot> { validateBallot(election, rawBallot(emptyList())) }
        assertFailsWith<InvalidBallot> { validateBallot(election, rawBallot(listOf(CandidateId() to 1))) }
        assertFailsWith<InvalidBallot> { validateBallot(election, rawBallot(listOf(a.id to 1, a.id to 2))) }
        assertFailsWith<InvalidBallot> { validateBallot(election, rawBallot(listOf(a.id to 1, b.id to 1))) }
        assertFailsWith<InvalidBallot> { validateBallot(election, rawBallot(listOf(a.id to 1, b.id to 3))) }
        assertFailsWith<InvalidBallot> { validateBallot(election, rawBallot(listOf(a.id to 0))) }
    }

    @Test
    fun `a new election stores its seats and trims names`() {
        val admin = UserId()
        val created = newElection(CreateElectionRequest(" Board ", names("A ", "B", " "), numWinners = 2), admin)
        assertEquals("Board", created.name)
        assertEquals(setOf("A", "B"), created.candidates.map { it.name }.toSet())
        assertEquals(2, created.numWinners)
        assertEquals(setOf(admin), created.administrators)
    }

    @Test
    fun `a new election needs a name, a candidate and a sensible number of seats`() {
        val admin = UserId()
        assertFailsWith<InvalidElection> { newElection(CreateElectionRequest(" ", names("A")), admin) }
        assertFailsWith<InvalidElection> { newElection(CreateElectionRequest("E", names()), admin) }
        assertFailsWith<InvalidElection> { newElection(CreateElectionRequest("E", names("A"), numWinners = 0), admin) }
        assertFailsWith<InvalidElection> { newElection(CreateElectionRequest("E", names("A", "B"), numWinners = 3), admin) }
    }

    private fun names(vararg names: String) = names.map { CandidateRequest(it) }
}
