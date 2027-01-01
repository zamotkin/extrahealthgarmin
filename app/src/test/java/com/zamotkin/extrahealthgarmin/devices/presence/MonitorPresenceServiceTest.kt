package com.zamotkin.extrahealthgarmin.devices.presence

import android.companion.AssociationInfo
import android.companion.DevicePresenceEvent
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pins [MonitorPresenceService] (epic tefal2garmin-w48, task w48.1) on the
 * plain JVM: EVERY "appeared" callback shape the system has ever used (the
 * API 31-32 String overload, the API 33-35 [AssociationInfo] overload, the
 * API 36+ [DevicePresenceEvent]) schedules exactly one pass through the
 * companion seam and returns; disappear/disconnect events schedule
 * nothing; and two appearances in a row ask the scheduler twice (collapsing
 * them into one pass is the scheduler's unique-work job, not the service's).
 *
 * Harness notes (returnDefaultValues, no Robolectric, no class-mocking -
 * the inline mock maker cannot instrument android.jar classes on the
 * current JDK): the service is a plain instance against the stubbed
 * android.jar, and the event payloads are framework instances built with
 * their public constructors, whose stubbed methods answer JVM defaults.
 * That makes [DevicePresenceEvent.getEvent] answer 0 -
 * [DevicePresenceEvent.EVENT_BLE_APPEARED] - for any constructed event, so
 * the disappeared/unknown callback branches are pinned through the pure
 * [MonitorPresenceService.isPresenceAppeared] decision table the callback
 * consults, plus the appeared shape end-to-end. No payload (not even the
 * device address) is ever read by the callbacks.
 */
class MonitorPresenceServiceTest {

    private var scheduled = 0
    private val service = MonitorPresenceService()
    private lateinit var originalScheduler: (Context) -> Unit

    @Before
    fun countSchedulesThroughTheSeam() {
        originalScheduler = MonitorPresenceService.scheduler
        MonitorPresenceService.scheduler = { scheduled++ }
    }

    @After
    fun restoreTheProductionScheduler() {
        MonitorPresenceService.scheduler = originalScheduler
    }

    // ------------------------------------------------------------------ //
    //  Every appeared shape schedules exactly once                       //
    // ------------------------------------------------------------------ //

    /**
     * A bare [AssociationInfo] for the JVM harness: the SDK stub keeps
     * only a package-private no-arg constructor (and strips the static
     * initializers that would populate CREATOR), so the instance comes
     * from reflection. Its methods answer stub defaults, which the
     * callback never reads anyway.
     */
    private fun newAssociationInfo(): AssociationInfo =
        AssociationInfo::class.java.getDeclaredConstructor()
            .apply { isAccessible = true }
            .newInstance()

    @Test
    fun `appeared by address schedules one pass`() {
        service.onDeviceAppeared("AA:BB:CC:DD:EE:FF")

        assertEquals(1, scheduled)
    }

    @Test
    fun `appeared by association info schedules one pass`() {
        // The stubbed AssociationInfo is a bare framework instance (built
        // reflectively: the SDK stub exposes only a package-private
        // constructor and its static initializers are stripped); the
        // callback ignores the payload - no address is ever read out of it.
        service.onDeviceAppeared(newAssociationInfo())

        assertEquals(1, scheduled)
    }

    @Test
    fun `a ble-appeared presence event schedules one pass`() {
        // The stubbed getEvent() answers 0 == EVENT_BLE_APPEARED.
        service.onDevicePresenceEvent(DevicePresenceEvent(0, 0, null))

        assertEquals(1, scheduled)
    }

    @Test
    fun `two appearances in a row ask the scheduler twice`() {
        // Collapsing a burst into one pass is the scheduler's KEEP policy;
        // the service must forward every appearance it is told about.
        service.onDeviceAppeared("AA:BB:CC:DD:EE:FF")
        service.onDeviceAppeared("AA:BB:CC:DD:EE:FF")

        assertEquals(2, scheduled)
    }

    // ------------------------------------------------------------------ //
    //  The event-type decision table, pinned directly                    //
    // ------------------------------------------------------------------ //

    @Test
    fun `the appeared event types are exactly the three present ones`() {
        assertTrue(MonitorPresenceService.isPresenceAppeared(DevicePresenceEvent.EVENT_BLE_APPEARED))
        assertTrue(MonitorPresenceService.isPresenceAppeared(DevicePresenceEvent.EVENT_BT_CONNECTED))
        assertTrue(MonitorPresenceService.isPresenceAppeared(DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED))
    }

    @Test
    fun `disappeared disconnected and unknown event types are not appearances`() {
        assertFalse(MonitorPresenceService.isPresenceAppeared(DevicePresenceEvent.EVENT_BLE_DISAPPEARED))
        assertFalse(MonitorPresenceService.isPresenceAppeared(DevicePresenceEvent.EVENT_BT_DISCONNECTED))
        assertFalse(MonitorPresenceService.isPresenceAppeared(DevicePresenceEvent.EVENT_SELF_MANAGED_DISAPPEARED))
        assertFalse(MonitorPresenceService.isPresenceAppeared(99))
    }
}
