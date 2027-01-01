package com.zamotkin.extrahealthgarmin.devices.presence

import com.zamotkin.extrahealthgarmin.devices.store.ConnectedSource

/**
 * Reconciles what the system observes with what the store says should be
 * observed (epic tefal2garmin-w48, task w48.2). Pure orchestration over
 * [CompanionPresenceApi] - no Android types, no framework calls of its own,
 * so the whole lifecycle is JVM-testable against a fake seam.
 *
 *  - [sync] makes the observed set equal the watched set: addresses that
 *    appeared get [CompanionPresenceApi.startObserving], addresses that
 *    dropped out get [CompanionPresenceApi.stopObserving], and the sources
 *    whose address could not be observed (the association was revoked in
 *    system settings while the flag stayed on, the API 36 id could not be
 *    resolved) come back in [SyncResult.unobservable] BY SOURCE ID - the
 *    settings task (w48.3) renders them as "watch off with an explanation"
 *    instead of a crash.
 *  - [stop] stops one source's observation.
 *  - [forget] (source removal) stops the observation AND revokes the
 *    association, so the next pairing of the same monitor starts clean -
 *    the presence twin of the bond removal the remove flow already does.
 *
 * Idempotent by construction: the controller remembers what it has asked
 * the system to observe (per normalized address), so a second [sync] with
 * the same set makes no framework call at all, and re-asking an
 * already-observed address after a process restart is a harmless no-op
 * framework-side (AOSP: "already being observed. No-op.").
 *
 * Thread note (task w48.6, fix 4): re-arms call [sync] from a background
 * dispatcher while the SourcesViewModel hooks call [stop]/[forget] on the
 * main thread, so every method takes the internal state lock - the two
 * maps are never mutated concurrently. [sync] stays synchronous (callers
 * that need its result get it); the re-arm-level serialization lives in
 * [PresenceWatchRearm]'s mutex.
 *
 * The shared-address edge: two stored sources may carry one address (the
 * store does not forbid it); it is observed ONCE, and stopping or
 * forgetting one of them leaves the observation (and, for forget, the
 * association) alone while the other still wants it. The guard consults the
 * last synced watched set - after any store change outside [sync], the next
 * [sync] reconciles whatever it got wrong.
 *
 * None of the seam's results are ever thrown back: a failed stop is retried
 * by the next [sync] (the address stays tracked), a failed revoke is logged
 * by the seam and forgotten (epic RB5's "removing the source revokes the
 * association" is best-effort on a dead system service, like the bond
 * removal next to it).
 */
class PresenceWatchController(
    private val api: CompanionPresenceApi,
) {

    /** [unobservable]: ids of the watched sources that could not be observed. */
    data class SyncResult(val unobservable: List<String>)

    /**
     * Guards the two maps below: re-arms run sync on a background
     * dispatcher while stop/forget arrive on the main thread.
     */
    private val stateLock = Any()

    /** Normalized addresses this controller has asked the system to observe. */
    private val observedAddresses = mutableSetOf<String>()

    /** The last synced watched set: normalized address -> the source ids wanting it. */
    private val watchersByAddress = mutableMapOf<String, MutableSet<String>>()

    /**
     * Makes the observed set equal to the watched set and reports the
     * sources that could not be observed.
     */
    fun sync(watched: List<ConnectedSource>): SyncResult = synchronized(stateLock) {
        // Rebuild the watched map first: the address a source dropped is not
        // known to be still wanted by anyone else.
        watchersByAddress.clear()
        watched.forEach { source ->
            val address = source.address ?: return@forEach
            watchersByAddress.getOrPut(normalize(address)) { mutableSetOf() }
                .add(source.id)
        }
        val targets = watchersAddresses()

        // Stop what is tracked but no longer wanted. A FAILED stop keeps the
        // address tracked, so the next sync retries it.
        observedAddresses.toList().forEach { address ->
            if (address !in targets) stopAddress(address)
        }

        // Start what is wanted but not tracked; collect the ids it failed for.
        val unobservable = mutableListOf<String>()
        watched.forEach { source ->
            val address = source.address ?: return@forEach
            val normalized = normalize(address)
            if (normalized in observedAddresses) return@forEach
            when (api.startObserving(normalized)) {
                PresenceOperationResult.Success -> observedAddresses += normalized
                else -> unobservable += source.id
            }
        }
        SyncResult(unobservable)
    }

    /**
     * Stops observing [source]'s address - unless another watched source
     * still wants the same address (the shared-address edge).
     */
    fun stop(source: ConnectedSource) {
        synchronized(stateLock) { forgetInternal(source, revoke = false) }
    }

    /**
     * Stops observing [source]'s address and revokes its association -
     * unless another watched source still wants the same address (revoking
     * would kill that source's watch too).
     */
    fun forget(source: ConnectedSource) {
        synchronized(stateLock) { forgetInternal(source, revoke = true) }
    }

    // ------------------------------------------------------------------ //
    //  Internals                                                          //
    // ------------------------------------------------------------------ //

    private fun watchersAddresses(): Set<String> = watchersByAddress.keys.toSet()

    private fun forgetInternal(source: ConnectedSource, revoke: Boolean) {
        val raw = source.address ?: return
        val address = normalize(raw)

        // Drop the departing source from the watched map; if any OTHER
        // watcher still wants the address, leave the observation be.
        val watchers = watchersByAddress[address]
        watchers?.remove(source.id)
        if (!watchers.isNullOrEmpty()) return

        stopAddress(address)
        if (revoke) {
            api.revokeAssociation(address)
        }
    }

    /** Stops one address and untracks it only when the stop stuck. */
    private fun stopAddress(address: String) {
        when (api.stopObserving(address)) {
            PresenceOperationResult.Success -> observedAddresses -= address
            // Not associated: nothing can be observed for it - untracked.
            PresenceOperationResult.NotAssociated -> observedAddresses -= address
            // A failed stop keeps the address tracked for the next retry.
            is PresenceOperationResult.Failed -> Unit
        }
    }

    private fun normalize(address: String): String =
        SystemCompanionPresenceApi.normalize(address)
}
