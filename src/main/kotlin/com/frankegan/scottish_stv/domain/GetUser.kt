package com.frankegan.scottish_stv.domain

import com.frankegan.scottish_stv.data.ElectionsDataSource
import com.frankegan.scottish_stv.data.EmptyResultSetException
import com.frankegan.scottish_stv.model.AnonymousFirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.User

/**
 * Finds the app user for a signed-in Firebase user, registering them on their first request.
 *
 * Accounts made with "Sign in with Google" never go through the sign-up form, so nothing calls
 * users/create for them. Registering on first use means every signed-in Firebase user can vote and
 * create elections, whichever way they signed in.
 */
class GetUser(private val electionsDataSource: ElectionsDataSource) {

    suspend operator fun invoke(firebaseUser: FirebaseUser): Result<User> {
        val existing = electionsDataSource.getUser(firebaseUser.id)
        if (existing.exceptionOrNull() !is EmptyResultSetException) return existing
        // Two first requests can race to register the same user. The loser's insert fails on the
        // primary key, and both then read the one row that was saved.
        runCatching { electionsDataSource.saveUser(firebaseUser) }
        return electionsDataSource.getUser(firebaseUser.id)
    }

    /** The app user for an anonymous voter. They're registered like anyone else, with an empty name. */
    suspend operator fun invoke(anonymousUser: AnonymousFirebaseUser): Result<User> =
        invoke(FirebaseUser(anonymousUser.id))
}
