package com.zamotkin.extrahealthgarmin.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [UpdateStatusReceiver.shouldHandle] (epic "Self-update from GitHub
 * Releases", R8): the status receiver is dead in a build with the
 * distribution switch off even if a manifest still declared it, and in an
 * on build it answers its own action only. Pure, hence the plain JVM.
 */
class UpdateStatusReceiverTest {

    @Test
    fun `an off build ignores its own status action, an on build answers nothing else`() {
        assertFalse(
            "the switch off makes the receiver dead on its own",
            UpdateStatusReceiver.shouldHandle(UpdateStatusReceiver.ACTION_UPDATE_STATUS, selfUpdateEnabled = false)
        )
        assertTrue(
            UpdateStatusReceiver.shouldHandle(UpdateStatusReceiver.ACTION_UPDATE_STATUS, selfUpdateEnabled = true)
        )
        assertFalse(
            UpdateStatusReceiver.shouldHandle("android.intent.action.BOOT_COMPLETED", selfUpdateEnabled = true)
        )
        assertFalse(UpdateStatusReceiver.shouldHandle(null, selfUpdateEnabled = true))
    }
}
