package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.User

/**
 * Created by @author frankegan on 3/22/23.
 */
class CreateUser(private val electionsDataSource: ElectionsDataSource) {

    suspend operator fun invoke(firebaseUser: FirebaseUser): Result<User> = runCatching {
        val userAlreadyExists = electionsDataSource.getUser(firebaseUser.id).isSuccess
        if (userAlreadyExists) {
            error("User already exists")
        }
        electionsDataSource.saveUser(firebaseUser)
        return electionsDataSource.getUser(firebaseUser.id)
    }
}