package com.zamotkin.extrahealthgarmin.health

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

/**
 * Pins the process-wide memos of [HealthSyncWiring] (task tefal2garmin-szf,
 * epic tefal2garmin-rgu review): before them, every BP-upload caller built
 * its own [com.zamotkin.extrahealthgarmin.data.GarminRepository] - the
 * background BLE phase, the Measurements tab, the MainViewModel factory and
 * the worker's facade fallback - so the repository's single-flight mutex,
 * its BP journal cache and its sign-out gate were all INSTANCE-scoped while
 * the callers were not. The tab's stale journal considered a reading the
 * worker's in-flight pass was already uploading "new" and sent it again
 * (double upload to Garmin), and a sign-out on the MainViewModel's instance
 * could not stop the worker's instance from persisting rotated tokens
 * (session resurrection - the exact hazard the gate exists for). One
 * memoized instance closes all three.
 *
 * Identity-only by design: the memos are process-wide, so whatever instance
 * the FIRST call in this JVM builds stays cached for every later one - this
 * is the only test class that may touch these accessors, and it asserts
 * sharing, never per-file state (that is the fakes-and-files territory of
 * the repository/journal/store tests). Plain JVM: a [ContextWrapper] fake
 * feeding a temp dir (Robolectric cannot run on this repo's JDK 26
 * toolchain, see app/build.gradle, and the inline mock maker cannot mock
 * the Context class itself on it).
 */
class HealthSyncWiringTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * Just enough Context for both accessors' construction: application
     * context is itself (the memos must hold the APPLICATION context, never
     * an Activity), filesDir is a real temp dir the journals can read, and
     * the token persistence gets a do-nothing SharedPreferences (an
     * interface, so Mockito can mock it).
     */
    private class WiringContext(private val files: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            Mockito.mock(SharedPreferences::class.java)
    }

    private fun context(): Context = WiringContext(tmp.root)

    @Test
    fun `garminRepository is one process-wide instance for every caller`() {
        // The worker's BLE phase, the Measurements tab, the MainViewModel
        // factory and the facade fallback all reach through here - they must
        // land on ONE repository so the single-flight mutex, the BP journal
        // cache and the sign-out gate are shared.
        val first = HealthSyncWiring.garminRepository(context())
        val second = HealthSyncWiring.garminRepository(context())

        assertSame(
            "every BP-upload caller must share one GarminRepository",
            first,
            second
        )
    }

    @Test
    fun `connectedSourceStore is one process-wide instance for every caller`() {
        // The Settings/Measurements/devices ViewModels and the background
        // BLE phase's anchor writer must hold ONE store so the row-atomic
        // update/remove/add serialize against each other.
        val first = HealthSyncWiring.connectedSourceStore(context())
        val second = HealthSyncWiring.connectedSourceStore(context())

        assertSame(
            "every row-level writer must share one ConnectedSourceStore",
            first,
            second
        )
    }

    /**
     * Catches the foreground pass and the worker each building a reverse
     * export engine (task tefal2garmin-reverse-export-l9k.4): the engine
     * serializes its passes on an INSTANCE mutex, so two engines over one
     * state file would interleave their Garmin requests and overwrite each
     * other's journal. The facade calls this accessor on every pass - both
     * callers must land on the one memoized engine.
     */
    @Test
    fun `reverse_sync_is_one_instance_per_process`() {
        val first = HealthSyncWiring.reverseSync(context())
        val second = HealthSyncWiring.reverseSync(context())

        assertSame(
            "every reverse export caller must share one ReverseSync",
            first,
            second
        )
    }

    /** Catches the overview and the engine reading the write access through two different sinks. */
    @Test
    fun `reverse_record_sink_is_one_instance_per_process`() {
        assertSame(
            "the engine's gates and the overview must ask the same Health Connect sink",
            HealthSyncWiring.reverseRecordSink(context()),
            HealthSyncWiring.reverseRecordSink(context())
        )
    }
}
