package com.zamotkin.extrahealthgarmin.devices.presence

import android.content.Context
import android.content.Intent
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Pins [PresenceWatchRearm] and [PresenceWatchRearmReceiver] (epic
 * tefal2garmin-w48, task w48.2; threading pinned by task w48.6, fix 4) on
 * the plain JVM: the re-arm runs the policy chain (availability -> watched
 * rows -> controller.sync) with every collaborator injectable, ON THE
 * INJECTED DISPATCHER and never on the caller's thread; two re-arms in
 * quick succession serialize instead of interleaving; a sync whose seam
 * blows up past its sealed-result contract never escapes and still reports
 * completion (the app-start and boot paths must never die, and the boot
 * receiver must always finish its pending result); the chain is skipped
 * when the system cannot observe presence; and the receiver lets exactly
 * the two re-arm intents through.
 *
 * Harness notes: the deterministic tests inject Dispatchers.Unconfined
 * (no suspension point inside the chain, so the coroutine completes before
 * rearm returns); the threading and serialization tests inject a real
 * single-thread executor and join through onFinished latches. The stubbed
 * Intent forgets the action it was constructed with, so the receiver tests
 * drive its internal dispatch(context, action) directly.
 */
class PresenceWatchRearmTest {

    /** Records starts; can be told to blow up past the sealed contract. */
    private class FakeApi(private val explode: Boolean = false) : CompanionPresenceApi {
        val started = mutableListOf<String>()

        override fun hasAssociation(address: String) = true

        override fun associationId(address: String): Int? = null

        override fun startObserving(address: String): PresenceOperationResult {
            if (explode) throw IllegalStateException("binder blew up")
            started += address
            return PresenceOperationResult.Success
        }

        override fun stopObserving(address: String) = PresenceOperationResult.Success

        override fun revokeAssociation(address: String) = PresenceOperationResult.Success
    }

    private val watchedRow = ConnectedSource(
        id = "one",
        sourceTypeId = "omron-ble",
        name = "OMRON M7",
        address = "AA:BB:CC:DD:EE:FF",
        syncMode = SyncMode.CURRENT,
        autoSync = true,
        watchPresence = true,
        createdAt = 1L,
    )

    // Every collaborator is injected, so the context is only passed along;
    // a bare ContextWrapper (null base) is all the stubbed platform needs
    // to contribute - rearm reads nothing else from it.
    private val inertContext = android.content.ContextWrapper(null)

    private lateinit var originalAcquireFinisher: (android.content.BroadcastReceiver) -> (() -> Unit)?

    @Before
    fun rememberTheProductionPendingFinisher() {
        originalAcquireFinisher = PresenceWatchRearmReceiver.acquirePendingFinisher
    }

    @After
    fun restoreTheProductionPendingFinisher() {
        PresenceWatchRearmReceiver.acquirePendingFinisher = originalAcquireFinisher
    }

