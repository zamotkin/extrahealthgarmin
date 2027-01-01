package com.zamotkin.extrahealthgarmin.update

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [UpdateStatusMapper]: every status the `PackageInstaller` reports through
 * the status PendingIntent lands on the one [InstallOutcome] it means. The
 * constants are compile-time inlined from android.jar, so this runs as a
 * plain JVM test.
 */
class UpdateStatusMapperTest {

    /** Every `STATUS_FAILURE*` constant the platform publishes, paired with the name it must map to. */
    private val failures = listOf(
        PackageInstaller.STATUS_FAILURE to "STATUS_FAILURE",
        PackageInstaller.STATUS_FAILURE_ABORTED to "STATUS_FAILURE_ABORTED",
        PackageInstaller.STATUS_FAILURE_BLOCKED to "STATUS_FAILURE_BLOCKED",
        PackageInstaller.STATUS_FAILURE_INVALID to "STATUS_FAILURE_INVALID",
        PackageInstaller.STATUS_FAILURE_CONFLICT to "STATUS_FAILURE_CONFLICT",
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE to "STATUS_FAILURE_INCOMPATIBLE",
        PackageInstaller.STATUS_FAILURE_STORAGE to "STATUS_FAILURE_STORAGE",
        PackageInstaller.STATUS_FAILURE_TIMEOUT to "STATUS_FAILURE_TIMEOUT"
    )

    @Test
    fun `success_maps_to_installed`() {
        assertEquals(InstallOutcome.Installed, UpdateStatusMapper.outcomeOf(PackageInstaller.STATUS_SUCCESS))
    }

    @Test
    fun `pending_user_action_maps_to_awaiting_confirmation`() {
        assertEquals(
            InstallOutcome.AwaitingUserConfirmation,
            UpdateStatusMapper.outcomeOf(PackageInstaller.STATUS_PENDING_USER_ACTION)
        )
    }

    @Test
    fun `every_failure_constant_maps_to_its_own_name`() {
        assertEquals("the platform publishes eight STATUS_FAILURE* constants", 8, failures.size)
        assertEquals("eight distinct constants", 8, failures.map { it.first }.toSet().size)
        assertEquals("eight distinct names", 8, failures.map { it.second }.toSet().size)

        for ((status, name) in failures) {
            assertEquals("status $status must map to $name", InstallOutcome.Failed(name), UpdateStatusMapper.outcomeOf(status))
        }
    }

    @Test
    fun `unknown_status_is_a_failure`() {
        assertEquals(InstallOutcome.Failed("unknown status"), UpdateStatusMapper.outcomeOf(42))
        assertEquals(InstallOutcome.Failed("unknown status"), UpdateStatusMapper.outcomeOf(Int.MIN_VALUE))
        assertEquals(InstallOutcome.Failed("unknown status"), UpdateStatusMapper.outcomeOf(-2))
    }
}
