package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.*

/**
 * Created by @author frankegan on 8/4/22.
 */
interface ElectionsDataSource {

    suspend fun getElectionBallots(electionId: ElectionId): Result<List<Ballot>>

    suspend fun getElectionsForUser(userId: UserId): Result<List<Election>>

    suspend fun getElectionById(electionId: ElectionId): Result<Election>

    suspend fun getElectionCandidates(electionId: ElectionId): Result<List<ElectionCandidate>>

    suspend fun mostRecentReceipt(electionId: ElectionId): Result<ResultReceipt>

    suspend fun allResultsMatch(electionId: ElectionId): Boolean

    suspend fun saveElection(election: Election)

    suspend fun saveBallot(electionId: ElectionId, ballot: Ballot)

    suspend fun saveUser(user: User)

    suspend fun saveUser(user: FirebaseUser)

    suspend fun getUser(userId: UserId): Result<User>

    suspend fun getUser(firebaseUserId: FirebaseUserId): Result<User>

    suspend fun deleteUser(userId: UserId)

    suspend fun deleteElection(electionId: ElectionId)

    suspend fun updateReceipt(electionId: ElectionId, receipt: ResultReceipt)

    suspend fun saveRankVoteBallot(electionId: ElectionId, voterId: UserId, ballot: Ballot)

    suspend fun <T> transactionallyUpdateReceipt(electionId: ElectionId, block: (List<ElectionCandidate>, List<Ballot>) -> T): T
}
