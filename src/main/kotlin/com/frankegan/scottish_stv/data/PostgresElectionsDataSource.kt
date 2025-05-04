package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.*
import java.util.UUID

/**
 * Created by @author frankegan on 8/5/22.
 */
class PostgresElectionsDataSource(private val database: PostgresDatabase) : ElectionsDataSource {

    override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
        return database.createQuery(
            """
            SELECT 
                Ballots.id, 
                BallotRankings.id, 
                BallotRankings.candidateId, 
                ranking
            FROM Ballots
              JOIN BallotRankings ON Ballots.id = BallotRankings.ballotId
              INNER JOIN Candidates ON BallotRankings.candidateId = Candidates.id
            WHERE Ballots.electionId = ?
            """,
            electionId.id,
        ) { results ->
            results
                .buildResultList { parseToBallot() }
                .groupBy { ballot -> ballot.id }
                .values.fold(emptyList()) { acc, ballotGroup ->
                    acc + ballotGroup.reduce { sink, ballot ->
                        sink.copy(rankings = sink.rankings + ballot.rankings)
                    }
                }
        }
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> {
        return database.createQuery(
            """
            SELECT 
                Administrators.electionId, 
                Elections.name, 
                Elections.isOpen, 
                Administrators.id,
                Voters.userId,
                Candidates.id,
                Candidates.electionId,
                Candidates.name
            FROM Administrators
              JOIN Elections ON Elections.id = Administrators.electionId
              JOIN Candidates ON Candidates.electionId = Administrators.electionId
              LEFT JOIN Voters ON Voters.electionId = Administrators.electionId
            WHERE Administrators.userId = ?
            """,
            userId.id
        ) { results ->
            results
                .buildResultList { parseToElection() }
                .groupBy { ballot -> ballot.id }
                .values.reduceByElection()
        }
    }

    override suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>> {
        return database.createQuery(
            """
            SELECT id, electionId, name FROM Candidates WHERE electionId = ?
            """,
            electionId
        ) { results ->
            results.buildResultList {
                parseToCandidate()
            }
        }
    }

    override suspend fun getElectionById(electionId: ElectionId): Result<Election> {
        return database.createQuery(
            """
            SELECT 
                Elections.id, 
                Elections.name,
                Elections.isOpen,
                Administrators.userId,
                Voters.userId,
                Candidates.id,
                Candidates.electionId,
                Candidates.name
            FROM Elections
              JOIN Administrators ON Administrators.electionId = Elections.id
              JOIN Candidates ON Candidates.electionId = Elections.id
              LEFT JOIN Voters ON Voters.electionId = Elections.id
            WHERE Elections.id = ?
            """,
            electionId.id
        ) { results ->
            results
                .buildResultList { parseToElection() }
                .groupBy { election -> election.id }
                .values.reduceByElection()
                .firstOrNull() ?: error("No election found for id: $electionId")
        }
    }

    override suspend fun saveElection(election: Election) {
        database.withTransaction {
            executeQuery(
                """
                INSERT INTO Elections (id, name, isOpen) VALUES (?, ?, ?)
                """,
                election.id,
                election.name,
                election.isOpen,
            )

            for (candidate in election.candidates) {
                executeQuery(
                    """
                    INSERT INTO Candidates (id, name, electionId) VALUES (?, ?, ?)
                    """,
                    candidate.id,
                    candidate.name,
                    election.id
                )
            }

            for (uid in election.administrators) {
                executeQuery(
                    """
                    INSERT INTO Administrators (id, userId, electionId) VALUES (?, ?, ?)
                    """,
                    UUID.randomUUID(),
                    uid,
                    election.id
                )
            }
        }
    }

    override suspend fun closeElection(electionId: ElectionId) {
        database.withTransaction {
            executeQuery(
                "UPDATE Elections SET isOpen = false WHERE id = ?",
                electionId,
            )
        }
    }

//    override suspend fun saveBallot(electionId: ElectionId, ballot: Ballot) {
//        database.withTransaction {
//            executeQuery(
//                """
//                INSERT INTO Ballots (id, electionId) VALUES (?, ?)
//                """,
//                ballot.id,
//                electionId,
//            )
//
//            for (ranking in ballot.rankings) {
//                executeQuery(
//                    """
//                    INSERT INTO BallotRankings (id, ballotId, candidateId, ranking) VALUES (?, ?, ?, ?)
//                    """,
//                    ranking.id,
//                    ballot.id,
//                    ranking.candidateId,
//                    ranking.rank,
//                )
//            }
//        }
//    }

    override suspend fun saveUser(user: User) {
        database.executeQuery(
            """
            INSERT INTO Users (id, name) VALUES (?, ?)
            """,
            user.id,
            user.name,
        )
    }

    override suspend fun saveUser(user: FirebaseUser) {
        val newUser = User(name = user.displayName)
        saveUser(newUser)
        database.executeQuery(
            """
            INSERT INTO FirebaseUsers (firebaseId, userId) VALUES (?, ?)
            """,
            user.id,
            newUser.id,
        )
    }

    override suspend fun getUser(userId: UserId): Result<User> {
        return database.createQuery(
            """
            SELECT Users.id, Users.name
            FROM Users
            WHERE Users.id = ?
            """,
            userId,
        ) { results ->
            results.buildSingleResult {
                parseToUser()
            }
        }
    }

