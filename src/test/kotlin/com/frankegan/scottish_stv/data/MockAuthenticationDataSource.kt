package com.frankegan.scottish_stv.data

import com.google.firebase.auth.FirebaseToken
import com.google.firebase.auth.UserIdentifier
import com.google.firebase.auth.UserRecord

object MockAuthenticationDataSource : AuthenticationDataSource {
    override suspend fun verifyIdToken(idToken: String): FirebaseToken {
        TODO("Not yet implemented")
    }

    override suspend fun getUsers(identifiers: List<UserIdentifier>): Set<UserRecord> {
        return emptySet()
    }
}
