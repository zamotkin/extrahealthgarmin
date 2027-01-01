package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.NoData
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.Parsed
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.UnexpectedShape
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the result contract every parser of the reverse export shares: the
 * two "nothing to export" outcomes are results of ANY item type, so the
 * sync engine can handle them once for all five metrics. The pin is the
 * compile-time typing below; value equality of the sealed results is a
 * Kotlin guarantee and is not re-tested.
 */
class WellnessParseResultTest {

    @Test
    fun `no_data_and_unexpected_shape_are_results_of_any_item_type`() {
        val asHrv: WellnessParseResult<GarminHrvNight> = NoData
        val asSleep: WellnessParseResult<GarminSleepNight> = UnexpectedShape("object{}")
        val asVo2: WellnessParseResult<GarminVo2MaxValue> = Parsed(emptyList())

        assertTrue(asHrv is WellnessParseResult.NoData)
        assertTrue(asSleep is WellnessParseResult.UnexpectedShape)
        assertTrue(asVo2 is WellnessParseResult.Parsed<*>)
    }
}
