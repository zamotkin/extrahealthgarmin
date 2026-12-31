package com.zamotkin.extrahealthgarmin.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import com.zamotkin.extrahealthgarmin.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * [hcStatusLineUi] tests (task tefal2garmin-ui-shared-rendering-layer-ucq,
 * epic minimalist-ui-restructure): the four-state Health Connect
 * presentation Home and Settings share - previously two copy-pasted blocks.
 * The icon is asserted by identity because material icons are process-wide
 * singletons; the state ORDER is part of the contract (checking wins even
 * when availability is already known, so no stale state flickers while a
 * re-check runs).
 */
class HcStatusUiTest {

    @Test
    fun `checking maps to the refresh icon and checking label`() {
        val ui = hcStatusLineUi(checking = true, available = false, granted = false)
        assertEquals(R.string.hc_status_checking, ui.labelRes)
        assertSame(Icons.Filled.Refresh, ui.icon)
        assertEquals(StatusTone.CHECKING, ui.tone)
    }

    @Test
    fun `checking wins even when availability and grant are known`() {
        val ui = hcStatusLineUi(checking = true, available = true, granted = true)
        assertEquals(R.string.hc_status_checking, ui.labelRes)
        assertEquals(StatusTone.CHECKING, ui.tone)
    }

    @Test
    fun `not installed or outdated maps to the warning icon`() {
        val ui = hcStatusLineUi(checking = false, available = false, granted = false)
        assertEquals(R.string.hc_status_unavailable, ui.labelRes)
        assertSame(Icons.Filled.Warning, ui.icon)
        assertEquals(StatusTone.PROBLEM, ui.tone)
    }

    @Test
    fun `available without the grant maps to needs-permission`() {
        val ui = hcStatusLineUi(checking = false, available = true, granted = false)
        assertEquals(R.string.hc_status_needs_permission, ui.labelRes)
        assertSame(Icons.Filled.Warning, ui.icon)
        assertEquals(StatusTone.PROBLEM, ui.tone)
    }

    @Test
    fun `available and granted maps to ready`() {
        val ui = hcStatusLineUi(checking = false, available = true, granted = true)
        assertEquals(R.string.hc_status_ready, ui.labelRes)
        assertSame(Icons.Filled.CheckCircle, ui.icon)
        assertEquals(StatusTone.OK, ui.tone)
    }
}
