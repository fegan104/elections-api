package com.frankegan.scottish_stv.data

import com.frankegan.scottish_stv.model.ElectionId
import com.frankegan.scottish_stv.model.PushSubscription
import com.frankegan.scottish_stv.model.UserId
import com.frankegan.scottish_stv.push.VapidKeys

class InMemoryPushSubscriptionsDataSource : PushSubscriptionsDataSource {
    /** Subscriptions by election, then endpoint. */
    val byElection = mutableMapOf<ElectionId, MutableMap<String, Pair<UserId, PushSubscription>>>()
    private var keys: VapidKeys? = null

    override suspend fun subscribe(electionId: ElectionId, userId: UserId, subscription: PushSubscription) {
        byElection.getOrPut(electionId) { mutableMapOf() }[subscription.endpoint] = userId to subscription
    }

    override suspend fun unsubscribe(electionId: ElectionId, endpoint: String) {
        byElection[electionId]?.remove(endpoint)
    }

    override suspend fun isSubscribed(electionId: ElectionId, endpoint: String) =
        byElection[electionId]?.containsKey(endpoint) == true

    override suspend fun subscriptions(electionId: ElectionId) =
        byElection[electionId].orEmpty().values.map { it.second }

    override suspend fun deleteSubscriptions(electionId: ElectionId) {
        byElection.remove(electionId)
    }

    override suspend fun getOrCreateVapidKeys(generate: () -> VapidKeys) = keys ?: generate().also { keys = it }
}
