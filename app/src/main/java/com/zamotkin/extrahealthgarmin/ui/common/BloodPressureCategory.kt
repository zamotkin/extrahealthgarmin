package com.zamotkin.extrahealthgarmin.ui.common

import androidx.annotation.StringRes
import com.zamotkin.extrahealthgarmin.R

/**
 * The AHA/ACC 2017 blood-pressure category of one reading (owner request:
 * mark every Measurements readings-list row with a colored category dot) -
 * the shared-mapper counterpart of [StatusTone]: pure data plus the
 * classification, no rendering, so the boundary semantics are unit-testable
 * and any future surface can reuse the same mapping instead of re-deriving
 * it. [labelRes] is the category's accessibility label - the dot renders it
 * as its content description, never as visible text (the row already shows
 * the numbers; color alone must never carry the meaning, WCAG 1.4.1).
 */
enum class BloodPressureCategory(@StringRes val labelRes: Int) {
    NORMAL(R.string.measurement_bp_category_normal),
    ELEVATED(R.string.measurement_bp_category_elevated),
    STAGE_1(R.string.measurement_bp_category_stage_1),
    STAGE_2(R.string.measurement_bp_category_stage_2),
    CRISIS(R.string.measurement_bp_category_crisis);

    companion object {
        /*
         * Thresholds of the 2017 ACC/AHA adult guideline, in mmHg - named
         * so the classify ladder below reads against the guideline's own
         * table (each tier's edges: normal <120 and <80; elevated 120-129
         * and <80; stage 1 130-139 or 80-89; stage 2 >=140 or >=90; crisis
         * strictly >180 or >120).
         */
        private const val CRISIS_SYSTOLIC_MMHG = 180
        private const val CRISIS_DIASTOLIC_MMHG = 120
        private const val STAGE_2_SYSTOLIC_MMHG = 140
        private const val STAGE_2_DIASTOLIC_MMHG = 90
        private const val STAGE_1_SYSTOLIC_MMHG = 130
        private const val STAGE_1_DIASTOLIC_MMHG = 80
        private const val ELEVATED_SYSTOLIC_MMHG = 120

        /**
         * Classifies one reading by the AHA/ACC 2017 thresholds, most
         * severe tier first: the crisis edges are strict (exactly 180/120
         * is stage 2), and when the two arms fall into different tiers the
         * HIGHER tier wins - the guideline's reading of its own table, so
         * 140/85 and 130/90 are STAGE_2 while 125/85 is STAGE_1.
         */
        fun classify(systolic: Int, diastolic: Int): BloodPressureCategory = when {
            systolic > CRISIS_SYSTOLIC_MMHG || diastolic > CRISIS_DIASTOLIC_MMHG -> CRISIS
            systolic >= STAGE_2_SYSTOLIC_MMHG || diastolic >= STAGE_2_DIASTOLIC_MMHG -> STAGE_2
            systolic >= STAGE_1_SYSTOLIC_MMHG || diastolic >= STAGE_1_DIASTOLIC_MMHG -> STAGE_1
            // Reaching here means diastolic < 80, so the systolic window
            // alone separates elevated from normal.
            systolic >= ELEVATED_SYSTOLIC_MMHG -> ELEVATED
            else -> NORMAL
        }
    }
}
