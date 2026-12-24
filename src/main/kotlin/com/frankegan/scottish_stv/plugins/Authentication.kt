package com.frankegan.scottish_stv.plugins

import com.frankegan.scottish_stv.data.AuthenticationDataSource
import com.frankegan.scottish_stv.model.AnonymousFirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUser
import com.frankegan.scottish_stv.model.FirebaseUserId
import com.google.firebase.auth.FirebaseToken
import io.ktor.http.auth.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.request.*
import io.ktor.server.response.*

/**
 * Created by @author frankegan on 3/4/23.
 */
fun Application.configureFirebaseAuth(authDataSource: AuthenticationDataSource) {
    install(Authentication) {
        firebase(authDataSource) {
            validate { firebaseToken ->
                val firebaseUserId = FirebaseUserId(firebaseToken.uid)
                if (isAnonymousSignIn(firebaseToken.claims)) {
                    AnonymousFirebaseUser(firebaseUserId)
                } else {
                    FirebaseUser(firebaseUserId, firebaseToken.name.orEmpty())
                }
            }
        }
    }
}

/** Whether a verified ID token's claims say it came from Firebase's anonymous sign-in. */
internal fun isAnonymousSignIn(claims: Map<String, Any?>): Boolean =
    (claims["firebase"] as? Map<*, *>)?.get("sign_in_provider") == "anonymous"

/** Returns the caller's principal: a [FirebaseUser], an [AnonymousFirebaseUser], or null to refuse them. */
typealias VerifiedAuthProducer = suspend ApplicationCall.(FirebaseToken) -> Any?

//////////////FirebaseConfig//////////////
class FirebaseConfig(name: String?) : AuthenticationProvider.Config(name) {
    internal var authHeader: (ApplicationCall) -> HttpAuthHeader? =
        { call -> call.request.parseAuthorizationHeaderOrNull() }

    var firebaseAuthenticationFunction: VerifiedAuthProducer = {
        throw FirebaseImplementationError()
    }

    fun validate(validate: VerifiedAuthProducer) {
        firebaseAuthenticationFunction = validate
    }
}

fun ApplicationRequest.parseAuthorizationHeaderOrNull(): HttpAuthHeader? = try {
    parseAuthorizationHeader()
} catch (ex: IllegalArgumentException) {
    println("failed to parse token")
    ex.printStackTrace()
    null
}

class FirebaseImplementationError : Error(
    "Firebase auth validate function is not specified, use firebase { validate { ... } } to fix this"
)


///////////FirebaseAuthProvider//////////
class FirebaseAuthProvider(
    private val authDataSource: AuthenticationDataSource,
    config: FirebaseConfig,
) : AuthenticationProvider(config) {
    val authHeader: (ApplicationCall) -> HttpAuthHeader? = config.authHeader
    private val authFunction: VerifiedAuthProducer = config.firebaseAuthenticationFunction

    override suspend fun onAuthenticate(context: AuthenticationContext) {
        val token = authHeader(context.call)

        if (token == null) {
            context.challenge(
                FirebaseJWTAuthKey,
                AuthenticationFailedCause.InvalidCredentials
            ) { challengeFunc, call ->
                challengeFunc.complete()
                call.respond(UnauthorizedResponse(HttpAuthHeader.bearerAuthChallenge(realm = FIREBASE_AUTH)))
            }
            return
        }

        try {
            val principal = verifyFirebaseIdToken(authDataSource, context.call, token, authFunction)

            if (principal != null) {
                context.principal(principal)
            }
        } catch (cause: Throwable) {
            val message = cause.message ?: cause.javaClass.simpleName
            context.error(FirebaseJWTAuthKey, AuthenticationFailedCause.Error(message))
        }
    }
}

suspend fun verifyFirebaseIdToken(
    authDataSource: AuthenticationDataSource,
    call: ApplicationCall,
    authHeader: HttpAuthHeader,
    tokenData: VerifiedAuthProducer,
): Any? {
    val token: FirebaseToken = try {
        if (authHeader.authScheme == "Bearer" && authHeader is HttpAuthHeader.Single) {
            authDataSource.verifyIdToken(authHeader.blob)
        } else {
            null
        }
    } catch (ex: Exception) {
        ex.printStackTrace()
        return null
    } ?: return null
    return tokenData(call, token)
}

fun HttpAuthHeader.Companion.bearerAuthChallenge(realm: String): HttpAuthHeader =
    HttpAuthHeader.Parameterized("Bearer", mapOf(HttpAuthHeader.Parameters.Realm to realm))

const val FIREBASE_AUTH = "FIREBASE_AUTH"
const val FirebaseJWTAuthKey: String = "FirebaseAuth"


////////////////////AuthenticationConfig///////////////
fun AuthenticationConfig.firebase(
    authDataSource: AuthenticationDataSource,
    name: String? = FIREBASE_AUTH,
    configure: FirebaseConfig.() -> Unit
) {
    val provider = FirebaseAuthProvider(authDataSource, FirebaseConfig(name).apply(configure))
    register(provider)
}