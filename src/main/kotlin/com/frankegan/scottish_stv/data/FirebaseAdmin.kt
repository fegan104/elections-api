package com.frankegan.scottish_stv.data

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseToken
import com.google.firebase.auth.UserIdentifier
import com.google.firebase.auth.UserRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.collections.chunked


/**
 * Created by @author frankegan on 3/4/23.
 */
object FirebaseAdmin : AuthenticationDataSource {
    private val serviceAccount: InputStream? = this::class.java.classLoader.getResourceAsStream(
        "firebase-service-account.json"
    )

    private val options: FirebaseOptions = FirebaseOptions.builder()
        .setCredentials(GoogleCredentials.fromStream(serviceAccount))
        .build()

    init {
        FirebaseApp.initializeApp(options)
    }

    private val auth: FirebaseAuth get() = FirebaseAuth.getInstance()

    /**
     * @param idToken – A Firebase ID token string to parse and verify.
     */
    override suspend fun verifyIdToken(idToken: String): FirebaseToken = withContext(Dispatchers.IO) {
        auth.verifyIdToken(idToken)
    }

    /**
     * This method will return a [UserRecord] for every identifier that can be found. If no [UserRecord] is associated
     * with the given identifier then it will be left out of thr result set.
     */
    override suspend fun getUsers(identifiers: List<UserIdentifier>): Set<UserRecord> = withContext(Dispatchers.IO) {
        // firebaseAuth.getUsers cannot accept more than 100 ids at a time
        identifiers.chunked(100).flatMap { chunk ->
            auth.getUsers(chunk).users
        }.toSet()
    }
}