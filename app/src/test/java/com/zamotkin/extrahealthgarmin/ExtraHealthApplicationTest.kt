package com.zamotkin.extrahealthgarmin

import org.junit.Test

/**
 * Pins the app-start presence re-arm hook (epic tefal2garmin-w48, task
 * w48.2): [ExtraHealthApplication.onCreate] wires
 * devices/presence/PresenceWatchRearm in and must never throw - a failed
 * re-arm costs the watch until the next start, a thrown exception costs
 * the whole app.
 *
 * Harness note (returnDefaultValues, no Robolectric): on the stubbed
 * android.jar the availability gate answers false (Build.VERSION.SDK_INT
 * is 0), so the real path returns quietly; the throwing-failure path is
 * pinned separately in PresenceWatchRearmTest with injected fakes. What
 * this test proves is the wiring itself: onCreate runs the re-arm and
 * completes.
 */
class ExtraHealthApplicationTest {

    @Test
    fun `onCreate runs the presence re-arm without throwing`() {
        ExtraHealthApplication().onCreate()
        // Completing is the assertion.
    }
}
