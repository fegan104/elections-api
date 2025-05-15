package com.frankegan.scottish_stv.model

import io.ktor.server.auth.*

/**
 * Created by @author frankegan on 3/4/23.
 */
data class FirebaseUser(val id: FirebaseUserId, val displayName: String = ""): Principal

data class FirebaseIdWithUserId(val firebaseUserId: FirebaseUserId, val userid: UserId)

@JvmInline
value class FirebaseUserId(val id: String)