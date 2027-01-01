package com.zamotkin.extrahealthgarmin.garmin.wellness

import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.NoData
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.Parsed
import com.zamotkin.extrahealthgarmin.garmin.wellness.WellnessParseResult.UnexpectedShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Pins the result contract every parser of the reverse export shares: the
 * two "nothing to export" outcomes are results of ANY item type, so the
 * sync engine can handle them once for all five metrics.
 */
class WellnessParseResultTest {

    @Test
    fun `no_data_and_unexpected_shape_are_results_of_any_item_type`() {
        val asHrv: WellnessParseResult<GarminHrvNight> = NoData
        val asSleep: WellnessParseResult<GarminSleepNight> = UnexpectedShape("object{}")
        val asVo2: WellnessParseResult<GarminVo2MaxValue> = Parsed(emptyList())

        assertEquals(NoData, asHrv)
        assertEquals(UnexpectedShape("object{}"), asSleep)
        assertEquals(Parsed(emptyList<GarminVo2MaxValue>()), asVo2)
    }

    @Test
    fun `outcomes_compare_by_value`() {
        val night = GarminHrvNight(LocalDate.parse("2026-03-09"), 61.0)

        assertEquals(Parsed(listOf(night)), Parsed(listOf(night)))
        assertNotEquals(Parsed(listOf(night)), Parsed(emptyList<GarminHrvNight>()))
        assertEquals(UnexpectedShape("object{a:number}"), UnexpectedShape("object{a:number}"))
        assertNotEquals(UnexpectedShape("object{a:number}"), UnexpectedShape("object{a:string}"))
        assertNotEquals(NoData, UnexpectedShape("object{}"))
    }
}
