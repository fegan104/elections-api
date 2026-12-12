package com.frankegan.scottish_stv

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.*
import com.frankegan.scottish_stv.domain.*
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.plugins.ADDED_COLUMNS
import com.frankegan.scottish_stv.plugins.addMissingColumns
import com.frankegan.scottish_stv.sqldelight.Database
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.h2.jdbcx.JdbcDataSource
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A collection of tests focused on the correctness of our SQL queries and model parsing.
 * A Postgres elections database must be running in order to execute these tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostgresDatabaseTest {
    private val electionsDataSource: ElectionsDataSource by lazy { SqlDelightElectionsDataSource(database) }
    private val countVotes by lazy { CountVotesUseCase(electionsDataSource, NoOpAuthenticationDataSource) }

    companion object {
        private lateinit var database: Database
        val dataSource = JdbcDataSource().apply {
            setURL("jdbc:h2:mem:test;DB_CLOSE_DELAY=-1")
            user = "root"
            password = ""
        }

        @BeforeAll
        @JvmStatic
        fun begin() {
            runBlocking {
                val driver = dataSource.asJdbcDriver()
                //hack in Postgres' TIMESTAMPTZ type
                driver.getConnection().use { connection ->
                    connection.createStatement().use { statement ->
                        statement.execute("CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP;")
                    }
                }
                database = Database(driver)
                Database.Schema.create(driver)
                addMissingColumns(driver)
            }
        }

        @AfterAll
        @JvmStatic
        fun finish() {
            dataSource.connection.close()
        }
    }

    @Test
    fun `A signed-in Firebase user is registered once, on first use`() = runTest {
        val getUser = GetUser(electionsDataSource)
        val firebaseUser = FirebaseUser(FirebaseUserId("google-${UUID.randomUUID()}"), "Ada Lovelace")
        val first = getUser(firebaseUser).getOrThrow()
        assertEquals("Ada Lovelace", first.name)
        // A second registration attempt (e.g. a racing request) hits the primary key and is ignored.
        electionsDataSource.saveUser(firebaseUser)
        assertEquals(first, getUser(firebaseUser).getOrThrow())
    }

    @Test
    fun `Insert an Election & User`() = runTest {
        val legElectionId = ElectionId()
        val adminId = UserId()
        val admin = User(adminId, "Admin")
        electionsDataSource.saveUser(admin)
        val election = Election(
            legElectionId,
            name = "Legislative",
            administrators = setOf(admin.id),
            candidates = setOf(
                ElectionCandidate(
                    electionId = legElectionId,
                    name = "Reds",
                ),
                ElectionCandidate(
                    electionId = legElectionId,
                    name = "Nationalists",
                ),
                ElectionCandidate(
                    electionId = legElectionId,
                    name = "Greens",
                ),
            ),
        )
        electionsDataSource.saveElection(election)

        assertEquals(
            legElectionId,
            electionsDataSource.getElectionById(legElectionId).getOrThrow().id
        )
        assertEquals(adminId, electionsDataSource.getUser(adminId).getOrThrow().id)
        assertThrows<Exception> {
            runBlocking {
                electionsDataSource.getUser(UserId()).getOrThrow()
            }
        }
        tearDownElection(electionsDataSource, legElectionId, adminId)
        assertThrows<Exception> {
            runBlocking {
                electionsDataSource.getUser(adminId).getOrThrow()
            }
        }
        assertThrows<Exception> {
            runBlocking {
                electionsDataSource.getElectionById(legElectionId).getOrThrow()
            }
        }
        assertThrows<Exception> {
            runBlocking {
                electionsDataSource.getElectionCandidates(legElectionId).getOrThrow()
            }
        }
    }

    @Test
    fun `Insert an Election & a Ballot`() = runTest {
        // Define Unique Id
        val legElectionId = ElectionId()
        val redId = CandidateId()
        val natId = CandidateId()
        val grnId = CandidateId()

        //Save Election Admin user account
        val adminId = UserId()
        val admin = User(adminId, "Admin")
        electionsDataSource.saveUser(admin)

        //Save Legislative Election + Candidates
        val election = Election(
            legElectionId,
            name = "Legislative",
            administrators = setOf(admin.id),
            candidates = setOf(
                ElectionCandidate(
                    redId,
                    electionId = legElectionId,
                    name = "Reds",
                ),
                ElectionCandidate(
                    natId,
                    electionId = legElectionId,
                    name = "Nationalists",
                ),
                ElectionCandidate(
                    grnId,
                    electionId = legElectionId,
                    name = "Greens",
                ),
            ),
        )
        electionsDataSource.saveElection(election)

        //Insert Ballots
        Ballot(
            rankings = listOf(
                BallotRanking(candidateId = redId, rank = 1),
                BallotRanking(candidateId = natId, rank = 2),
                BallotRanking(candidateId = grnId, rank = 3),
            )
        ).let {
            val voter = User(name = "one")
            electionsDataSource.saveUser(voter)
            electionsDataSource.saveRankVoteBallot(legElectionId, voter.id, it)
        }

        //Assert state with one vote
        electionsDataSource.closeElection(election.id)
        val winnersResponse = countVotes(legElectionId, 1).getOrThrow()
        val (winners, _) = winnersResponse.voteCountingResponse!!
        assertEquals(1, electionsDataSource.getElectionBallots(legElectionId).getOrThrow().size)
        assertEquals(1, winners.size)
        assertEquals(redId, winners.first().candidate.id)
        tearDownElection(electionsDataSource, legElectionId, adminId)
    }


    @Test
    fun `Insert an Election & Ballots`() = runTest {
        // Define Unique Id
        val legElectionId = ElectionId()
        val redId = CandidateId()
        val natId = CandidateId()
        val grnId = CandidateId()

        //Save Election Admin user account
        val adminId = UserId()
        val admin = User(adminId, "Admin")
        electionsDataSource.saveUser(admin)

        //Save Legislative Election + Candidates
        val election = Election(
            legElectionId,
            name = "Legislative",
            administrators = setOf(admin.id),
            candidates = setOf(
                ElectionCandidate(
                    redId,
                    electionId = legElectionId,
                    name = "Reds",
                ),
                ElectionCandidate(
                    natId,
                    electionId = legElectionId,
                    name = "Nationalists",
                ),
                ElectionCandidate(
                    grnId,
                    electionId = legElectionId,
                    name = "Greens",
                ),
            ),
        )
        electionsDataSource.saveElection(election)

        //Insert Ballots
        Ballot(
            rankings = listOf(
                BallotRanking(candidateId = redId, rank = 1),
                BallotRanking(candidateId = natId, rank = 2),
                BallotRanking(candidateId = grnId, rank = 3),
            )
        ).let {
            val voter = User(name = "one")
            electionsDataSource.saveUser(voter)
            electionsDataSource.saveRankVoteBallot(legElectionId, voter.id, it)
        }

        Ballot(
            rankings = listOf(
                BallotRanking(candidateId = redId, rank = 1),
                BallotRanking(candidateId = grnId, rank = 2),
                BallotRanking(candidateId = natId, rank = 3),
            )
        ).let {
            val voter = User(name = "two")
            electionsDataSource.saveUser(voter)
            electionsDataSource.saveRankVoteBallot(legElectionId, voter.id, it)
        }
        Ballot(
            rankings = listOf(
                BallotRanking(candidateId = natId, rank = 1),
                BallotRanking(candidateId = redId, rank = 2),
            )
        ).let {
            val voter = User(name = "three")
            electionsDataSource.saveUser(voter)
            electionsDataSource.saveRankVoteBallot(legElectionId, voter.id, it)
        }

        //Assert state with new ballots added
        electionsDataSource.closeElection(election.id)
        val (newWinners, _) = countVotes(legElectionId, 2).getOrThrow().voteCountingResponse!!
        assertEquals(2, newWinners.size)
        assertEquals(redId, newWinners.first().candidate.id)
        assertEquals(natId, newWinners.last().candidate.id)
        tearDownElection(electionsDataSource, legElectionId, adminId)
    }

    @Test
    fun `Cannot vote in Closed Election`() = runTest {
        val legElectionId = ElectionId()
        val adminId = UserId()
        val admin = User(adminId, "Admin")
        electionsDataSource.saveUser(admin)
        val election = Election(
            legElectionId,
            name = "Legislative",
            administrators = setOf(admin.id),
            candidates = setOf(
                ElectionCandidate(
                    electionId = legElectionId,
                    name = "Reds",
                ),
                ElectionCandidate(
                    electionId = legElectionId,
                    name = "Nationalists",
                ),
                ElectionCandidate(
                    electionId = legElectionId,
                    name = "Greens",
                ),
            ),
        )
        electionsDataSource.saveElection(election)
        electionsDataSource.closeElection(election.id)
        val voteResult = electionsDataSource.saveRankVoteBallot(legElectionId, adminId, Ballot(rankings = emptyList()))
        assertIs<ElectionClosed>(voteResult.exceptionOrNull())
    }

    @Test
    fun `A voter can change their ballot until the election closes, and only the latest counts`() = runTest {
        val electionId = ElectionId()
        val voter = User(UserId(), "Voter")
        electionsDataSource.saveUser(voter)
        val red = ElectionCandidate(electionId = electionId, name = "Reds")
        val green = ElectionCandidate(electionId = electionId, name = "Greens")
        electionsDataSource.saveElection(
            Election(electionId, name = "Changeable", administrators = setOf(voter.id), candidates = setOf(red, green), numWinners = 1)
        )
        val saveBallot = SaveBallotUseCase(electionsDataSource)
        assertEquals(null, electionsDataSource.getVoterBallot(electionId, voter.id).getOrThrow())

        saveBallot(electionId, voter.id, Ballot(rankings = listOf(BallotRanking(candidateId = red.id, rank = 1)))).getOrThrow()
        saveBallot(
            electionId, voter.id,
            Ballot(rankings = listOf(BallotRanking(candidateId = green.id, rank = 1), BallotRanking(candidateId = red.id, rank = 2))),
        ).getOrThrow()

        val ballots = electionsDataSource.getElectionBallots(electionId).getOrThrow()
        assertEquals(1, ballots.size)
        val stored = electionsDataSource.getVoterBallot(electionId, voter.id).getOrThrow()!!.rankings!!
        assertEquals(listOf(green.id to 1, red.id to 2), stored.map { it.candidateId to it.rank })
        assertEquals(setOf(voter.id), electionsDataSource.getElectionById(electionId).getOrThrow().voters)

        electionsDataSource.closeElection(electionId)
        val late = saveBallot(electionId, voter.id, Ballot(rankings = listOf(BallotRanking(candidateId = red.id, rank = 1))))
        assertIs<ElectionClosed>(late.exceptionOrNull())
        assertEquals(green.id, countVotes(electionId).getOrThrow().voteCountingResponse!!.winners.single().candidate.id)
        tearDownElection(electionsDataSource, electionId, voter.id)
    }

    @Test
    fun `A ballot cast before ballots were linked to voters can't be changed`() = runTest {
        val electionId = ElectionId()
        val voter = User(UserId(), "Early voter")
        electionsDataSource.saveUser(voter)
        val red = ElectionCandidate(electionId = electionId, name = "Reds")
        electionsDataSource.saveElection(
            Election(electionId, name = "Old", administrators = setOf(voter.id), candidates = setOf(red), numWinners = 1)
        )
        // How a vote was stored before: a voter row and an unlinked ballot.
        database.votersQueries.insertVoter(UUID.randomUUID(), voter.id.id, electionId.id, null)
        database.ballotsQueries.insertBallot(UUID.randomUUID(), electionId.id)

        val stored = electionsDataSource.getVoterBallot(electionId, voter.id).getOrThrow()
        assertEquals(StoredVote(rankings = null), stored)
        val election = electionsDataSource.getElectionById(electionId).getOrThrow()
        assertEquals(VoterBallotResponse(hasVoted = true, canChange = false), voterBallotResponse(election, stored))
        val again = SaveBallotUseCase(electionsDataSource)(
            electionId, voter.id, Ballot(rankings = listOf(BallotRanking(candidateId = red.id, rank = 1)))
        )
        assertIs<AlreadyVoted>(again.exceptionOrNull())
        tearDownElection(electionsDataSource, electionId, voter.id)
    }

    @Test
    fun `Guests vote once per link, can change their ballot, and are listed by their label`() = runTest {
        val electionId = ElectionId()
        val admin = User(UserId(), "Admin")
        electionsDataSource.saveUser(admin)
        val red = ElectionCandidate(electionId = electionId, name = "Reds")
        val green = ElectionCandidate(electionId = electionId, name = "Greens")
        electionsDataSource.saveElection(
            Election(electionId, name = "Guests", administrators = setOf(admin.id), candidates = setOf(red, green), numWinners = 1)
        )
        val guests = electionsDataSource.createGuestVoters(electionId, listOf("Ada", null, "Grace")).getOrThrow()
        assertEquals(listOf("Ada", "Guest 2", "Grace"), guests.map { it.label })
        assertEquals(3, guests.map { it.code }.toSet().size)
        // Numbering carries on from the links made before.
        assertEquals("Guest 4", electionsDataSource.createGuestVoters(electionId, listOf(null)).getOrThrow().single().label)

        val saveBallot = SaveBallotUseCase(electionsDataSource)
        val ada = guests[0]
        saveBallot.asGuest(electionId, ada.code, Ballot(rankings = listOf(BallotRanking(candidateId = red.id, rank = 1)))).getOrThrow()
        saveBallot.asGuest(electionId, ada.code, Ballot(rankings = listOf(BallotRanking(candidateId = green.id, rank = 1)))).getOrThrow()
        saveBallot.asGuest(electionId, guests[2].code, Ballot(rankings = listOf(BallotRanking(candidateId = green.id, rank = 1)))).getOrThrow()

        assertEquals(2, electionsDataSource.getElectionBallots(electionId).getOrThrow().size)
        val adaNow = electionsDataSource.getGuestVoter(electionId, ada.code).getOrThrow()!!
        assertTrue(adaNow.hasVoted)
        assertEquals(listOf(green.id), electionsDataSource.getGuestVoterBallot(adaNow).getOrThrow()!!.rankings!!.map { it.candidateId })
        assertEquals(setOf(ada.id, guests[2].id), electionsDataSource.getElectionById(electionId).getOrThrow().voters)
        assertEquals(setOf(ada.id, guests[2].id), electionsDataSource.getElectionsForUser(admin.id).getOrThrow().single().voters)

        val wrongCode = saveBallot.asGuest(electionId, "not-a-code", Ballot(rankings = listOf(BallotRanking(candidateId = red.id, rank = 1))))
        assertIs<GuestVoterNotFound>(wrongCode.exceptionOrNull())

        // A used link can't be removed; an unused one can.
        assertIs<GuestVoterUsed>(electionsDataSource.deleteGuestVoter(electionId, ada.id).exceptionOrNull())
        electionsDataSource.deleteGuestVoter(electionId, guests[1].id).getOrThrow()
        assertEquals(listOf("Ada", "Grace", "Guest 4"), electionsDataSource.getGuestVoters(electionId).getOrThrow().map { it.label })

        electionsDataSource.closeElection(electionId)
        val late = saveBallot.asGuest(electionId, ada.code, Ballot(rankings = listOf(BallotRanking(candidateId = red.id, rank = 1))))
        assertIs<ElectionClosed>(late.exceptionOrNull())
        val results = countVotes(electionId).getOrThrow()
        assertEquals(green.id, results.voteCountingResponse!!.winners.single().candidate.id)
        assertEquals(
            setOf(User(ada.id, "Ada", isGuest = true), User(guests[2].id, "Grace", isGuest = true)),
            results.voters.toSet(),
        )
        tearDownElection(electionsDataSource, electionId, admin.id)
    }

    @Test
    fun `The number of seats is stored and used for the results`() = runTest {
        val electionId = ElectionId()
        val admin = User(UserId(), "Admin")
        electionsDataSource.saveUser(admin)
        val candidates = listOf("A", "B", "C").map { ElectionCandidate(electionId = electionId, name = it) }
        electionsDataSource.saveElection(
            Election(electionId, name = "Two seats", administrators = setOf(admin.id), candidates = candidates.toSet(), numWinners = 2)
        )
        val stored = electionsDataSource.getElectionById(electionId).getOrThrow()
        assertEquals(2, stored.numWinners)
        assertEquals(setOf(admin.id), stored.administrators)
        assertEquals(2, electionsDataSource.getElectionsForUser(admin.id).getOrThrow().single().numWinners)
        assertEquals(setOf(admin.id), electionsDataSource.getElectionsForUser(admin.id).getOrThrow().single().administrators)

        electionsDataSource.closeElection(electionId)
        val result = countVotes(electionId).getOrThrow()
        assertEquals(2, result.voteCountingResponse!!.winners.size)
        tearDownElection(electionsDataSource, electionId, admin.id)
    }

    @Test
    fun `Adding missing columns again is harmless`() {
        addMissingColumns(dataSource.asJdbcDriver())
    }

    @Test
    fun `An election saved before seats were required gets one seat`() {
        val driver = dataSource.asJdbcDriver()
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE OldElections (id uuid PRIMARY KEY, numWinners integer)")
                statement.execute("INSERT INTO OldElections VALUES (RANDOM_UUID(), NULL)")
            }
        }
        // Same statements as ADDED_COLUMNS, on a copy of the old nullable column.
        for (statement in ADDED_COLUMNS) {
            driver.execute(null, statement.replace("Elections", "OldElections"), 0)
        }
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT numWinners FROM OldElections").use { rows ->
                    rows.next()
                    assertEquals(1, rows.getInt(1))
                }
                assertThrows<Exception> { statement.execute("INSERT INTO OldElections VALUES (RANDOM_UUID(), NULL)") }
                statement.execute("DROP TABLE OldElections")
            }
        }
    }

    @Test
    fun `Candidates Cascade Deleted`() = runTest {
        //Save Election Admin user account
        val admin = User(name = "Admin")
        electionsDataSource.saveUser(admin)

        //Save Election Model
        val electionId = ElectionId()
        val candidate = ElectionCandidate(
            electionId = electionId,
            name = "",
        )
        val election = Election(
            id = electionId,
            name = "Foo Bar",
            administrators = setOf(admin.id),
            candidates = setOf(candidate),
        )
        electionsDataSource.saveElection(election)

        //Confirm there's only one candidate
        val allCandidates = electionsDataSource.getElectionCandidates(electionId).getOrThrow()
        assertEquals(1, allCandidates.size)
        assertEquals(candidate.id, allCandidates.first().id)
        tearDownElection(electionsDataSource, electionId, admin.id)

        //Confirm the candidate has been deleted along with the election
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getElectionById(electionId).getOrThrow()
            }
        }
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getElectionCandidates(electionId).getOrThrow()
            }
        }
    }

    @Test
    fun `Ballots Cascade Deleted`() = runTest {
        //Save Election Admin user account
        val admin = User(name = "Admin")
        electionsDataSource.saveUser(admin)

        //Save Election Model
        val electionId = ElectionId()
        val candidate = ElectionCandidate(
            electionId = electionId,
            name = "",
        )
        val election = Election(
            id = electionId,
            name = "Foo Bar",
            administrators = setOf(admin.id),
            candidates = setOf(candidate),
        )
        electionsDataSource.saveElection(election)

        //Save Ballots
        val ballot = Ballot(
            rankings = listOf(
              BallotRanking(
                  candidateId = candidate.id,
                  rank = 1,
              ),
            ),
        )
        electionsDataSource.saveRankVoteBallot(electionId, admin.id, ballot)

        //Confirm there's only one candidate
        val allBallots = electionsDataSource.getElectionBallots(electionId).getOrThrow()
        assertEquals(1, allBallots.size)
        assertEquals(ballot.id, allBallots.first().id)
        tearDownElection(electionsDataSource, electionId, admin.id)

        //Confirm the ballot has been deleted along with the election
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getElectionById(electionId).getOrThrow()
            }
        }
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getElectionBallots(electionId).getOrThrow()
            }
        }
    }

    @Test
    fun `Get User's Elections`() = runTest {
        //Save Election Admin user account
        val admin = User(name = "Admin")
        electionsDataSource.saveUser(admin)

        //Save Election Model
        val electionId = ElectionId()
        val candidate = ElectionCandidate(
            electionId = electionId,
            name = "",
        )
        val election = Election(
            id = electionId,
            name = "Foo Bar",
            administrators = setOf(admin.id),
            candidates = setOf(candidate),
        )
        electionsDataSource.saveElection(election)

        //Confirm there's only one candidate
        val usersElections = electionsDataSource.getElectionsForUser(admin.id).getOrThrow()
        assertEquals(1, usersElections.size)
        assertEquals(electionId, usersElections.first().id)
        tearDownElection(electionsDataSource, electionId, admin.id)

        //Confirm the ballot has been deleted along with the election
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getElectionById(electionId).getOrThrow()
            }
        }
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getUser(admin.id).getOrThrow()
            }
        }
    }

    @Test
    fun `Insert User's Ranked Ballot`() = runTest {
        //Save Election Admin user account
        val admin = User(name = "Admin")
        electionsDataSource.saveUser(admin)

        //Save Election Model
        val electionId = ElectionId()
        val candidate = ElectionCandidate(
            electionId = electionId,
            name = "",
        )
        val election = Election(
            id = electionId,
            name = "Foo Bar",
            administrators = setOf(admin.id),
            candidates = setOf(candidate),
        )
        electionsDataSource.saveElection(election)

        //Save Ranked Voter Ballot
        val voter = User(name = "voter")
        val ballot = Ballot(
            rankings = listOf(
                BallotRanking(candidateId = candidate.id, rank = 1)
            )
        )
        electionsDataSource.saveUser(user = voter)
        electionsDataSource.saveRankVoteBallot(electionId, voter.id, ballot)

        //Confirm the elections voters, candidates, and rankings are correct
        val queriedElection = electionsDataSource.getElectionById(electionId).getOrThrow()
        assertEquals(electionId, queriedElection.id)
        assertEquals(1, queriedElection.voters.size)
        assertEquals(voter.id, queriedElection.voters.first())
        assertEquals(1, queriedElection.administrators.size)
        assertEquals(admin.id, queriedElection.administrators.first())
        val queriedBallot = electionsDataSource.getElectionBallots(electionId).getOrThrow().first()
        assertEquals(1, queriedBallot.rankings.size)
        assertEquals(1, queriedBallot.rankings.first().rank)
        tearDownElection(electionsDataSource, electionId, admin.id)
        electionsDataSource.deleteUser(voter.id)

        //Confirm the ranked voter ballot is deleted
        assertThrows<EmptyResultSetException> {
            runBlocking {
                electionsDataSource.getElectionBallots(electionId).getOrThrow()
            }
        }
    }

    @Test
    fun `Rounds can be Inserted & Queried`() = runTest {
        // Define Unique Id
        val legElectionId = ElectionId()
        val redId = CandidateId()
        val natId = CandidateId()
        val grnId = CandidateId()

        //Save Election Admin user account
        val adminId = UserId()
        val admin = User(adminId, "Admin")
        electionsDataSource.saveUser(admin)

        //Save Legislative Election + Candidates
        val election = Election(
            legElectionId,
            name = "Legislative",
            administrators = setOf(admin.id),
            candidates = setOf(
                ElectionCandidate(
                    redId,
                    electionId = legElectionId,
                    name = "Reds",
                ),
                ElectionCandidate(
                    natId,
                    electionId = legElectionId,
                    name = "Nationalists",
                ),
                ElectionCandidate(
                    grnId,
                    electionId = legElectionId,
                    name = "Greens",
                ),
            ),
        )
        electionsDataSource.saveElection(election)

        //Insert Ballots
        Ballot(
            rankings = listOf(
                BallotRanking(candidateId = redId, rank = 1),
                BallotRanking(candidateId = natId, rank = 2),
                BallotRanking(candidateId = grnId, rank = 3),
            )
        ).let {
            val voter = User(name = "one")
            electionsDataSource.saveUser(voter)
            electionsDataSource.saveRankVoteBallot(legElectionId, voter.id, it)
        }

        //Assert state with one vote
        electionsDataSource.closeElection(election.id)
        val electionWinners = countVotes(legElectionId, 1).getOrThrow()
        assertTrue { electionWinners.voteCountingResponse != null }
        countVotes(legElectionId, 1).getOrThrow()
    }

    @Test
    fun `The first tie-break seed stored is kept`() = runTest {
        val admin = User(name = "Admin")
        electionsDataSource.saveUser(admin)
        val electionId = ElectionId()
        electionsDataSource.saveElection(
            Election(
                id = electionId,
                name = "Seeded",
                administrators = setOf(admin.id),
                candidates = setOf(ElectionCandidate(electionId = electionId, name = "A")),
            )
        )

        assertEquals(11L, electionsDataSource.getOrStoreTieBreakSeed(electionId) { 11L }.getOrThrow())
        assertEquals(11L, electionsDataSource.getOrStoreTieBreakSeed(electionId) { 22L }.getOrThrow())
        // A racing writer whose insert hits the primary key still reads back the stored seed.
        database.electionResultsQueries.getTieBreakSeed(electionId.id).executeAsOne().let { assertEquals(11L, it) }
        tearDownElection(electionsDataSource, electionId, admin.id)
        assertEquals(null, database.electionResultsQueries.getTieBreakSeed(electionId.id).executeAsOneOrNull())
    }

    @Test
    fun `Results are stored once per number of seats and deleted with the election`() = runTest {
        val admin = User(name = "Admin")
        electionsDataSource.saveUser(admin)
        val electionId = ElectionId()
        val a = ElectionCandidate(electionId = electionId, name = "A")
        val b = ElectionCandidate(electionId = electionId, name = "B")
        electionsDataSource.saveElection(
            Election(id = electionId, name = "Stored", administrators = setOf(admin.id), candidates = setOf(a, b))
        )
        val oneSeat = VoteCountingResponse(
            winners = listOf(CandidateResult(a, 20_000)),
            exhausted = 0,
            rounds = listOf(
                VoteCountingRound(
                    roundNumber = 1,
                    quota = 15_001,
                    winners = listOf(CandidateResult(a, 20_000)),
                    candidates = listOf(CandidateResult(b, 10_000)),
                    exhausted = 0,
                    action = RoundAction.FinishCounting,
                    tieBreaks = listOf(TieBreak(listOf(a, b), TieBreakMethod.Lot)),
                )
            ),
            tieBreakSeed = 9_007_199_254_740_991,
        )
        val other = oneSeat.copy(winners = listOf(CandidateResult(b, 1)))

        assertEquals(null, electionsDataSource.getElectionResult(electionId, 1).getOrThrow())
        assertEquals(oneSeat, electionsDataSource.saveElectionResult(electionId, 1, oneSeat).getOrThrow())
        // A second save for the same seats loses: everyone keeps seeing the first count.
        assertEquals(oneSeat, electionsDataSource.saveElectionResult(electionId, 1, other).getOrThrow())
        assertEquals(oneSeat, electionsDataSource.getElectionResult(electionId, 1).getOrThrow())
        // Another number of seats is its own row.
        assertEquals(other, electionsDataSource.saveElectionResult(electionId, 2, other).getOrThrow())

        tearDownElection(electionsDataSource, electionId, admin.id)
        assertEquals(null, electionsDataSource.getElectionResult(electionId, 1).getOrThrow())
    }
}

private suspend fun tearDownElection(
    electionsDataSource: ElectionsDataSource,
    electionId: ElectionId,
    adminId: UserId,
) {
    electionsDataSource.deleteElection(electionId)
    electionsDataSource.deleteUser(adminId)
}