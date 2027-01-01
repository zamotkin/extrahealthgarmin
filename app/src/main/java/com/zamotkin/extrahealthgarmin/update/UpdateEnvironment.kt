package com.zamotkin.extrahealthgarmin.update

import android.app.ActivityManager
import android.content.Context
import android.util.Log

/**
 * What the controller needs to know about the app's surroundings (epic
 * "Self-update from GitHub Releases", R5): whether the user allowed this
 * app to install packages, and whether the app is in the foreground right
 * now. The automatic install path requires the first and forbids the
 * second; [AndroidUpdateEnvironment] is the production implementation.
 */
interface UpdateEnvironment {

    /** The user allowed this app to install packages. */
    fun canInstallPackages(): Boolean

    /** The app has a visible activity right now. */
    fun isAppInForeground(): Boolean
}

/**
 * The production [UpdateEnvironment]: `canRequestPackageInstalls()` and
 * the process's own importance. Both answer the safe way when the system
 * does not cooperate: no permission means "not allowed", and an unreadable
 * process state counts as foreground, so an unsure answer never installs
 * by itself.
 */
class AndroidUpdateEnvironment(context: Context) : UpdateEnvironment {

    private val appContext: Context = context.applicationContext

    override fun canInstallPackages(): Boolean = try {
        appContext.packageManager.canRequestPackageInstalls()
    } catch (e: Exception) {
        Log.w(TAG, "Install permission could not be read: ${e.javaClass.simpleName}")
        false
    }

    override fun isAppInForeground(): Boolean = try {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    } catch (e: Exception) {
        Log.w(TAG, "Process state could not be read: ${e.javaClass.simpleName}")
        true
    }

    private companion object {
        private const val TAG = "AndroidUpdateEnvironment"
    }
}
