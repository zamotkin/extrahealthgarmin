package com.zamotkin.extrahealthgarmin.update

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * What the self-update remembers across process deaths and check
 * intervals. A null [lastCheckEpochMs] means never checked; a null
 * [pending] means nothing is waiting for the user or for the system.
 * [lastError] is the last silent automatic failure, kept for diagnostics -
 * a constant name, never a system exception's message (R7).
 */
interface AppUpdateStore {

    /** Whether checks and installs may happen by themselves; true when never set. */
    var autoUpdates: Boolean

    /** When the last automatic check ran; null clears. */
    var lastCheckEpochMs: Long?

    /** When a rate-limited feed may be asked again; 0 when never set. */
    var notBeforeEpochMs: Long

    /** The release the app is working on; null clears. */
    var pending: AppRelease?

    /** Why the last automatic pass failed; null clears. */
    var lastError: String?

    /**
     * The tag of the release whose install the system refused for good
     * (security review of 3.5.0): the automatic path skips that release -
     * no announcement, no download - until a newer one appears or the user's
     * own retry installs it; a manual check still offers it. Null clears.
     */
    var failedTag: String?
}

/**
 * The production [AppUpdateStore] over the "app-update" preferences file.
 * [pending] travels as [AppReleaseCodec] JSON; a value the codec cannot
 * read back completely reads as null (the next check re-fills it).
 */
class SharedPreferencesUpdateStore(context: Context) : AppUpdateStore {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override var autoUpdates: Boolean
        get() = preferences.getBoolean(KEY_AUTO_UPDATES, true)
        set(value) = write { putBoolean(KEY_AUTO_UPDATES, value) }

    override var lastCheckEpochMs: Long?
        get() = if (preferences.contains(KEY_LAST_CHECK)) preferences.getLong(KEY_LAST_CHECK, 0L) else null
        set(value) = write { if (value == null) remove(KEY_LAST_CHECK) else putLong(KEY_LAST_CHECK, value) }

    override var notBeforeEpochMs: Long
        get() = preferences.getLong(KEY_NOT_BEFORE, 0L)
        set(value) = write { putLong(KEY_NOT_BEFORE, value) }

    override var pending: AppRelease?
        get() = preferences.getString(KEY_PENDING, null)?.let(AppReleaseCodec::fromJson)
        set(value) = write { if (value == null) remove(KEY_PENDING) else putString(KEY_PENDING, AppReleaseCodec.toJson(value)) }

    override var lastError: String?
        get() = if (preferences.contains(KEY_LAST_ERROR)) preferences.getString(KEY_LAST_ERROR, null) else null
        set(value) = write { if (value == null) remove(KEY_LAST_ERROR) else putString(KEY_LAST_ERROR, value) }

    override var failedTag: String?
        get() = if (preferences.contains(KEY_FAILED_TAG)) preferences.getString(KEY_FAILED_TAG, null) else null
        set(value) = write { if (value == null) remove(KEY_FAILED_TAG) else putString(KEY_FAILED_TAG, value) }

    /** One `apply()` per change: the file is small and a lost write only costs a re-check. */
    private fun write(change: SharedPreferences.Editor.() -> Unit) {
        preferences.edit(action = change)
    }

    private companion object {
        private const val PREFERENCES_NAME = "app-update"
        private const val KEY_AUTO_UPDATES = "auto-updates"
        private const val KEY_LAST_CHECK = "last-check-epoch-ms"
        private const val KEY_NOT_BEFORE = "not-before-epoch-ms"
        private const val KEY_PENDING = "pending-release"
        private const val KEY_LAST_ERROR = "last-error"
        private const val KEY_FAILED_TAG = "failed-tag"
    }
}
