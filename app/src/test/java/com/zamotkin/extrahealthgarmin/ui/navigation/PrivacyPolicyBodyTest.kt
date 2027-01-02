package com.zamotkin.extrahealthgarmin.ui.navigation

import com.zamotkin.extrahealthgarmin.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins which paragraphs the Health Connect rationale dialog is made of
 * (task tefal2garmin-reverse-export-l9k.5, review fix): the body always,
 * and the update check's paragraph only in a build that carries the
 * self-updater - a Play build (`-Pehg.selfUpdate=false`) never runs that
 * check, so its rationale must not claim it. Plain JUnit: the helper is
 * pure, the flag is a parameter.
 */
class PrivacyPolicyBodyTest {

    /** Catches the rationale claiming a GitHub check in a build without the updater. */
    @Test
    fun `a build without the updater shows the body alone`() {
        assertEquals(listOf(R.string.hc_privacy_policy_body), privacyPolicyBodyResources(selfUpdate = false))
    }

    /** Catches a build with the updater hiding the check it really runs. */
    @Test
    fun `a build with the updater appends the update check`() {
        assertEquals(
            listOf(R.string.hc_privacy_policy_body, R.string.hc_privacy_policy_body_updates),
            privacyPolicyBodyResources(selfUpdate = true),
        )
    }
}
