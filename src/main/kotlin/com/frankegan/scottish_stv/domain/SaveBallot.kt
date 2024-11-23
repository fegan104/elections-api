package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.Ballot
import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.UserId

/**
 * Created by @author frankegan on 11/23/24.
 */
class SaveBallotUseCase(private val electionsDataSource: ElectionsDataSource) {

    suspend operator fun invoke(
        electionId: ElectionId,
        userId: UserId,
        ballot: Ballot,
    ): Result<Ballot> {
        return runCatching {
            electionsDataSource.saveRankVoteBallot(
                electionId,
                userId,
                ballot
            )
        }.map { ballot }
    }
}