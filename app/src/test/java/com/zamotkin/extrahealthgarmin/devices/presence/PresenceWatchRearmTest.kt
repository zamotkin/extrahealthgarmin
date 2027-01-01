package com.zamotkin.extrahealthgarmin.devices.presence

import android.content.Context
import android.content.Intent
import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [PresenceWatchRearm] and [PresenceWatchRearmReceiver] (epic
 * tefal2garmin-w48, task w48.2) on the plain JVM: the re-arm runs the
 * policy chain (availability -> watched rows -> controller.sync) with
 * every collaborator injectable, survives a sync whose seam blows up past
 * its sealed-result contract (the app-start and boot paths must never
 * die), skips everything when the system cannot observe presence, and the
 * receiver lets exactly the two re-arm intents through.
 */
class PresenceWatchRearmTest {

    /** Records starts; can be told to blow up past the sealed contract. */
    private class FakeApi(private val explode: Boolean = false) : CompanionPresenceApi {
        val started = mutableListOf<String>()

        override fun hasAssociation(address: String) = true

        override fun associationId(address: String): Int? = null

        override fun startObserving(address: String): PresenceOperationResult {
            if (explode) throw IllegalStateException("binder blew up")
            started += address
            return PresenceOperationResult.Success
        }

        override fun stopObserving(address: String) = PresenceOperationResult.Success

        override fun revokeAssociation(address: String) = PresenceOperationResult.Success
    }

    private val watchedRow = ConnectedSource(
        id = "one",
        sourceTypeId = "omron-ble",
        name = "OMRON M7",
        address = "AA:BB:CC:DD:EE:FF",
        syncMode = SyncMode.CURRENT,
        autoSync = true,
        watchPresence = true,
        createdAt = 1L,
    )

    // Every collaborator is injected, so the context is only passed along;
    // a bare ContextWrapper (null base) is all the stubbed platform needs
    // to contribute - rearm reads nothing else from it.
    private val inertContext = android.content.ContextWrapper(null)

    @Test
    fun `rearm syncs the watched rows through the controller`() {
        val api = FakeApi()

        PresenceWatchRearm.rearm(
            context = inertContext,
            availability = { true },
            watched = { listOf(watchedRow) },
            controller = { PresenceWatchController(api) },
        )

        assertEquals(listOf("AA:BB:CC:DD:EE:FF"), api.started)
    }

    @Test
    fun `rearm skips the controller when the system cannot observe`() {
        val api = FakeApi()

        PresenceWatchRearm.rearm(
            context = inertContext,
            availability = { false },
            watched = { listOf(watchedRow) },
            controller = { PresenceWatchController(api) },
        )

        assertTrue(api.started.isEmpty())
    }

    @Test
    fun `a sync that blows up past its sealed contract never escapes rearm`() {
        PresenceWatchRearm.rearm(
            context = inertContext,
            availability = { true },
            watched = { listOf(watchedRow) },
            controller = { PresenceWatchController(FakeApi(explode = true)) },
        )
        // Arriving here is the assertion: Application.onCreate and the boot
        // receiver must survive any failure inside the sync.
    }

    // ------------------------------------------------------------------ //
    //  The receiver's intent filter                                      //
    // ------------------------------------------------------------------ //

    @Test
    fun `the receiver handles boot completed and package replaced`() {
        assertTrue(PresenceWatchRearmReceiver.handlesAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(PresenceWatchRearmReceiver.handlesAction(Intent.ACTION_MY_PACKAGE_REPLACED))
    }

    @Test
    fun `the receiver ignores every other action`() {
        assertFalse(PresenceWatchRearmReceiver.handlesAction(Intent.ACTION_TIME_TICK))
        assertFalse(PresenceWatchRearmReceiver.handlesAction(null))
    }
}
