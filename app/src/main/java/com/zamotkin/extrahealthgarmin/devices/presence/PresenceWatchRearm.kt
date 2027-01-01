package com.zamotkin.extrahealthgarmin.devices.presence

import android.content.Context
import android.util.Log
import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource
import com.zamotkin.extrahealthgarmin.health.HealthSyncWiring
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Re-arms the presence watch: runs the policy chain (availability ->
 * watched rows from the shared store -> [PresenceWatchController.sync])
 * wherever RB5 demands it - app start
 * ([com.zamotkin.extrahealthgarmin.ExtraHealthApplication.onCreate]) and,
 * through [PresenceWatchRearmReceiver], after a reboot or an app update.
 *
 * OFF THE CALLER'S THREAD (task w48.6, fix 4): the chain - the store file
 * read, the feature and permission checks, and for every watched source
 * the binder calls - runs on [workDispatcher] (Dispatchers.IO), so
 * Application.onCreate returns at once and the boot receiver never
 * blocks its thread; the SourcesViewModel schedules its own controller
 * syncs on an equally injected IO dispatcher (task w48.8) - only its
 * tap-path association query still runs on the caller's thread, by
 * design. Concurrent re-arms
 * serialize on an internal mutex: two quick triggers (app start plus a
 * toggle) take turns instead of interleaving their reads and calls;
 * process death mid-chain loses nothing (the next start or boot re-arms).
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

    /** Serializes re-arm chains: quick successive triggers take turns. */
    private val rearmMutex = Mutex()

    @Volatile
    private var cachedController: PresenceWatchController? = null

    /**
     * The dispatcher the re-arm chain runs on - the seam behind rearm's
     * dispatcher parameter (a var in the style of
     * health/BleBpSyncScheduler.apiLevel): the JVM tests swap it to
     * observe or freeze the scheduling of the chain
     * (ExtraHealthApplicationTest).
     */
    internal var workDispatcher: CoroutineDispatcher = Dispatchers.IO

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
     * Schedules one re-arm on [dispatcher] and returns at once - the chain
     * itself (the availability gate, the store read, the policy and the
     * controller sync) runs inside the coroutine, serialized against other
     * re-arms by the internal mutex, and swallows everything: [onFinished]
     * fires exactly once when the work is over, on success and on failure
     * alike - the boot receiver's pending result hangs off it. The
     * parameters exist for the JVM tests; production callers pass nothing
     * but the context.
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
        dispatcher: CoroutineDispatcher = workDispatcher,
        onFinished: () -> Unit = {},
    ) {
        try {
            CoroutineScope(dispatcher).launch {
                try {
                    rearmMutex.withLock {
                        val app = context.applicationContext ?: context
                        if (!availability(app)) return@withLock
                        val result = controller(app).sync(watched(app))
                        if (result.unobservable.isNotEmpty()) {
                            // Count only: the ids are UUIDs, but a count is
                            // all the log needs, and epic tefal2garmin-gar
                            // keeps logs lean.
                            Log.w(TAG, "Presence watch: ${result.unobservable.size} source(s) unobservable")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Presence watch re-arm failed: ${e.javaClass.simpleName}")
                } finally {
                    finishSafely(onFinished)
                }
            }
        } catch (e: Exception) {
            // The launch itself failed (a broken dispatcher): the contract
            // still holds - nothing thrown, completion still reported.
            Log.w(TAG, "Presence watch re-arm could not start: ${e.javaClass.simpleName}")
            finishSafely(onFinished)
        }
    }

    /** [onFinished] must never throw either - it finishes a pending result. */
    private fun finishSafely(onFinished: () -> Unit) {
        try {
            onFinished()
        } catch (e: Exception) {
            Log.w(TAG, "Presence watch completion callback failed: ${e.javaClass.simpleName}")
        }
    }
}
