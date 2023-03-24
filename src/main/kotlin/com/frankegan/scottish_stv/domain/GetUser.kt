package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.frankegan.scottish_stv.model.User

/**
 * Created by @author frankegan on 3/22/23.
 */
class GetUser(private val electionsDataSource: ElectionsDataSource) {

    suspend operator fun invoke(firebaseUserId: FirebaseUserId): Result<User> {
        return electionsDataSource.getUser(firebaseUserId)
    }
}