package com.zamotkin.extrahealthgarmin.update

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.net.toUri
import com.zamotkin.extrahealthgarmin.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import java.io.File

/**
 * Manual wiring of the self-update (no DI framework), in the style of
 * `health/HealthSyncFacade` `HealthSyncWiring`: one [AppUpdateController]
 * and one [UpdateInstaller] per process. The controller's lock and the
 * installer's open session are instance state, so the interface, the
 * worker and the status receiver must all go through the same pair - a
 * second controller would download twice, a second installer could not
 * give up the first one's session. Memoized on first call with the
 * APPLICATION context, never an Activity.
 *
 * The distribution switch (R8): [isEnabled] is the `ehg.selfUpdate` Gradle
 * property as `BuildConfig.GITHUB_SELF_UPDATE`, and [updates] answers null
 * when it is off - a Google Play build then has no updater entry point in
 * the interface, the worker phase returns before the updater, and the
 * manifest carries neither permission nor receiver.
 */
object UpdateWiring {

    private const val UPDATES_DIR_NAME = "app-update"

    /** Whether this build carries the self-update: the `ehg.selfUpdate` switch, on by default. */
    fun isEnabled(): Boolean = BuildConfig.GITHUB_SELF_UPDATE

    /**
     * The scope the interface's manual triggers run in (`checkNow`,
     * `userTappedUpdate`, `onPermissionScreenClosed`): one per process,
     * main-dispatched, with a `SupervisorJob` - so a tap-started download
     * survives the composable that started it. A tab switch or a rotation
     * disposes the composition, and in a composition-scoped coroutine the
     * controller's cancellation repair would put the release straight back
     * to `Available`, making the user tap again. Here nothing cancels the
     * trigger but the process; the busy state stays the controller's, which
     * every screen renders from [AppUpdates.state]. Never cancelled, and
     * never throwing: the triggers are the never-throw controller's (R7).
     */
    val manualTriggerScope: CoroutineScope by lazy { MainScope() }

    /** The downloads directory, `cacheDir/app-update`, created on demand. */
    fun updatesDir(context: Context): File =
        File(context.applicationContext.cacheDir, UPDATES_DIR_NAME).also { it.mkdirs() }

    /** The updater as the interface sees it; null in a build with the distribution switch off (R8). */
    fun updates(context: Context): AppUpdates? = if (isEnabled()) controller(context) else null

    fun controller(context: Context): AppUpdateController =
        controller ?: synchronized(this) {
            controller ?: newController(context.applicationContext).also { controller = it }
        }

    /** The same [UpdateInstaller] instance the controller uses. */
    fun installer(context: Context): UpdateInstaller =
        installer ?: synchronized(this) {
            installer ?: PackageInstallerUpdateInstaller(context.applicationContext).also { installer = it }
        }

    /** Android's "allow from this source" screen for this app; the single tap leads here (R5). */
    fun installPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    private fun newController(context: Context): AppUpdateController {
        // One transport for the feed and the download: one connection pool.
        val http = OkHttpUpdateHttp()
        return AppUpdateController(
            checker = AppUpdateChecker(GitHubReleaseFeed(http)) { BuildConfig.VERSION_NAME },
            downloader = ApkDownloader(http),
            installer = installer(context),
            environment = AndroidUpdateEnvironment(context),
            store = SharedPreferencesUpdateStore(context),
            updatesDir = updatesDir(context),
            // A release the app cannot install by itself becomes one
            // notification when notifications are allowed (R6).
            onAnnounced = { UpdateNotifier(context).announce(it) },
            currentVersionName = { BuildConfig.VERSION_NAME }
        )
    }

    @Volatile
    private var controller: AppUpdateController? = null

    @Volatile
    private var installer: UpdateInstaller? = null
}
