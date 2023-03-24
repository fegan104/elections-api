package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.*
import java.util.UUID

/**
 * Created by @author frankegan on 8/6/22.
 */
object MockElectionsDataSource : ElectionsDataSource {

    val abc = ElectionId(UUID.fromString("275e9e8e-baf2-437b-802b-43bf1c094727"))
    val book_club_responses = ElectionId(UUID.fromString("99c38562-6f5b-46cf-aff9-9e826ce8634a"))
    val elections = ElectionId(UUID.fromString("2eb1d85a-743f-4a11-91b5-b97c18c73f11"))
    val seven_way = ElectionId(UUID.fromString("6da2be39-5cdd-43c3-96d8-a92e2250c5e8"))
    val tie = ElectionId(UUID.fromString("d628bbdb-cc3c-4a02-bc38-4ca0edf89561"))

    private val idsToFilenames = mapOf(
        abc to "abc.csv",
        book_club_responses to "book_club_responses.csv",
        elections to "elections.csv",
        seven_way to "seven_way.csv",
        tie to "tie.csv",
    )

    override suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>> {
        fun valid(ballot: List<String>, numCandidates: Int): Boolean {
            val prefs = ballot.mapNotNull { it.toIntOrNull() }
            if (prefs.isEmpty() || prefs.size > numCandidates) {
                return false
            }

            return prefs.sorted() == (1..prefs.size).toList()
        }

        val candidateNames = getElectionCandidates(electionId).getOrElse { emptyList() }
        return runCatching {
            object {}::class.java.classLoader
                .getResource(idsToFilenames[electionId])
                ?.openStream()
                ?.bufferedReader()
                ?.useLines { csvData ->
                    buildList {
                        for ((index, row) in csvData.withIndex()) {
                            if (index == 0) {
                                continue
                            }
                            val ballot = row.split(",").map { it.replace("\\D".toRegex(), "").trim() }
                            if (valid(ballot, candidateNames.size)) {
                                val ballotId = BallotId(UUID.randomUUID())
                                add(
                                    Ballot(
                                        id = ballotId,
                                        rankings = ballot.mapNotNull { it.toIntOrNull() }.map { ranking ->
                                            BallotRanking(
                                                id = BallotRankingId(),
                                                ballotId = ballotId,
                                                candidateId = candidateNames[ballot.indexOf(ranking.toString())].id,
                                                rank = ranking
                                            )
                                        }.sortedBy { it.rank },
                                        resultReceiptId = null
                                    )
                                )
                            } else {
                                println("❌ $ballot")
                            }
                        }
                    }
                }!!
        }
    }

    override suspend fun getElectionsForUser(userId: UserId): Result<List<Election>> {
        return runCatching {
            idsToFilenames.keys.map { electionId ->
                getElectionById(electionId).getOrThrow()
            }
        }
    }

    override suspend fun getElectionById(electionId: ElectionId): Result<Election> {
        return runCatching {
            Election(
                id = electionId,
                name = idsToFilenames[electionId]!!,
                administrators = emptySet(),
                candidates = getElectionCandidates(electionId).onFailure {
                    println(it.message)
                }.getOrThrow().toSet(),
            )
        }
    }

    override suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>> {
        return runCatching {
            object {}::class.java.classLoader
                .getResource(idsToFilenames.entries.first { (k, _) -> k == electionId }.value)
                ?.openStream()
                ?.bufferedReader()
                ?.useLines { csvData ->
                    csvData.first().split(",").map {
                        val uuid = UUID.fromString(it.trim())
                        ElectionCandidate(
                            id = CandidateId(uuid),
                            electionId,
                            name = it.trim(),
                        )
                    }
                }!!
        }
    }

    override suspend fun mostRecentReceipt(electionId: ElectionId): Result<ResultReceipt> {
        TODO("Not yet implemented")
    }

    override suspend fun allResultsMatch(electionId: ElectionId): Boolean {
        TODO("Not yet implemented")
    }

    override suspend fun saveElection(election: Election) {
        TODO("Not yet implemented")
    }

    override suspend fun saveBallot(electionId: ElectionId, ballot: Ballot) {
        TODO("Not yet implemented")
    }

    override suspend fun saveUser(user: User) {
        TODO("Not yet implemented")
    }

    override suspend fun getUser(userId: UserId): Result<User> {
        return runCatching {
            User(userId, "")
        }
    }

    override suspend fun deleteUser(userId: UserId) {
        TODO("Not yet implemented")
    }

    override suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot) {
        TODO("Not yet implemented")
    }

    override suspend fun deleteElection(electionId: ElectionId) {
        TODO("Not yet implemented")
    }

    override suspend fun updateReceipt(electionId: ElectionId, receipt: ResultReceipt) {
        TODO("Not yet implemented")
    }

    override suspend fun saveUser(user: FirebaseUser) {
        TODO("Not yet implemented")
    }

    override suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User> {
        TODO("Not yet implemented")
    }

    override suspend fun <T> transactionallyUpdateReceipt(
        electionId: ElectionId,
        block: (List<ElectionCandidate>, List<Ballot>) -> T
    ): T {
        return block(
            getElectionCandidates(electionId).getOrElse { emptyList() },
            getElectionBallots(electionId).getOrElse { emptyList() },
        )
    }
}