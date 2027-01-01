package com.zamotkin.extrahealthgarmin.ui.common

import com.zamotkin.extrahealthgarmin.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [BloodPressureCategory.classify] tests (owner request: the Measurements
 * readings-list category dot): the AHA/ACC 2017 boundary matrix with the
 * guideline's exact inclusive/exclusive edges, plus the cross-arm rule -
 * when systolic and diastolic fall into different tiers the HIGHER tier
 * wins (140/85 and 130/90 are STAGE_2, 125/85 is STAGE_1) - and the
 * label-resource wiring the dot's content description reads.
 */
class BloodPressureCategoryTest {

    // ------------------------------------------------------------------ //
    //  The owner's boundary matrix                                         //
    // ------------------------------------------------------------------ //

    @Test
    fun `119 over 79 is normal - both arms just below every edge`() {
        assertEquals(BloodPressureCategory.NORMAL, BloodPressureCategory.classify(119, 79))
    }

    @Test
    fun `120 over 79 is elevated - the systolic edge is inclusive`() {
        assertEquals(BloodPressureCategory.ELEVATED, BloodPressureCategory.classify(120, 79))
    }

    @Test
    fun `129 over 79 is elevated - the upper systolic edge is inclusive`() {
        assertEquals(BloodPressureCategory.ELEVATED, BloodPressureCategory.classify(129, 79))
    }

    @Test
    fun `130 over 79 is stage 1 - systolic alone promotes out of elevated`() {
        assertEquals(BloodPressureCategory.STAGE_1, BloodPressureCategory.classify(130, 79))
    }

    @Test
    fun `129 over 80 is stage 1 - elevated requires diastolic below 80`() {
        assertEquals(BloodPressureCategory.STAGE_1, BloodPressureCategory.classify(129, 80))
    }

    @Test
    fun `139 over 89 is stage 1 - both upper stage-1 edges are inclusive`() {
        assertEquals(BloodPressureCategory.STAGE_1, BloodPressureCategory.classify(139, 89))
    }

    @Test
    fun `140 over 90 is stage 2 - both lower stage-2 edges are inclusive`() {
        assertEquals(BloodPressureCategory.STAGE_2, BloodPressureCategory.classify(140, 90))
    }

    @Test
    fun `180 over 120 is stage 2 - the crisis edges are strictly greater`() {
        assertEquals(BloodPressureCategory.STAGE_2, BloodPressureCategory.classify(180, 120))
    }

    @Test
    fun `181 over 121 is crisis - both edges crossed by one`() {
        assertEquals(BloodPressureCategory.CRISIS, BloodPressureCategory.classify(181, 121))
    }

    // ------------------------------------------------------------------ //
    //  Cross-arm precedence and single-arm crossings                       //
    // ------------------------------------------------------------------ //

    @Test
    fun `140 over 85 is stage 2 - the higher arm wins over the stage-1 diastolic`() {
        assertEquals(BloodPressureCategory.STAGE_2, BloodPressureCategory.classify(140, 85))
    }

    @Test
    fun `130 over 90 is stage 2 - the stage-2 diastolic outranks the stage-1 systolic`() {
        assertEquals(BloodPressureCategory.STAGE_2, BloodPressureCategory.classify(130, 90))
    }

    @Test
    fun `125 over 85 is stage 1 - the stage-1 diastolic outranks the elevated systolic`() {
        assertEquals(BloodPressureCategory.STAGE_1, BloodPressureCategory.classify(125, 85))
    }

    @Test
    fun `181 over 79 is crisis - the systolic arm alone crosses`() {
        assertEquals(BloodPressureCategory.CRISIS, BloodPressureCategory.classify(181, 79))
    }

    @Test
    fun `119 over 121 is crisis - the diastolic arm alone crosses`() {
        assertEquals(BloodPressureCategory.CRISIS, BloodPressureCategory.classify(119, 121))
    }

    @Test
    fun `90 over 60 is normal - comfortably inside the normal range`() {
        assertEquals(BloodPressureCategory.NORMAL, BloodPressureCategory.classify(90, 60))
    }

    // ------------------------------------------------------------------ //
    //  Accessibility labels                                               //
    // ------------------------------------------------------------------ //

    @Test
    fun `every category carries its own label resource for the dot description`() {
        assertEquals(R.string.measurement_bp_category_normal, BloodPressureCategory.NORMAL.labelRes)
        assertEquals(R.string.measurement_bp_category_elevated, BloodPressureCategory.ELEVATED.labelRes)
        assertEquals(R.string.measurement_bp_category_stage_1, BloodPressureCategory.STAGE_1.labelRes)
        assertEquals(R.string.measurement_bp_category_stage_2, BloodPressureCategory.STAGE_2.labelRes)
        assertEquals(R.string.measurement_bp_category_crisis, BloodPressureCategory.CRISIS.labelRes)
    }
}
