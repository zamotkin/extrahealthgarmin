package com.zamotkin.extrahealthgarmin.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [UpdateNoticePolicy] tests (task tefal2garmin-self-update-1zq.3, epic
 * "Self-update from GitHub Releases", R6): when the updater posts its one
 * notification - a release waiting for the user, automatic updates on, a
 * tag not announced before. Pure, so the rule is pinned on the plain JVM.
 * Each test is named after the bug it catches.
 */
class UpdateNoticePolicyTest {

    private val release = UpdateTestSupport.release(tag = "v3.5.0")

    @Test
    fun `available_is_announced`() {
        assertEquals(
            release,
            UpdateNoticePolicy.shouldNotify(
                state = UpdateState.Available(release),
                autoUpdates = true,
                lastNotifiedTag = null,
            )
        )
    }

    @Test
    fun `other_states_are_not_announced`() {
        val quiet = listOf(
            UpdateState.Idle,
            UpdateState.Checking,
            UpdateState.Downloading,
            // The user is being asked for the permission right now - no notice on top.
            UpdateState.NeedsPermission(release),
            UpdateState.Installing,
            UpdateState.Failed("HTTP 403"),
            UpdateState.UpToDate,
        )

        quiet.forEach { state ->
            assertNull(
                "$state is not a release waiting for the user",
                UpdateNoticePolicy.shouldNotify(state, autoUpdates = true, lastNotifiedTag = null)
            )
        }
    }

    @Test
    fun `automatic_updates_off_means_no_notification`() {
        assertNull(
            UpdateNoticePolicy.shouldNotify(
                state = UpdateState.Available(release),
                autoUpdates = false,
                lastNotifiedTag = null
            )
        )
    }

    @Test
    fun `the_same_tag_is_not_announced_twice`() {
        assertNull(
            UpdateNoticePolicy.shouldNotify(
                state = UpdateState.Available(release),
                autoUpdates = true,
                lastNotifiedTag = "v3.5.0"
            )
        )
    }

    @Test
    fun `a_newer_tag_is_announced_again`() {
        val newer = UpdateTestSupport.release(tag = "v3.6.0")

        assertEquals(
            newer,
            UpdateNoticePolicy.shouldNotify(
                state = UpdateState.Available(newer),
                autoUpdates = true,
                lastNotifiedTag = "v3.5.0"
            )
        )
    }
}
