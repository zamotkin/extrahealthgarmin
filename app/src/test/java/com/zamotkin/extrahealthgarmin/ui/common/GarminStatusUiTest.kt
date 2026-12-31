package com.zamotkin.extrahealthgarmin.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import com.zamotkin.extrahealthgarmin.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * [garminStatusLineUi] tests (task
 * tefal2garmin-ui-shared-rendering-layer-ucq, epic
 * minimalist-ui-restructure): the connected / not-signed-in presentation
 * Home and the Settings Garmin group share. Icon by identity - material
 * icons are process-wide singletons.
 */
class GarminStatusUiTest {

    @Test
    fun `signed in maps to the connected label and check icon`() {
        val ui = garminStatusLineUi(signedIn = true)
        assertEquals(R.string.garmin_connected, ui.labelRes)
        assertSame(Icons.Filled.CheckCircle, ui.icon)
        assertEquals(StatusTone.OK, ui.tone)
    }

    @Test
    fun `signed out maps to the not-connected label and warning icon`() {
        val ui = garminStatusLineUi(signedIn = false)
        assertEquals(R.string.garmin_not_connected, ui.labelRes)
        assertSame(Icons.Filled.Warning, ui.icon)
        assertEquals(StatusTone.PROBLEM, ui.tone)
    }
}
