package com.frankegan.scottish_stv.model

/**
 * Created by @author frankegan on 3/4/23.
 */
data class FirebaseUser(val id: FirebaseUserId, val displayName: String = "")

@JvmInline
value class FirebaseUserId(val id: String)