    @Test
    fun `rearm syncs the watched rows through the controller`() {
        val api = FakeApi()

        PresenceWatchRearm.rearm(
            context = inertContext,
            availability = { true },
            watched = { listOf(watchedRow) },
            controller = { PresenceWatchController(api) },
            dispatcher = Dispatchers.Unconfined,
        )

        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), api.started)
    }

    @Test
    fun `rearm skips the controller when the system cannot observe`() {
        val api = FakeApi()

        PresenceWatchRearm.rearm(
            context = inertContext,
            availability = { false },
            watched = { listOf(watchedRow) },
            controller = { PresenceWatchController(api) },
            dispatcher = Dispatchers.Unconfined,
        )

        assertTrue(api.started.isEmpty())
    }

    @Test
    fun `a sync that blows up past its sealed contract never escapes rearm and still reports completion`() {
        val finished = CountDownLatch(1)

        PresenceWatchRearm.rearm(
            context = inertContext,
            availability = { true },
            watched = { listOf(watchedRow) },
            controller = { PresenceWatchController(FakeApi(explode = true)) },
            dispatcher = Dispatchers.Unconfined,
            onFinished = { finished.countDown() },
        )

        // Arriving here is the assertion: Application.onCreate and the boot
        // receiver must survive any failure inside the sync - and the boot
        // receiver still learns the work is over (its pending result is
        // finished from the same finally).
        assertTrue(finished.await(0, TimeUnit.SECONDS))
    }

    // ------------------------------------------------------------------ //
    //  Off the caller's thread                                           //
    // ------------------------------------------------------------------ //

    @Test
    fun `rearm runs the chain on the injected dispatcher, not on the caller's thread`() {
        val callerThread = Thread.currentThread()
        val chainThread = Array(1) { null as Thread? }
        val finished = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            PresenceWatchRearm.rearm(
                context = inertContext,
                availability = {
                    chainThread[0] = Thread.currentThread()
                    true
                },
                watched = { listOf(watchedRow) },
                controller = { PresenceWatchController(FakeApi()) },
                dispatcher = executor.asCoroutineDispatcher(),
                onFinished = { finished.countDown() },
            )

            assertTrue("the re-arm never completed", finished.await(5, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        assertNotNull("the chain never ran", chainThread[0])
        assertNotEquals("the chain ran on the caller's thread", callerThread, chainThread[0])
    }

    @Test
    fun `two re-arms in quick succession serialize instead of interleaving`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val firstChainStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            // The first re-arm parks inside its watched() read while holding
            // the serialization lock - the slow store read the mutex exists
            // for.
            PresenceWatchRearm.rearm(
                context = inertContext,
                availability = { true },
                watched = {
                    events += "first-chain"
                    firstChainStarted.countDown()
                    releaseFirst.await()
                    listOf(watchedRow)
                },
                controller = { PresenceWatchController(FakeApi()) },
                dispatcher = executor.asCoroutineDispatcher(),
            )
            assertTrue(firstChainStarted.await(5, TimeUnit.SECONDS))

            // The second arrives while the first still holds the lock: none
            // of its chain may run until the first is done. (Unconfined runs
            // it inline up to the lock, then it suspends.)
            PresenceWatchRearm.rearm(
                context = inertContext,
                availability = { events += "second-chain"; true },
                watched = { emptyList() },
                controller = { PresenceWatchController(FakeApi()) },
                dispatcher = Dispatchers.Unconfined,
                onFinished = { secondFinished.countDown() },
            )

            // The discriminating moment (task w48.8, fix 3): the second
            // re-arm has RETURNED and the first chain still holds the
            // serialization lock inside its watched() read - none of the
            // second chain may have run yet. Without the mutex the
            // Unconfined second chain would already be complete here, so
            // checking only the final order (below) could never fail.
            assertEquals(
                "the second chain started before the first was released",
                listOf("first-chain"),
                events.toList(),
            )

            releaseFirst.countDown()
            assertTrue("the second re-arm never completed", secondFinished.await(5, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        assertEquals(listOf("first-chain", "second-chain"), events)
    }

    // ------------------------------------------------------------------ //
    //  The receiver                                                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `the receiver finishes its pending result when the re-arm completes`() {
        val finished = CountDownLatch(1)
        val finishes = intArrayOf(0)
        PresenceWatchRearmReceiver.acquirePendingFinisher = {
            {
                finishes[0]++
                finished.countDown()
            }
        }

        // The production default chain: under the stubbed jar the
        // availability gate answers false, the pass ends there, and the
        // completion still lands in the finisher - exactly once.
        PresenceWatchRearmReceiver()
            .dispatch(inertContext, Intent.ACTION_BOOT_COMPLETED)

        assertTrue("the pending result was never finished", finished.await(5, TimeUnit.SECONDS))
        assertEquals(1, finishes[0])
    }

    @Test
    fun `the receiver acquires no pending result for other actions`() {
        var acquired = 0
        PresenceWatchRearmReceiver.acquirePendingFinisher = {
            acquired++
            { }
        }

        PresenceWatchRearmReceiver()
            .dispatch(inertContext, Intent.ACTION_TIME_TICK)

        assertEquals(0, acquired)
    }

    @Test
    fun `the receiver handles boot completed and package replaced`() {
        assertTrue(PresenceWatchRearmReceiver.handlesAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(PresenceWatchRearmReceiver.handlesAction(Intent.ACTION_MY_PACKAGE_REPLACED))
    }

    @Test
    fun `the receiver ignores every other action`() {
        assertFalse(PresenceWatchRearmReceiver.handlesAction(Intent.ACTION_TIME_TICK))
        assertFalse(PresenceWatchRearmReceiver.handlesAction(null))
    }
}