    override suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User> {
        return database.createQuery(
            """
            SELECT Users.id, Users.name
            FROM FirebaseUsers
                JOIN Users ON Users.id = FirebaseUsers.userId
            WHERE firebaseId = ?
            """,
            firebaseUserId,
        ) { results ->
            results.buildSingleResult {
                parseToUser()
            }
        }
    }

    override suspend fun deleteUser(userId: UserId) {
        database.executeQuery(
            """
            DELETE FROM Users WHERE id = ?
            """,
            userId,
        )
    }

    override suspend fun deleteElection(electionId: ElectionId) {
        database.executeQuery(
            """
            DELETE FROM Elections WHERE id = ?
            """,
            electionId,
        )
    }

    override suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot) {
        database.withTransaction {
            val electionIsClosed = getElectionById(electionId).map { !it.isOpen }.getOrThrow()
            if (electionIsClosed) {
                error("You cannot vote in a closed election.")
            }
            //Insert ballot
            executeQuery(
                """
                INSERT INTO Ballots (id, electionId) VALUES (?, ?)
                """,
                ballot.id,
                electionId,
            )
            //Insert candidate ranking for ballot
            for (ranking in ballot.rankings) {
                executeQuery(
                    """
                    INSERT INTO BallotRankings (id, ballotId, candidateId, ranking) VALUES (?, ?, ?, ?)
                    """,
                    UUID.randomUUID(),
                    ballot.id,
                    ranking.candidateId,
                    ranking.rank,
                )
            }
            //Insert voter's userId so we know if they voted
            executeQuery(
                """
                INSERT INTO Voters (id, userId, electionId) VALUES (?, ?, ?)
                """,
                UUID.randomUUID(),
                voterId,
                electionId,
            )
        }
    }

    override suspend fun getVoters(electionId: ElectionId): Result<List<User>> {
        return database.withTransaction {
            createQuery(
                """
                SELECT
                    Users.id,
                    Users.name
                FROM Voters 
                    JOIN Users ON Voters.userId = Users.id
                WHERE electionId = ?
                """,
                electionId
            ) { results ->
                results.buildResultList { parseToUser() }
            }
        }
    }

    override suspend fun saveVoteCountingRounds(electionId: ElectionId, rounds: List<VoteCountingRound>) {
        return database.withTransaction {
            for (round in rounds) {
                saveVoteCountingRound(electionId, round)
            }
        }
    }

    private suspend fun saveVoteCountingRound(electionId: ElectionId, round: VoteCountingRound) {
        return database.withTransaction {
            executeQuery(
                """
                INSERT INTO 
                VoteCountingRounds (electionId, roundNumber, quota, action, exhaustedVotes)
                VALUES (?, ?, ?, ?::vote_count_action, ?);
                """,
                electionId,
                round.roundNumber,
                round.quota,
                round.action.name,
                round.exhausted,
            )
            for (candidate in round.winners) {
                executeQuery(
                    """
                    INSERT INTO 
                    CandidateResults (electionId, roundNumber, candidateId, votes, isWinner)
                    VALUES (?, ?, ?, ?, ?);
                    """,
                    electionId,
                    round.roundNumber,
                    candidate.candidate.id,
                    candidate.votes,
                    true,
                )
            }
            for (candidate in round.candidates) {
                executeQuery(
                    """
                    INSERT INTO 
                    CandidateResults (electionId, roundNumber, candidateId, votes, isWinner)
                    VALUES (?, ?, ?, ?, ?);
                    """,
                    electionId,
                    round.roundNumber,
                    candidate.candidate.id,
                    candidate.votes,
                    false,
                )
            }
        }
    }

    override suspend fun getVoteCountingRounds(electionId: ElectionId): Result<List<VoteCountingRound>> {
        return database.createQuery(
            """
            SELECT 
                voteCountingRounds.roundNumber AS vcr_roundNumber,
                voteCountingRounds.quota AS vcr_quota,
                voteCountingRounds.action AS vcr_action,
                voteCountingRounds.exhaustedVotes AS vcr_exhaustedVotes,                
                candidateResults.roundNumber AS cr_roundNumber,
                candidateResults.votes AS cr_votes,
                candidateResults.isWinner AS cr_isWinner,
                candidateResults.candidateId AS cr_candidateId,
                candidates.id AS c_id,
                candidates.name AS c_name,
                candidates.electionId AS c_electionId
            FROM voteCountingRounds
            LEFT JOIN candidateResults 
                ON candidateResults.electionId = voteCountingRounds.electionId 
                AND candidateResults.roundNumber = voteCountingRounds.roundNumber
            LEFT JOIN candidates ON candidates.id = candidateResults.candidateId
            WHERE voteCountingRounds.electionId = ?
            ORDER BY voteCountingRounds.roundNumber, cr_votes DESC;
            """,
            electionId,
        ) { results ->
            results
                .buildResultList { parseToVoteCountingRound() }
                .groupBy { it.roundNumber }
                .values.reduceByCandidates()
        }
    }
}

fun Collection<List<VoteCountingRound>>.reduceByCandidates(): List<VoteCountingRound> {
    return this.fold(emptyList()) { acc, roundGroup ->
        acc + roundGroup.reduce { sink, round ->
            sink.copy(
                candidates = sink.candidates + round.candidates,
                winners = sink.winners + round.winners,
            )
        }
    }
}