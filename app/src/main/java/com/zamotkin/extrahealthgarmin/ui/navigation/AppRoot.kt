package com.zamotkin.extrahealthgarmin.ui.navigation

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.zamotkin.extrahealthgarmin.BuildConfig
import com.zamotkin.extrahealthgarmin.R
import com.zamotkin.extrahealthgarmin.update.UpdateWiring
import com.zamotkin.extrahealthgarmin.ui.MainUiState
import com.zamotkin.extrahealthgarmin.ui.MainViewModel
import com.zamotkin.extrahealthgarmin.ui.screens.devices.AddSourceFlowScreen
import com.zamotkin.extrahealthgarmin.ui.screens.devices.SourceDetailScreen
import com.zamotkin.extrahealthgarmin.ui.screens.home.HomeScreen
import com.zamotkin.extrahealthgarmin.ui.screens.measurements.MeasurementsScreen
import com.zamotkin.extrahealthgarmin.ui.screens.measurements.MeasurementsViewModel
import com.zamotkin.extrahealthgarmin.ui.screens.measurements.MeasurementsViewModelFactory
import com.zamotkin.extrahealthgarmin.ui.screens.settings.SettingsScreen
import com.zamotkin.extrahealthgarmin.ui.updates.AppUpdatePermissionDialog

private const val ROUTE_HOME = "home"
private const val ROUTE_MEASUREMENTS = "measurements"
private const val ROUTE_SETTINGS = "settings"

// Add-source flow + source management: sub-screens of the Settings tab,
// above the bottom bar's own destinations. (Task ui-settings-restructure
// removed the separate sources-list route - each Settings connection row
// opens its source detail directly.)
private const val ROUTE_ADD_SOURCE = "add-source"
private const val SOURCE_DETAIL_ARG = "sourceId"
private const val ROUTE_SOURCE_DETAIL = "source-detail"
private const val ROUTE_SOURCE_DETAIL_PATTERN = "$ROUTE_SOURCE_DETAIL/{$SOURCE_DETAIL_ARG}"

private data class EhgDestination(
    val route: String,
    val labelRes: Int,
    val icon: ImageVector,
)

private val destinations = listOf(
    EhgDestination(ROUTE_HOME, R.string.nav_home, Icons.Filled.Home),
    EhgDestination(ROUTE_MEASUREMENTS, R.string.nav_measurements, Icons.AutoMirrored.Filled.List),
    EhgDestination(ROUTE_SETTINGS, R.string.nav_settings, Icons.Filled.Settings),
)

/**
 * App scaffold (redesign v3, task xlg.1): one Scaffold with the bottom
 * [NavigationBar] (Home / Measurements / Settings, labels always visible)
 * over a three-destination [NavHost] — the single-activity layout every
 * later screen plugs into. The Home tab hosts the migrated weigh-in sync
 * UI; Measurements is the blood-pressure page (task xlg.6).
 *
 * Epic R8 gating (task xlg.6): the Measurements tab renders only while at
 * least one blood-pressure source is connected - [MeasurementsViewModel]
 * owns the state (the shared activity-scoped instance, so the gate and the
 * page always agree), and every navigation change re-reads the store so a
 * source added or removed anywhere shows up on the next tap.
 *
 * The privacy-policy dialog is app-level: the Health Connect
 * permission-usage rationale deep link (and only it) opens it here, over
 * whichever tab is active. So is the Garmin login dialog (task
 * tefal2garmin-app-redesign-v3-xlg.7): it opens from the Settings Garmin
 * group's sign-in entry or a LoginRequired pass, over whichever tab is
 * active - [triggerGarminAuthSpike] is the debug-only live auth spike the
 * relocated service entries keep reachable. So is the updater's permission
 * dialog (epic "Self-update from GitHub Releases", R5): the controller's
 * `NeedsPermission` state opens it over whichever tab is active.
 *
 * The GitHub self-update reaches the screens through one seam (R6/R8):
 * `UpdateWiring.updates` is resolved once here and handed to Home and
 * Settings - null in a build with the distribution switch off, and then
 * no screen shows any updater UI.
 */
