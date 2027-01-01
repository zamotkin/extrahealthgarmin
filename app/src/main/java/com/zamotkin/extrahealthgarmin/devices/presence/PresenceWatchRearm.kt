package com.zamotkin.extrahealthgarmin.devices.presence

import android.content.Context
import android.util.Log
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring

/**
 * Re-arms the presence watch: runs the policy chain (availability ->
 * watched rows from the shared store -> [PresenceWatchController.sync])
 * wherever RB5 demands it - app start
 * ([com.zamotkin.extrahealthgarmin.ExtraHealthApplication.onCreate]) and,
 * through [PresenceWatchRearmReceiver], after a reboot or an app update.
 *
 * Why the receiver exists at all (AOSP evidence, task w48.2): on Android 12
 * (API 31-32) the observation flag lives in the persisted association, but
 * `persistAssociations` only writes it for PROFILE-BEARING associations
 * (android12-release CompanionDeviceManagerService.java, the
 * `getDeviceProfile() != null` guard around the notify-device-nearby
 * attribute) - ours is a plain MAC-filter association, so its observation
 * is silently lost across a reboot and must be re-asked. Android 13+ write
 * the flag unconditionally (PersistentDataStore / AssociationDiskStore,
 * `notify_device_nearby`) and restart the scan from disk at boot, so the
 * receiver's sync there is an idempotent no-op the framework itself
 * absorbs ("already being observed. No-op.").
 *
 * NEVER THROWS: a failed re-arm costs the watch until the next trigger;
 * a thrown exception at Application.onCreate or in the boot receiver costs
 * the app. Every default collaborator is injectable so the JVM tests can
 * drive the chain without Android (PresenceWatchRearmTest).
 */
object PresenceWatchRearm {

    private const val TAG = "PresenceWatchRearm"

    private val lock = Any()

    @Volatile
    private var cachedController: PresenceWatchController? = null

    /**
     * The process-wide controller - memoized like
     * [HealthSyncWiring.connectedSourceStore], so app start, the boot
     * receiver and the SourcesViewModel hooks share one tracked set
     * (a second instance would re-ask the framework what the first already
     * observes - harmless, but pointlessly chatty).
     */
    fun controller(context: Context): PresenceWatchController =
        cachedController ?: synchronized(lock) {
            cachedController ?: PresenceWatchController(
                SystemCompanionPresenceApi(context.applicationContext)
            ).also { cachedController = it }
        }

    /**
     * Runs one re-arm; swallows everything - the availability gate, the
     * store read, the policy and the controller sync all run inside the
     * try. The parameters exist for the JVM tests; production callers pass
     * nothing.
     */
    fun rearm(
        context: Context,
        availability: (Context) -> Boolean = PresenceWatchAvailability::isSupported,
        watched: (Context) -> List<ConnectedSource> = { app ->
            PresenceWatchPolicy.watched(
                HealthSyncWiring.connectedSourceStore(app).load(),
                available = true,
            )
        },
        controller: (Context) -> PresenceWatchController = ::controller,
    ) {
        try {
            val app = context.applicationContext ?: context
            if (!availability(app)) return
            val result = controller(app).sync(watched(app))
            if (result.unobservable.isNotEmpty()) {
                // Count only: the ids are UUIDs, but a count is all the log
                // needs, and epic tefal2garmin-gar keeps logs lean.
                Log.w(TAG, "Presence watch: ${result.unobservable.size} source(s) unobservable")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Presence watch re-arm failed: ${e.javaClass.simpleName}")
        }
    }
}
