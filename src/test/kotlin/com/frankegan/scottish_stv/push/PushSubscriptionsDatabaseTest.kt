package com.frankegan.scottish_stv.push

import app.cash.sqldelight.driver.jdbc.asJdbcDriver
import com.frankegan.scottish_stv.data.SqlDelightElectionsDataSource
import com.frankegan.scottish_stv.data.SqlDelightPushSubscriptionsDataSource
import com.frankegan.scottish_stv.model.*
import com.frankegan.scottish_stv.plugins.addMissingColumns
import com.frankegan.scottish_stv.sqldelight.Database
import kotlinx.coroutines.test.runTest
import org.h2.jdbcx.JdbcDataSource
import kotlin.test.*

/** The push tables and queries, on in-memory H2 like PostgresDatabaseTest. */
class PushSubscriptionsDatabaseTest {
    private val driver = JdbcDataSource().apply {
        setURL("jdbc:h2:mem:push-${System.nanoTime()};DB_CLOSE_DELAY=-1")
        user = "root"
        password = ""
    }.asJdbcDriver().also { driver ->
        driver.execute(null, "CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP;", 0)
        Database.Schema.create(driver)
        addMissingColumns(driver)
    }
    private val database = Database(driver)
    private val elections = SqlDelightElectionsDataSource(database)
    private val push = SqlDelightPushSubscriptionsDataSource(database)

    private suspend fun newElection(): Pair<ElectionId, UserId> {
        val admin = User(name = "Admin")
        elections.saveUser(admin)
        val election = Election(
            name = "Lunch",
            administrators = setOf(admin.id),
            candidates = setOf(ElectionCandidate(electionId = ElectionId(), name = "Tacos")),
        ).let { it.copy(candidates = it.candidates.map { c -> c.copy(electionId = it.id) }.toSet()) }
        elections.saveElection(election)
        return election.id to admin.id
    }

    private val subscription = WebPushCryptoTest.subscription("https://fcm.googleapis.com/fcm/send/abc")

    @Test
    fun `stores, finds and deletes subscriptions`() = runTest {
        val (electionId, userId) = newElection()
        assertFalse(push.isSubscribed(electionId, subscription.endpoint))
        push.subscribe(electionId, userId, subscription)
        // Subscribing again from the same browser (e.g. with refreshed keys) replaces the old row.
        val refreshed = subscription.copy(keys = subscription.keys.copy(auth = "AAAAAAAAAAAAAAAAAAAAAA"))
        push.subscribe(electionId, userId, refreshed)
        assertTrue(push.isSubscribed(electionId, subscription.endpoint))
        assertEquals(listOf(refreshed), push.subscriptions(electionId))

        push.unsubscribe(electionId, subscription.endpoint)
        assertEquals(emptyList(), push.subscriptions(electionId))

        push.subscribe(electionId, userId, subscription)
        push.deleteSubscriptions(electionId)
        assertFalse(push.isSubscribed(electionId, subscription.endpoint))
    }

    @Test
    fun `VAPID keys are generated once and then reused`() = runTest {
        val first = push.getOrCreateVapidKeys()
        val second = push.getOrCreateVapidKeys { error("should not generate again") }
        assertEquals(first.publicKeyBase64Url, second.publicKeyBase64Url)
        assertEquals(first.privateKeyBase64Url, second.privateKeyBase64Url)
    }

    @Test
    fun `only the first close of an election reports closing it`() = runTest {
        val (electionId, _) = newElection()
        assertTrue(elections.closeElection(electionId))
        assertFalse(elections.closeElection(electionId))
        assertFalse(elections.getElectionById(electionId).getOrThrow().isOpen)
    }
}
