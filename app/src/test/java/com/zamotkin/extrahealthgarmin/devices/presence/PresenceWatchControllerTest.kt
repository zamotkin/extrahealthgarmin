package com.zamotkin.extrahealthgarmin.devices.presence

import com.zamotkin.extrahealthgarmin.devices.api.SyncMode
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [PresenceWatchController] (epic tefal2garmin-w48, task w48.2) on the
 * plain JVM against a hand-faked [CompanionPresenceApi]: sync makes the
 * observed set equal the watched set (starting only what is missing,
 * stopping what dropped out), reports the sources it could not observe BY
 * SOURCE ID, is idempotent (a second sync with the same set makes no
 * framework call at all), and stop/forget do what their names say - forget
 * also revokes the association, and a failing revoke never throws.
 *
 * The shared-address edge (task spec): two watched sources with one address
 * are observed ONCE; removing one of them keeps the observation; only when
 * the last one goes does the observation stop.
 */
class PresenceWatchControllerTest {

    // ------------------------------------------------------------------ //
    //  Fakes and fixtures                                                //
    // ------------------------------------------------------------------ //

    /** Records every framework call; fails on demand, never throws. */
    private class FakeApi : CompanionPresenceApi {
        val started = mutableListOf<String>()
        val stopped = mutableListOf<String>()
        val revoked = mutableListOf<String>()
        var failStartFor = mutableSetOf<String>()
        var failRevoke = false

        override fun hasAssociation(address: String): Boolean = true

        override fun associationId(address: String): Int? = null

        override fun startObserving(address: String): PresenceOperationResult =
            if (address in failStartFor) {
                PresenceOperationResult.NotAssociated
            } else {
                started += address
                PresenceOperationResult.Success
            }

        override fun stopObserving(address: String): PresenceOperationResult {
            stopped += address
            return PresenceOperationResult.Success
        }

        override fun revokeAssociation(address: String): PresenceOperationResult {
            if (failRevoke) return PresenceOperationResult.Failed
            revoked += address
            return PresenceOperationResult.Success
        }
    }

    /** Total framework calls made - the idempotency probe. */
    private fun FakeApi.calls(): Int = started.size + stopped.size + revoked.size

    private fun bleSource(
        id: String,
        address: String,
        watchPresence: Boolean = true,
        autoSync: Boolean = true,
    ) = ConnectedSource(
        id = id,
        sourceTypeId = "omron-ble",
        name = "OMRON $id",
        address = address,
        syncMode = SyncMode.CURRENT,
        autoSync = autoSync,
        watchPresence = watchPresence,
        createdAt = 1L,
    )

    // ------------------------------------------------------------------ //
    //  sync                                                              //
    // ------------------------------------------------------------------ //

