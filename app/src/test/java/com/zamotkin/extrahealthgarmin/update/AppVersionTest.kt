package com.zamotkin.extrahealthgarmin.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppVersion.parse] and the numeric ordering, one test per tag shape that
 * must never be offered (epic "Self-update from GitHub Releases", R2).
 */
class AppVersionTest {

    // ------------------------------------------------------------------ //
    //  Spec scenarios (names match the task's TDD list 1:1)              //
    // ------------------------------------------------------------------ //

    @Test
    fun `tag_with_v_prefix_parses`() {
        assertEquals(AppVersion(3, 5, 0), AppVersion.parse("v3.5.0"))
    }

    @Test
    fun `bare_version_parses`() {
        // BuildConfig.VERSION_NAME carries no prefix.
        assertEquals(AppVersion(3, 4, 0), AppVersion.parse("3.4.0"))
    }

    @Test
    fun `equal_versions_with_and_without_prefix_compare_equal`() {
        val tagged = AppVersion.parse("v3.5.0")!!
        val bare = AppVersion.parse("3.5.0")!!

        assertEquals(tagged, bare)
        assertEquals(0, tagged.compareTo(bare))
        assertEquals(0, bare.compareTo(tagged))
    }

    @Test
    fun `minor_beats_patch`() {
        assertTrue(AppVersion(3, 5, 0) > AppVersion(3, 4, 99))
        assertTrue(AppVersion.parse("v3.5.0")!! > AppVersion.parse("v3.4.99")!!)
        assertTrue(AppVersion.parse("v3.4.99")!! < AppVersion.parse("v3.5.0")!!)
    }

    @Test
    fun `double_digit_minor_is_numeric_not_lexicographic`() {
        assertTrue(AppVersion(3, 10, 0) > AppVersion(3, 9, 0))
        assertTrue(AppVersion.parse("v3.10.0")!! > AppVersion.parse("v3.9.0")!!)
    }

    @Test
    fun `two_part_tag_is_rejected`() {
        assertNull(AppVersion.parse("v3.5"))
    }

    @Test
    fun `prerelease_suffix_is_rejected`() {
        assertNull(AppVersion.parse("v3.5.0-beta.1"))
    }

    @Test
    fun `four_part_tag_is_rejected`() {
        assertNull(AppVersion.parse("3.5.0.1"))
    }

    @Test
    fun `negative_number_is_rejected`() {
        assertNull(AppVersion.parse("v-1.2.3"))
    }

    @Test
    fun `blank_is_rejected`() {
        assertNull(AppVersion.parse("   "))
        assertNull(AppVersion.parse(""))
    }

    @Test
    fun `overflowing_number_is_rejected`() {
        assertNull(AppVersion.parse("v3.2147483648.0"))
    }

    @Test
    fun `repository_name_is_rejected`() {
        assertNull(AppVersion.parse("release-3.5.0"))
    }

    // ------------------------------------------------------------------ //
    //  More tag shapes                                                    //
    // ------------------------------------------------------------------ //

    @Test
    fun `uppercase_prefix_and_surrounding_whitespace_are_tolerated`() {
        assertEquals(AppVersion(3, 5, 1), AppVersion.parse("  V3.5.1\n"))
    }

    @Test
    fun `major_beats_minor_and_patch`() {
        assertTrue(AppVersion(4, 0, 0) > AppVersion(3, 99, 99))
        assertTrue(AppVersion(4, 0, 1) > AppVersion(4, 0, 0))
        assertTrue(AppVersion(4, 1, 0) > AppVersion(4, 0, 99))
    }

    @Test
    fun `signed_and_non_ascii_digits_are_rejected`() {
        assertNull(AppVersion.parse("+3.5.0"))
        assertNull(AppVersion.parse("٣.٥.٠"))
    }

    @Test
    fun `empty_parts_are_rejected`() {
        assertNull(AppVersion.parse("3..0"))
        assertNull(AppVersion.parse(".5.0"))
        assertNull(AppVersion.parse("3.5."))
        assertNull(AppVersion.parse("v"))
    }
}
