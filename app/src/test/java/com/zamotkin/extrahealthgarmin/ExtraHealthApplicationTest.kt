package com.zamotkin.extrahealthgarmin

import com.zamotkin.extrahealthgarmin.devices.presence.PresenceWatchRearm
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pins the app-start presence re-arm hook (epic tefal2garmin-w48, task
 * w48.2; the threading pinned by task w48.6, fix 4):
 * [ExtraHealthApplication.onCreate] wires
 * devices/presence/PresenceWatchRearm in, must return immediately, and must
 * perform no store read and no binder call on the calling thread - the
 * whole chain is dispatched to the background dispatcher and never throws
 * (a failed re-arm costs the watch until the next start, a thrown
 * exception costs the whole app).
 *
 * Harness note (returnDefaultValues, no Robolectric): the chain itself is
 * pinned in PresenceWatchRearmTest with injected fakes; here the
 * workDispatcher seam is swapped for a dispatcher that records the
 * dispatch and runs NOTHING, so whatever onCreate schedules provably
 * cannot read the store or call a binder during the test.
 */
class ExtraHealthApplicationTest {

    /**
     * A dispatcher that records the dispatch and never runs the block: the
     * scheduled chain (store read, availability checks, binder calls)
     * cannot execute - on any thread - before the assertions.
     */
    private class RecordingDispatcher : CoroutineDispatcher() {
        val dispatched = AtomicInteger()

        override fun dispatch(
            context: kotlin.coroutines.CoroutineContext,
            block: Runnable,
        ) {
            dispatched.incrementAndGet()
        }
    }

    private lateinit var originalDispatcher: CoroutineDispatcher

    @Before
    fun rememberTheProductionDispatcher() {
        originalDispatcher = PresenceWatchRearm.workDispatcher
    }

    @After
    fun restoreTheProductionDispatcher() {
        PresenceWatchRearm.workDispatcher = originalDispatcher
    }

    @Test
    fun `onCreate dispatches the re-arm to the background and runs nothing on the calling thread`() {
        val dispatcher = RecordingDispatcher()
        PresenceWatchRearm.workDispatcher = dispatcher

        ExtraHealthApplication().onCreate()

        // One dispatch, zero execution: the wiring is proven (the re-arm was
        // scheduled) and so is the off-main-thread contract (nothing ran
        // here - no store read, no binder call).
        assertEquals(1, dispatcher.dispatched.get())
    }

    @Test
    fun `onCreate completes without throwing under the production wiring`() {
        // With the production dispatcher the chain runs on Dispatchers.IO;
        // on the stubbed jar the availability gate answers false
        // (Build.VERSION.SDK_INT is 0) and the pass ends there. This pins
        // the real-default wiring only - it proves onCreate returns and
        // never throws, nothing more.
        ExtraHealthApplication().onCreate()
    }
}
