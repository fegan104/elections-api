package com.frankegan.scottish_stv.data

import com.google.firebase.auth.FirebaseToken
import com.google.firebase.auth.UserIdentifier
import com.google.firebase.auth.UserRecord

/**
 * Created by @author frankegan on 5/15/25.
 */
interface AuthenticationDataSource {

    /**
     * @param idToken – A Firebase ID token string to parse and verify.
     */
    suspend fun verifyIdToken(idToken: String): FirebaseToken

    suspend fun getUsers(identifiers: List<UserIdentifier>): Set<UserRecord>
}