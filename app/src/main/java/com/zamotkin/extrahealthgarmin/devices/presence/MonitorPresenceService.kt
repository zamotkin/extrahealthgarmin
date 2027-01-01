package com.zamotkin.extrahealthgarmin.devices.presence

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.content.Context
import android.os.Build
import com.zamotkin.extrahealthgarmin.health.BleBpSyncScheduler

/**
 * The system's entry point for device-presence events (epic
 * tefal2garmin-w48, task w48.1): Android binds this service when a watched
 * companion device becomes present - the Omron monitor self-advertises
 * right after a measurement, which is exactly the moment a read pass can
 * catch the new readings. Declared in the manifest with the
 * BIND_COMPANION_DEVICE_SERVICE permission and the
 * android.companion.CompanionDeviceService intent action (see
 * [CompanionDeviceService]); the system binds it without the app running.
 *
 * ONE JOB ONLY: schedule a pass and return. AOSP unbinds the service about
 * five seconds after the event, so the callback must never read the
 * monitor here - it hands off to WorkManager
 * ([BleBpSyncScheduler.enqueue]) and returns at once. The pass itself is
 * the existing background BLE read-and-upload pass; no new read protocol
 * lives in this class. No notification, no foreground service.
 *
 * Exactly-once per event across every callback shape the platform has
 * shipped:
 *  - API 31-32: the system calls onDeviceAppeared(String) - overridden
 *    directly;
 *  - API 33-35: the system calls onDeviceAppeared(AssociationInfo),
 *    whose DEFAULT implementation forwards to onDeviceAppeared(String) -
 *    this override does NOT call super, so one event cannot schedule
 *    twice;
 *  - API 36+: the system calls onDevicePresenceEvent(DevicePresenceEvent)
 *    (its default implementation is empty - it does NOT forward to the
 *    older callbacks), which schedules for the three "present" event
 *    types and ignores disappear/disconnect ones.
 * The scheduler's unique-name KEEP policy is the second line of defence:
 * even a hypothetical double schedule collapses into one pass. The event
 * payloads are deliberately never read (not even the device address) -
 * the pass re-selects its sources from the store.
 *
 * The class-level [androidx.annotation.RequiresApi] mirrors who may
 * instantiate it: only the companion-device stack itself, which exists
 * from API 31 - below that the manifest declaration is inert and the
 * class is never loaded.
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
class MonitorPresenceService : CompanionDeviceService() {

    /** API 31-32 shape (deprecated since 33, still the 31-32 transport). */
    override fun onDeviceAppeared(address: String) {
        scheduleRead()
    }

    /** API 33-35 shape; no super call - the default would re-dispatch. */
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        scheduleRead()
    }

    /** API 36+ shape; the default implementation does not dispatch. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.BAKLAVA)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (isPresenceAppeared(event.event)) {
            scheduleRead()
        }
    }

    /**
     * Hands one pass to WorkManager and returns at once. A bound service
     * always carries its application context; the elvis arm only ever
     * fires in the plain-JVM unit tests, where getApplicationContext() is
     * the stubbed null and the service instance itself is the context.
     */
    private fun scheduleRead() {
        scheduler(applicationContext ?: this)
    }

    companion object {
        /**
         * The schedule seam (task w48.1): production hands the context to
         * [BleBpSyncScheduler.enqueue]; MonitorPresenceServiceTest swaps
         * this to count schedules without any WorkManager.
         */
        internal var scheduler: (Context) -> Unit = { context ->
            BleBpSyncScheduler.enqueue(context)
        }

        /**
         * The API 36+ event-type decision table: a device counts as
         * present when it came into BLE range, when the Bluetooth device
         * connected, or when a self-managed device reported itself
         * present; the disappear/disconnect counterparts (and any unknown
         * future value) do not.
         */
        internal fun isPresenceAppeared(eventType: Int): Boolean = when (eventType) {
            DevicePresenceEvent.EVENT_BLE_APPEARED,
            DevicePresenceEvent.EVENT_BT_CONNECTED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED,
            -> true

            else -> false
        }
    }
}