    @Test
    fun `sync starts observation only for sources not yet observed`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)

        controller.sync(listOf(bleSource("one", "AA:00:00:00:00:01")))

        assertEquals(listOf("AA:00:00:00:00:01"), api.started)

        // A second source appears: only the new address is started.
        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("two", "AA:00:00:00:00:02"),
            )
        )

        assertEquals(listOf("AA:00:00:00:00:01", "AA:00:00:00:00:02"), api.started)
        assertTrue(api.stopped.isEmpty())
    }

    @Test
    fun `sync stops sources that dropped out of the watched set`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)

        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("two", "AA:00:00:00:00:02"),
            )
        )
        controller.sync(listOf(bleSource("one", "AA:00:00:00:00:01")))

        assertEquals(listOf("AA:00:00:00:00:02"), api.stopped)
        // Both addresses were started by the FIRST sync; the second starts
        // nothing new - one's observation simply survives the reconcile.
        assertEquals(
            listOf("AA:00:00:00:00:01", "AA:00:00:00:00:02"),
            api.started,
        )
    }

    @Test
    fun `sync reports unobservable sources by id and keeps the others observed`() {
        val api = FakeApi()
        api.failStartFor += "AA:00:00:00:00:02"
        val controller = PresenceWatchController(api)

        val result = controller.sync(
            listOf(
                bleSource("ok", "AA:00:00:00:00:01"),
                bleSource("gone", "AA:00:00:00:00:02"),
            )
        )

        // The association the user removed in system settings cannot be
        // observed - reported, not thrown; the healthy source stays observed.
        assertEquals(listOf("gone"), result.unobservable)
        assertEquals(listOf("AA:00:00:00:00:01"), api.started)
    }

    @Test
    fun `a second sync with the same set makes no framework call`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        val watched = listOf(
            bleSource("one", "AA:00:00:00:00:01"),
            bleSource("two", "AA:00:00:00:00:02"),
        )

        controller.sync(watched)
        val callsAfterFirst = api.calls()

        controller.sync(watched)

        assertEquals(callsAfterFirst, api.calls())
    }

    @Test
    fun `an unobservable source is retried by the next sync`() {
        val api = FakeApi()
        api.failStartFor += "AA:00:00:00:00:01"
        val controller = PresenceWatchController(api)
        val watched = listOf(bleSource("one", "AA:00:00:00:00:01"))

        controller.sync(watched)
        api.failStartFor.clear()

        controller.sync(watched)

        assertEquals(listOf("AA:00:00:00:00:01"), api.started)
    }

    // ------------------------------------------------------------------ //
    //  stop and forget                                                   //
    // ------------------------------------------------------------------ //

    @Test
    fun `stop stops observing the source's address`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        controller.sync(listOf(bleSource("one", "AA:00:00:00:00:01")))

        controller.stop(bleSource("one", "AA:00:00:00:00:01"))

        assertEquals(listOf("AA:00:00:00:00:01"), api.stopped)
        // A stopped address is observed again by the next sync that wants it.
        controller.sync(listOf(bleSource("one", "AA:00:00:00:00:01")))
        assertEquals(listOf("AA:00:00:00:00:01", "AA:00:00:00:00:01"), api.started)
    }

    @Test
    fun `forget stops the observation and revokes the association`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        controller.sync(listOf(bleSource("one", "AA:00:00:00:00:01")))

        controller.forget(bleSource("one", "AA:00:00:00:00:01"))

        assertEquals(listOf("AA:00:00:00:00:01"), api.stopped)
        assertEquals(listOf("AA:00:00:00:00:01"), api.revoked)
    }

    @Test
    fun `a failing revoke does not throw`() {
        val api = FakeApi()
        api.failRevoke = true
        val controller = PresenceWatchController(api)
        controller.sync(listOf(bleSource("one", "AA:00:00:00:00:01")))

        // The system refusing the revoke is survivable: the row is gone, the
        // observation is stopped, nothing escapes.
        controller.forget(bleSource("one", "AA:00:00:00:00:01"))

        assertEquals(listOf("AA:00:00:00:00:01"), api.stopped)
        assertTrue(api.revoked.isEmpty())
    }

    @Test
    fun `forget without a prior sync still stops and revokes`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)

        // The address may be observed by an earlier process; forget makes
        // sure it is stopped and the association revoked either way.
        controller.forget(bleSource("one", "AA:00:00:00:00:01"))

        assertEquals(listOf("AA:00:00:00:00:01"), api.stopped)
        assertEquals(listOf("AA:00:00:00:00:01"), api.revoked)
    }

    // ------------------------------------------------------------------ //
    //  The shared-address edge                                           //
    // ------------------------------------------------------------------ //

    @Test
    fun `two sources with one address are observed once`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)

        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("twin", "AA:00:00:00:00:01"),
            )
        )

        assertEquals(listOf("AA:00:00:00:00:01"), api.started)
    }

    @Test
    fun `dropping one of two same-address sources keeps the observation`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("twin", "AA:00:00:00:00:01"),
            )
        )

        controller.sync(listOf(bleSource("twin", "AA:00:00:00:00:01")))

        assertTrue(api.stopped.isEmpty())
    }

    @Test
    fun `dropping both same-address sources stops the observation`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("twin", "AA:00:00:00:00:01"),
            )
        )

        controller.sync(emptyList())

        assertEquals(listOf("AA:00:00:00:00:01"), api.stopped)
    }

    @Test
    fun `stop on one of two same-address sources does not stop the twin's observation`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("twin", "AA:00:00:00:00:01"),
            )
        )

        controller.stop(bleSource("one", "AA:00:00:00:00:01"))

        assertTrue(api.stopped.isEmpty())
    }

    @Test
    fun `forget on one of two same-address sources keeps the twin's association`() {
        val api = FakeApi()
        val controller = PresenceWatchController(api)
        controller.sync(
            listOf(
                bleSource("one", "AA:00:00:00:00:01"),
                bleSource("twin", "AA:00:00:00:00:01"),
            )
        )

        // Revoking would kill the twin's association too - the guard applies
        // to forget as well.
        controller.forget(bleSource("one", "AA:00:00:00:00:01"))

        assertTrue(api.stopped.isEmpty())
        assertTrue(api.revoked.isEmpty())
    }
}
