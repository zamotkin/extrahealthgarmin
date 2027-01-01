package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.update.UpdateState
import com.zamotkin.extrahealthgarmin.update.UpdateTestSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [updateStatusUi] tests (task tefal2garmin-self-update-1zq.3, epic
 * "Self-update from GitHub Releases", R6): the one presentation the
 * Settings "App updates" block renders - every [UpdateState] maps to a
 * line and at most one action, the busy states offer none, and nothing
 * comes back null. Each test is named after the bug it catches.
 */
class UpdateStatusUiTest {

    private val release = UpdateTestSupport.release(tag = "v3.5.0")

    @Test
    fun `idle_offers_a_check`() {
        val automatic = updateStatusUi(UpdateState.Idle, autoUpdates = true)
        assertEquals(R.string.update_status_idle_automatic, automatic.lineRes)
        assertNull("the idle line carries no tag", automatic.formatArg)
        assertEquals(UpdateAction.CHECK, automatic.action)
        assertFalse(automatic.busy)

        val manual = updateStatusUi(UpdateState.Idle, autoUpdates = false)
        assertEquals(
            "with automatic updates off the line says so",
            R.string.update_status_idle_manual,
            manual.lineRes,
        )
        assertEquals(UpdateAction.CHECK, manual.action)
        assertFalse(manual.busy)
    }

    @Test
    fun `available_offers_update_with_the_tag`() {
        val ui = updateStatusUi(UpdateState.Available(release), autoUpdates = true)

        assertEquals(R.string.update_status_available, ui.lineRes)
        assertEquals("v3.5.0", ui.formatArg)
        assertEquals(UpdateAction.UPDATE, ui.action)
        assertFalse(ui.busy)
    }

    @Test
    fun `needs_permission_offers_allow`() {
        val ui = updateStatusUi(UpdateState.NeedsPermission(release), autoUpdates = true)

        assertEquals(R.string.update_status_needs_permission, ui.lineRes)
        assertNull(ui.formatArg)
        assertEquals(UpdateAction.ALLOW, ui.action)
        assertFalse(ui.busy)
    }

    @Test
    fun `failed_offers_retry`() {
        val ui = updateStatusUi(UpdateState.Failed("HTTP 403"), autoUpdates = true)

        assertEquals(R.string.update_status_failed, ui.lineRes)
        assertNull("the reason stays in the diagnostics, the line carries none", ui.formatArg)
        assertEquals(UpdateAction.TRY_AGAIN, ui.action)
        assertFalse(ui.busy)
    }

    @Test
    fun `up_to_date_offers_a_check`() {
        val ui = updateStatusUi(UpdateState.UpToDate, autoUpdates = true)

        assertEquals(R.string.update_status_up_to_date, ui.lineRes)
        assertEquals(UpdateAction.CHECK, ui.action)
        assertFalse(ui.busy)
    }

    @Test
    fun `busy_states_have_no_action`() {
        val busy = listOf(
            UpdateState.Checking to R.string.update_status_checking,
            UpdateState.Downloading to R.string.update_status_downloading,
            UpdateState.Installing to R.string.update_status_installing,
        )

        busy.forEach { (state, lineRes) ->
            val ui = updateStatusUi(state, autoUpdates = true)
            assertEquals("$state names its own line", lineRes, ui.lineRes)
            assertNull("$state offers no action while it runs", ui.action)
            assertTrue("$state is busy", ui.busy)
        }
    }

    @Test
    fun `every_state_has_its_own_line - nothing maps to null`() {
        val states = listOf(
            UpdateState.Idle,
            UpdateState.Checking,
            UpdateState.Available(release),
            UpdateState.Downloading,
            UpdateState.NeedsPermission(release),
            UpdateState.Installing,
            UpdateState.Failed("RATE_LIMITED"),
            UpdateState.UpToDate,
        )

        val lines = states.map { state -> updateStatusUi(state, autoUpdates = true).lineRes }

        assertEquals("one line per state", states.size, lines.toSet().size)
    }
}