@Composable
fun AppRoot(
    viewModel: MainViewModel,
    triggerGarminAuthSpike: () -> Unit,
    privacyDialogVisible: Boolean,
    onPrivacyDialogDismiss: () -> Unit,
) {
    val navController = rememberNavController()
    val application = LocalContext.current.applicationContext as Application
    val measurementsViewModel: MeasurementsViewModel =
        viewModel(factory = MeasurementsViewModelFactory(application))
    val measurementsTabVisible by measurementsViewModel.tabVisible.observeAsState(false)
    val updates = remember { UpdateWiring.updates(application) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    // Every navigation change refreshes the connected-source state: the
    // Measurements tab appears/disappears (R8) the moment a source is added
    // or removed, without observer plumbing in the store.
    LaunchedEffect(currentRoute) { measurementsViewModel.refresh() }

    Scaffold(
        bottomBar = { EhgBottomBar(navController, showMeasurements = measurementsTabVisible) }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = ROUTE_HOME,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            composable(ROUTE_HOME) {
                HomeScreen(
                    viewModel = viewModel,
                    updates = updates,
                    // The update line opens the Settings tab, where the
                    // full "App updates" block lives.
                    onOpenSettings = { navController.navigateTab(ROUTE_SETTINGS) },
                )
            }
            composable(ROUTE_MEASUREMENTS) {
                MeasurementsScreen(viewModel = measurementsViewModel)
            }
            composable(ROUTE_SETTINGS) {
                SettingsScreen(
                    mainViewModel = viewModel,
                    updates = updates,
                    onOpenSourceDetail = { sourceId ->
                        navController.navigate("$ROUTE_SOURCE_DETAIL/$sourceId")
                    },
                    onAddSource = { navController.navigate(ROUTE_ADD_SOURCE) },
                    onTriggerAuthSpike = triggerGarminAuthSpike,
                )
            }
            composable(
                route = ROUTE_SOURCE_DETAIL_PATTERN,
                arguments = listOf(navArgument(SOURCE_DETAIL_ARG) { type = NavType.StringType }),
            ) { entry ->
                SourceDetailScreen(
                    sourceId = entry.arguments?.getString(SOURCE_DETAIL_ARG).orEmpty(),
                    onBack = { navController.navigateUp() },
                    onRemoved = { navController.navigateUp() },
                )
            }
            composable(ROUTE_ADD_SOURCE) {
                AddSourceFlowScreen(
                    onBack = { navController.navigateUp() },
                    onFinished = { navController.popBackStack() },
                )
            }
        }
    }
    // The shared Garmin login dialog (app-level, task xlg.7): the Settings
    // sign-in entry or a LoginRequired pass opens it over whichever tab is
    // active; the visibility state machine is the old Home one unchanged.
    val uiState by viewModel.uiState.observeAsState()
    val s = uiState ?: MainUiState()
    val loginDialog = remember { LoginDialogVisibility() }
    LaunchedEffect(s) { loginDialog.onState(s) }
    if (loginDialog.visible) {
        GarminLoginDialog(
            needsMfa = s.loginNeedsMfa,
            error = s.loginError,
            onSubmit = viewModel::loginToGarmin,
            onDismiss = {
                viewModel.onLoginCancelled()
                loginDialog.onUserDismiss()
            },
        )
    }
    if (privacyDialogVisible) {
        PrivacyPolicyDialog(onDismiss = onPrivacyDialogDismiss)
    }
    // The updater's permission dialog (app-level, like the login dialog):
    // the controller's NeedsPermission state - a tap on Home's line or the
    // Settings block - opens it over whichever tab is active. Composed
    // whenever the build carries the updater, shown only in that state.
    updates?.let { AppUpdatePermissionDialog(updates = it) }
}

@Composable
private fun EhgBottomBar(navController: NavHostController, showMeasurements: Boolean) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    NavigationBar {
        // Epic R8: the Measurements destination leaves the bar while no
        // blood-pressure source is connected - no tab, no BP UI.
        destinations
            .filter { it.route != ROUTE_MEASUREMENTS || showMeasurements }
            .forEach { destination ->
                NavigationBarItem(
                    selected = currentRoute == destination.route,
                    onClick = { navController.navigateTab(destination.route) },
                    icon = { Icon(destination.icon, contentDescription = null) },
                    label = { Text(stringResource(destination.labelRes)) }
                )
            }
    }
}

/** Standard bottom-bar navigation: single instance, state saved and restored. */
private fun NavHostController.navigateTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The paragraphs of the Health Connect rationale, as string resources in
 * reading order: the body always, and the update check's paragraph only in
 * a build that carries the self-updater ([selfUpdate] =
 * `BuildConfig.GITHUB_SELF_UPDATE`) - a Play build never runs that check,
 * so its rationale must not claim it. Pure; the dialog resolves the text.
 */
internal fun privacyPolicyBodyResources(selfUpdate: Boolean): List<Int> =
    listOf(R.string.hc_privacy_policy_body) +
        if (selfUpdate) listOf(R.string.hc_privacy_policy_body_updates) else emptyList()

/**
 * Privacy-policy dialog for the VIEW_PERMISSION_USAGE rationale launch: a
 * plain scrollable text, EN/RU via R.string - [privacyPolicyBodyResources]
 * composed as paragraphs.
 */
@Composable
private fun PrivacyPolicyDialog(onDismiss: () -> Unit) {
    val paragraphs = privacyPolicyBodyResources(BuildConfig.GITHUB_SELF_UPDATE).map { stringResource(it) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hc_privacy_policy_title)) },
        text = {
            Text(
                text = paragraphs.joinToString("\n\n"),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.dialog_ok))
            }
        },
    )
}
