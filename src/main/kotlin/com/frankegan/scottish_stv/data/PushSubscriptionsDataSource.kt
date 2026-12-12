package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.PushSubscription
import com.frankegan.scottish_stv.model.UserId
import com.frankegan.scottish_stv.push.VapidKeys
import com.frankegan.scottish_stv.sqldelight.Database
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.SQLException

/** Browsers waiting to hear that an election's results are in, and the server's Web Push keys. */
interface PushSubscriptionsDataSource {
    /** Saves [subscription] for [electionId], replacing any earlier one from the same browser. */
    suspend fun subscribe(electionId: ElectionId, userId: UserId, subscription: PushSubscription)

    suspend fun unsubscribe(electionId: ElectionId, endpoint: String)

    suspend fun isSubscribed(electionId: ElectionId, endpoint: String): Boolean

    suspend fun subscriptions(electionId: ElectionId): List<PushSubscription>

    suspend fun deleteSubscriptions(electionId: ElectionId)

    /**
     * The server's VAPID keys, generating and storing them the first time. Once stored they never
     * change, even if two instances race to store a pair: both end up using the winner's.
     */
    suspend fun getOrCreateVapidKeys(generate: () -> VapidKeys = VapidKeys::generate): VapidKeys
}

class SqlDelightPushSubscriptionsDataSource(private val database: Database) : PushSubscriptionsDataSource {
    private val queries get() = database.pushNotificationsQueries

    override suspend fun subscribe(electionId: ElectionId, userId: UserId, subscription: PushSubscription) = io {
        database.transaction {
            queries.deleteSubscription(electionId.id, subscription.endpoint)
            queries.insertSubscription(
                electionId = electionId.id,
                endpoint = subscription.endpoint,
                p256dh = subscription.keys.p256dh,
                auth = subscription.keys.auth,
                userId = userId.id,
            )
        }
    }

    override suspend fun unsubscribe(electionId: ElectionId, endpoint: String) = io {
        queries.deleteSubscription(electionId.id, endpoint)
        Unit
    }

    override suspend fun isSubscribed(electionId: ElectionId, endpoint: String) = io {
        queries.isSubscribed(electionId.id, endpoint).executeAsOne() > 0
    }

    override suspend fun subscriptions(electionId: ElectionId) = io {
        queries.getSubscriptions(electionId.id) { endpoint, p256dh, auth ->
            PushSubscription(endpoint, PushSubscription.Keys(p256dh = p256dh, auth = auth))
        }.executeAsList()
    }

    override suspend fun deleteSubscriptions(electionId: ElectionId) = io {
        queries.deleteSubscriptionsForElection(electionId.id)
        Unit
    }

    override suspend fun getOrCreateVapidKeys(generate: () -> VapidKeys): VapidKeys = io {
        val stored = queries.getServerKeys(VAPID_KEY_NAME).executeAsOneOrNull() ?: run {
            val keys = generate()
            try {
                queries.insertServerKeys(VAPID_KEY_NAME, keys.publicKeyBase64Url, keys.privateKeyBase64Url)
            } catch (e: Exception) {
                // Another instance stored its pair first; use that one.
                val duplicate = generateSequence<Throwable>(e) { it.cause }.any { (it as? SQLException)?.sqlState == "23505" }
                if (!duplicate) throw e
            }
            queries.getServerKeys(VAPID_KEY_NAME).executeAsOne()
        }
        VapidKeys.fromBase64Url(stored.publicKey, stored.privateKey)
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private companion object {
        const val VAPID_KEY_NAME = "vapid"
    }
}
