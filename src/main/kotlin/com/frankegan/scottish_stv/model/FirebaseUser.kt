package com.frankegan.scottish_stv.model

/**
 * Created by @author frankegan on 3/4/23.
 */
data class FirebaseUser(val id: FirebaseUserId, val displayName: String = "")

/**
 * Someone using Firebase's anonymous sign-in: no name, email or password, just an id kept in their
 * browser. It's a separate type from [FirebaseUser] so that routes refuse them unless they ask for
 * this type: anyone can get an anonymous id, and it should only be good for voting.
 */
data class AnonymousFirebaseUser(val id: FirebaseUserId)

@JvmInline
value class FirebaseUserId(val id: String)