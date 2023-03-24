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
            SELECT Ballots.id, BallotRankings.id, BallotRankings.candidateId, ranking, resultReceiptId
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

    override suspend fun mostRecentReceipt(electionId: ElectionId): Result<ResultReceipt> {
        return database.createQuery(
            """
            SELECT id, timestamp
            FROM ResultReceipts
            WHERE electionId = ?
            ORDER BY timestamp DESC
            LIMIT 1
            """,
            electionId
        ) { result ->
            result.buildSingleResult {
                parseToResultReceipt()
            }
        }
    }

    override suspend fun allResultsMatch(electionId: ElectionId): Boolean {
        return database.withTransaction {
            val numReceiptGroups: Int = database.createQuery(
                """
                SELECT Count(*) 
                FROM (
                    SELECT COUNT(*) 
                    FROM Ballots
                    WHERE electionId = ?
                    GROUP BY resultReceiptId
                ) as Groups
                """,
                electionId
            ) { result ->
                result.buildSingleResult {
                    this.getInt(1)
                }
            }.getOrThrow()

            numReceiptGroups == 1
        }
    }

    override suspend fun saveElection(election: Election) {
        database.withTransaction {
            executeQuery(
                """
                INSERT INTO Elections (id, name) VALUES (?, ?)
                """,
                election.id,
                election.name,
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

    override suspend fun saveBallot(electionId: ElectionId, ballot: Ballot) {
        database.withTransaction {
            executeQuery(
                """
                INSERT INTO Ballots (id, electionId, resultReceiptId) VALUES (?, ?, ?)
                """,
                ballot.id,
                electionId,
                ballot.resultReceiptId,
            )

            for (ranking in ballot.rankings) {
                executeQuery(
                    """
                    INSERT INTO BallotRankings (id, ballotId, candidateId, ranking) VALUES (?, ?, ?, ?)
                    """,
                    ranking.id,
                    ballot.id,
                    ranking.candidateId,
                    ranking.rank,
                )
            }
        }
    }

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

    override suspend fun updateReceipt(electionId: ElectionId, receipt: ResultReceipt) {
        database.withTransaction {
            database.executeQuery(
                """
                INSERT INTO ResultReceipts (id, timestamp, electionId) VALUES (?, ?, ?)
                """,
                receipt.id,
                receipt.timestamp,
                electionId
            )
            database.executeQuery(
                """
                UPDATE Ballots SET resultReceiptId = ? WHERE electionId = ?
                """,
                receipt.id,
                electionId,
            )
        }
    }

    override suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot) {
        database.withTransaction {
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

    /**
     * Begins a SQL transaction that composes all the candidates and ballots
     * for an election then executes the given block and finally inserts a new
     * result receipt and updates the ballots with the new result receipt.
     */
    override suspend fun <T> transactionallyUpdateReceipt(
        electionId: ElectionId,
        block: (List<ElectionCandidate>, List<Ballot>) -> T
    ): T {
        return database.withTransaction {
            val candidates = getElectionCandidates(electionId).getOrElse { emptyList() }
            val ballots = getElectionBallots(electionId).getOrElse { emptyList() }

            val result = block(candidates, ballots)

            val newReceipt = ResultReceipt()
            updateReceipt(electionId, newReceipt)

            result
        }
    }
}