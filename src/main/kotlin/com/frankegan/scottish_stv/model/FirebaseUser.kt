package com.frankegan.scottish_stv.model

import io.ktor.server.auth.*

/**
 * Created by @author frankegan on 3/4/23.
 */
data class FirebaseUser(val userId: String = "", val displayName: String = "") : Principal
