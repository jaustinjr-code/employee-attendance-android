package com.jaustinjr.employeeattendance

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.jaustinjr.employeeattendance.account.ui.AccountScreen
import com.jaustinjr.employeeattendance.devtools.DevUnlockTapCounter
import com.jaustinjr.employeeattendance.devtools.ui.DeveloperSettingsScreen
import com.jaustinjr.employeeattendance.legal.ui.LegalDocumentScreen
import com.jaustinjr.employeeattendance.location.ui.LocationDetailScreen
import com.jaustinjr.employeeattendance.location.ui.LocationPermissionViewModel
import com.jaustinjr.employeeattendance.location.ui.LocationViewModel
import com.jaustinjr.employeeattendance.location.ui.SettingsScreen
import com.jaustinjr.employeeattendance.location.ui.WorksiteRegistrationScreen
import com.jaustinjr.employeeattendance.location.ui.WorksitesScreen
import com.jaustinjr.employeeattendance.onboarding.ui.OnboardingScreen
import com.jaustinjr.employeeattendance.onboarding.ui.OnboardingViewModel
import com.jaustinjr.employeeattendance.statusupdate.StatusUpdateIntents
import com.jaustinjr.employeeattendance.statusupdate.StatusUpdateRequest
import com.jaustinjr.employeeattendance.statusupdate.history.ui.StatusUpdateDetailScreen
import com.jaustinjr.employeeattendance.statusupdate.history.ui.StatusUpdateEditScreen
import com.jaustinjr.employeeattendance.statusupdate.ui.StatusUpdateOverlayHost
import com.jaustinjr.employeeattendance.ui.attendance.AttendanceScreen
import com.jaustinjr.employeeattendance.ui.main.AppNavGraph
import com.jaustinjr.employeeattendance.ui.main.AppNavTransitions
import com.jaustinjr.employeeattendance.ui.main.MainAppBar
import com.jaustinjr.employeeattendance.ui.main.MainBottomBar
import com.jaustinjr.employeeattendance.ui.main.destinationOrRoot
import com.jaustinjr.employeeattendance.ui.main.navigateToTab
import com.jaustinjr.employeeattendance.ui.main.OnboardingGate
import com.jaustinjr.employeeattendance.ui.main.selectTab
import com.jaustinjr.employeeattendance.ui.main.SplashGate
import com.jaustinjr.employeeattendance.ui.reports.ReportsScreen
import com.jaustinjr.employeeattendance.ui.splash.BrandSplash
import com.jaustinjr.employeeattendance.ui.splash.SplashTiming
import com.jaustinjr.employeeattendance.ui.main.StartupGate
import com.jaustinjr.employeeattendance.ui.main.appBarTitleResFor
import com.jaustinjr.employeeattendance.ui.main.isChildDestination
import com.jaustinjr.employeeattendance.ui.main.UpInterceptor
import com.jaustinjr.employeeattendance.ui.main.performUp
import com.jaustinjr.employeeattendance.ui.main.updateInterceptor
import com.jaustinjr.employeeattendance.ui.theme.EmployeeAttendanceTheme
import kotlinx.serialization.Serializable

@Serializable
object Attendance

@Serializable
object Reports

@Serializable
object LocationDetail

@Serializable
object Worksites

@Serializable
object WorksiteRegistration

@Serializable
object Settings

/** The user's account: their display name and past status updates. */
@Serializable
object Account

/** One past status update, read-only. [clockOutId] names the shift it belongs to. */
@Serializable
data class StatusUpdateDetail(val clockOutId: String)

/** Editing one past status update. [clockOutId] names the shift it belongs to. */
@Serializable
data class StatusUpdateEdit(val clockOutId: String)

/** One legal document. [documentId] is a [com.jaustinjr.employeeattendance.legal.LegalDocument.id]. */
@Serializable
data class LegalDocumentDetail(val documentId: String)

/**
 * Developer settings. Registered as a destination only in debug builds, and reachable only through
 * the hidden five-tap gesture on the attendance app bar title.
 */
@Serializable
object DeveloperSettings

class MainActivity : ComponentActivity() {

    // A notification tap's Status Update request, captured here rather than read from `intent`
    // directly in composition: a Factory can't be constructed before StartupGate opens (see the
    // comment below), so the request has to wait outside Compose until then. Populated only on a
    // fresh intent (`onCreate` with no saved state, or `onNewIntent`) and cleared once
    // StatusUpdateOverlayHost consumes it, so a later configuration change does not reopen it —
    // on a config change, `onCreate` runs again but with `savedInstanceState != null`, so this
    // stays at its default `null`.
    private var pendingStatusUpdateRequest by mutableStateOf<StatusUpdateRequest?>(null)

    // Whether the system splash is off screen, so BrandSplash can start: until then it is drawn
    // underneath, and animating there would play the wordmark where no one can see it.
    private var systemSplashGone by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Before super.onCreate: swaps the launch theme (Theme.EmployeeAttendance.Starting) for the
        // app theme. The system splash plays the animated icon; BrandSplash below continues from
        // its last frame.
        installSplashScreen().setOnExitAnimationListener { provider ->
            // The system removes its splash as soon as the first frame is ready, which on a warm
            // start is mid-animation. Hold it until the icon animation has played; then drop it with
            // no exit animation, since BrandSplash is already drawing the same frame underneath.
            val remaining = SplashTiming.remainingIconAnimationMillis(
                iconAnimationStartMillis = provider.iconAnimationStartMillis,
                iconAnimationDurationMillis = provider.iconAnimationDurationMillis,
                nowEpochMillis = System.currentTimeMillis(),
            )
            provider.view.postDelayed(
                {
                    provider.remove()
                    systemSplashGone = true
                },
                remaining,
            )
        }
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            systemSplashGone = true
        } else {
            // A launch the system shows no splash for never calls the exit listener; don't leave
            // BrandSplash waiting on it.
            window.decorView.postDelayed(
                { systemSplashGone = true },
                SplashTiming.SYSTEM_SPLASH_FALLBACK_MILLIS,
            )
        }
        enableEdgeToEdge()
        val application = application as EmployeeAttendanceApplication
        // Only on a fresh launch: after recreation the restored back stack already says where the
        // user is, and re-applying the extra would yank them back to Reports.
        val openReportsOnStart =
            savedInstanceState == null && intent?.getStringExtra(EXTRA_START_TAB) == TAB_REPORTS
        if (savedInstanceState == null) {
            pendingStatusUpdateRequest = StatusUpdateIntents.consumeRequest(intent)
        }
        // The in-app half of the launch sequence plays only when the system splash did: on a
        // fresh launch, not when the activity is recreated.
        val playBrandSplash = savedInstanceState == null
        setContent {
            EmployeeAttendanceTheme {
                // Gate every ViewModel construction on startup wiring being finished (issue #58).
                //
                // The factories below read EncryptedSharedPreferences-backed repositories out of
                // the container. On a cold start those are still being built on an IO worker, and
                // because the container's fields are SYNCHRONIZED `by lazy`, touching one here
                // would block the main thread on a monitor held by that worker — main is
                // priority-boosted and the IO worker is not, so the stall can outlast simply doing
                // the work inline. A Factory cannot suspend, so the wait happens above them, where
                // it costs a rendered frame rather than a blocked one.
                //
                // startupComplete flips on any terminal state of the startup job, failure included,
                // so this cannot strand the user on a loading screen.
                val started by application.startupComplete.collectAsStateWithLifecycle()
                // BrandSplash waits for `started` before handing off, so on a fresh launch the
                // StartupGate below is already open by the time it composes. It still guards a
                // recreated activity, which skips the splash.
                //
                // Deliberately `remember`, not `rememberSaveable`: a saved `true` would replay
                // steps 5-6 after a rotation or process death mid-splash, with no system splash
                // beneath it. Recreation re-reads `playBrandSplash`, which is false then.
                var showSplash by remember { mutableStateOf(playBrandSplash) }
                SplashGate(
                    showSplash = showSplash,
                    splash = {
                        BrandSplash(
                            begin = systemSplashGone,
                            ready = started,
                            onFinished = { showSplash = false },
                        )
                    },
                ) {
                    StartupGate(started) {
                        // First launch shows the onboarding carousel in place of the app. Built
                        // inside the startup gate like every other factory:
                        // OnboardingViewModel.Factory reads an EncryptedSharedPreferences-backed
                        // store that startup forces beforehand.
                        val onboardingViewModel: OnboardingViewModel =
                            viewModel(factory = OnboardingViewModel.Factory)
                        val showOnboarding by
                            onboardingViewModel.showOnboarding.collectAsStateWithLifecycle()
                        OnboardingGate(
                            showOnboarding = showOnboarding,
                            onboarding = {
                                OnboardingScreen(onFinished = onboardingViewModel::complete)
                            },
                        ) {
                            MainContent(openReportsOnStart)
                        }
                    }
                }
            }
        }
    }

    /**
     * The app itself: chrome, navigation, and the Status Update overlay. Composed only once both
     * [StartupGate] and [OnboardingGate] have opened — so not at all while the onboarding
     * carousel is showing, which keeps the location ViewModels and the attendance screen's
     * location-permission prompt from starting behind it. A notification deep link is not lost
     * meanwhile: [openReportsOnStart] and [pendingStatusUpdateRequest] are only read from here.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun MainContent(openReportsOnStart: Boolean) {
        val navController = rememberNavController()

        // The title is derived from the back stack, not pushed by each screen. See
        // appBarTitleResFor: the app bar sits outside the NavHost, and predictive back
        // keeps two destinations composed at once, so a push-based title depends on the
        // ordering of two screens' side effects and can end up showing the screen the
        // user just left.
        val currentEntry by navController.currentBackStackEntryAsState()
        val currentRoute = currentEntry?.destination?.route
        val appBarTitle = stringResource(appBarTitleResFor(currentRoute))

        // Attendance is the root; every other destination is a child of it. The app bar
        // shows an up button on children and the account affordance on the root, from
        // the same single source of truth as the title.
        val showUpButton = isChildDestination(currentRoute)

        // The developer-settings unlock. Offered only on the attendance destination —
        // the root, which is no longer the only destination without an up button now
        // that Reports is a tab — and only in a debug build. In release `onTitleClick`
        // stays null and the title is an ordinary, non-interactive label.
        val onAttendance = destinationOrRoot(currentRoute) == AppNavGraph.root
        //
        // The countdown toast is not decoration: without it the gesture gives no sign
        // it is working, so someone tapping deliberately pauses between taps, silently
        // restarts the run, and concludes the feature is broken. See
        // DevUnlockTapCounter's note on the window.
        val devTapCounter = remember { DevUnlockTapCounter() }
        val context = LocalContext.current
        // Resolved in composition rather than in the click lambda: reading resources
        // off LocalContext there survives lint but not a configuration change, so the
        // strings would go stale after a locale switch.
        val unlockedMessage = stringResource(R.string.dev_unlock_opened)
        val progressMessages =
            (1..DevUnlockTapCounter.FEEDBACK_THRESHOLD_TAPS).map { taps ->
                pluralStringResource(R.plurals.dev_unlock_progress, taps, taps)
            }
        val onTitleClick: (() -> Unit)? =
            if (BuildConfig.DEBUG && onAttendance) {
                {
                    // elapsedRealtime, not wall clock: the run must not be broken (or
                    // spuriously extended) by a clock change mid-gesture.
                    if (devTapCounter.onTap(SystemClock.elapsedRealtime())) {
                        Toast.makeText(context, unlockedMessage, Toast.LENGTH_SHORT)
                            .show()
                        navController.navigate(DeveloperSettings)
                    } else if (devTapCounter.shouldShowProgress) {
                        val remaining = devTapCounter.remainingTaps
                        Toast.makeText(
                            context,
                            progressMessages[remaining - 1],
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            } else {
                null
            }

        // Leaving the attendance screen abandons a half-finished run, so taps from an
        // earlier visit can't combine with later ones into an accidental unlock.
        LaunchedEffect(onAttendance) {
            if (!onAttendance) devTapCounter.reset()
        }

        // Consumed once, and saved so a rotation before it runs does not lose it.
        var pendingOpenReports by rememberSaveable { mutableStateOf(openReportsOnStart) }

        // Up normally pops the back stack directly. The status update editor is the one
        // screen that needs to confirm before leaving, so it registers an
        // UpInterceptor here as soon as it composes and clears it again on dispose.
        // performUp checks the interceptor's own entryId against the current back
        // stack entry before invoking it, so a registration left behind by a screen
        // that's mid-exit (still composed, no longer current) is ignored rather than
        // acted on. Writes go through updateInterceptor rather than a raw assignment,
        // for the same reason on the write side: without it, a departing editor's
        // delayed onDispose(null) could overwrite a freshly reopened editor's own
        // registration if the two windows overlap (reopen within the first editor's
        // ~700ms exit transition) — see UpNavigation.kt's doc on both functions. Every
        // other screen leaves this null and falls through to a plain pop.
        var upInterceptor by remember { mutableStateOf<UpInterceptor?>(null) }

        // Scoped to the Activity so the attendance and detail destinations share one
        // instance each — a single foreground collector and consistent permission
        // state.
        val locationViewModel: LocationViewModel =
            viewModel(factory = LocationViewModel.Factory)
        val locationPermissionViewModel: LocationPermissionViewModel =
            viewModel(factory = LocationPermissionViewModel.Factory)

        // The Status Update overlay is a sibling of the Scaffold, not part of the
        // NavHost: it must render over whatever destination is current without
        // navigating to or disturbing it. See StatusUpdateOverlayHost's doc.
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    MainAppBar(
                        title = appBarTitle,
                        showUpButton = showUpButton,
                        // Falls through to a direct pop unless the current screen has
                        // registered an interceptor (see `upInterceptor` above) — only
                        // the status update editor does, to show its discard
                        // confirmation. See performUp's doc: this rule is shared with
                        // the instrumented test that hosts this same app bar.
                        onNavigateUp = { performUp(upInterceptor, navController) },
                        onOpenAccount = {
                            navController.navigate(Account) { launchSingleTop = true }
                        },
                        // launchSingleTop: the overflow menu is on every destination,
                        // so picking the one already on screen would otherwise push a
                        // duplicate that up has to be pressed twice to get past.
                        onOpenWorksites = {
                            navController.navigate(Worksites) { launchSingleTop = true }
                        },
                        onOpenSettings = {
                            navController.navigate(Settings) { launchSingleTop = true }
                        },
                        onTitleClick = onTitleClick,
                    )
                },
                bottomBar = {
                    // Always shown: Attendance and Reports are both home screens, and
                    // a drill-in must not strand the user away from the other one.
                    MainBottomBar(
                        currentRoute = currentRoute,
                        onSelect = { destination ->
                            // The status update editor confirms before discarding
                            // edits; a tab tap must not skip that, so it takes the
                            // same path as up. The user taps the tab again after.
                            val interceptor = upInterceptor
                            if (interceptor != null &&
                                interceptor.entryId == navController.currentBackStackEntry?.id
                            ) {
                                interceptor.onUp()
                            } else {
                                navController.selectTab(
                                    tab = destination,
                                    route = if (destination == AppNavGraph.Reports) Reports else Attendance,
                                    currentRoute = currentRoute,
                                )
                            }
                        },
                    )
                },
            ) { padding ->
                NavHost(
                    navController,
                    // The designated home, not a hard-coded screen: AppNavGraph.root is also what the
                    // app bar, the dev unlock and onboarding's hand-off treat as home, so moving home
                    // is a one-line change there.
                    startDestination = AppNavGraph.root.route,
                    modifier = Modifier.padding(padding),
                    // The library defaults, spelled out so onboarding's hand-off to home
                    // (OnboardingGate) is guaranteed to animate the same way. Pop transitions
                    // default to these too.
                    enterTransition = { AppNavTransitions.enter() },
                    exitTransition = { AppNavTransitions.exit() },
                ) {
                    composable<Attendance> {
                        // Navigating from here rather than from an effect beside the
                        // Scaffold: the NavHost is subcomposed after that effect runs, so
                        // its graph would not be set yet. Attendance is the start
                        // destination (AppNavGraph.root), so this is the first place
                        // navigation is legal, and it leaves Attendance beneath Reports
                        // for back. If root ever moves, this moves with it.
                        if (pendingOpenReports) {
                            LaunchedEffect(Unit) {
                                pendingOpenReports = false
                                navController.navigateToTab(Reports)
                            }
                        }
                        AttendanceScreen(
                            onOpenLocationDetail = { navController.navigate(LocationDetail) },
                            onAddWorksite = { navController.navigate(WorksiteRegistration) },
                            locationViewModel = locationViewModel,
                            locationPermissionViewModel = locationPermissionViewModel,
                        )
                    }
                    composable<Reports> {
                        ReportsScreen()
                    }
                    composable<LocationDetail> {
                        LocationDetailScreen(
                            viewModel = locationViewModel,
                            onManageWorksites = { navController.navigate(Worksites) },
                        )
                    }
                    composable<Worksites> {
                        WorksitesScreen(
                            onAddWorksite = { navController.navigate(WorksiteRegistration) },
                        )
                    }
                    composable<WorksiteRegistration> {
                        WorksiteRegistrationScreen(
                            onSaved = { navController.popBackStack() },
                        )
                    }
                    composable<Settings> {
                        SettingsScreen(
                            onOpenLegalDocument = { document ->
                                navController.navigate(LegalDocumentDetail(document.id)) {
                                    launchSingleTop = true
                                }
                            },
                        )
                    }
                    composable<LegalDocumentDetail> {
                        LegalDocumentScreen()
                    }
                    composable<Account> {
                        AccountScreen(
                            onOpenStatusUpdate = { clockOutId ->
                                navController.navigate(StatusUpdateDetail(clockOutId))
                            },
                        )
                    }
                    composable<StatusUpdateDetail> { entry ->
                        val clockOutId = entry.toRoute<StatusUpdateDetail>().clockOutId
                        StatusUpdateDetailScreen(
                            onEdit = { navController.navigate(StatusUpdateEdit(clockOutId)) },
                        )
                    }
                    composable<StatusUpdateEdit> { backStackEntry ->
                        StatusUpdateEditScreen(
                            onSaved = { navController.popBackStack() },
                            onExit = { navController.popBackStack() },
                            onInterceptUpChanged = { entryId, onUp ->
                                upInterceptor = updateInterceptor(upInterceptor, entryId, onUp)
                            },
                            upEntryId = backStackEntry.id,
                        )
                    }
                    if (BuildConfig.DEBUG) {
                        composable<DeveloperSettings> {
                            DeveloperSettingsScreen()
                        }
                    }
                }
            }

            StatusUpdateOverlayHost(
                pendingNotificationRequest = pendingStatusUpdateRequest,
                onNotificationRequestConsumed = { pendingStatusUpdateRequest = null },
            )
        }
    }

    // Delivers a notification tap while the Activity is already running (warm start). Requires
    // launchMode="singleTop" on this Activity's manifest entry, so the tap reaches onNewIntent
    // instead of creating a second instance.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingStatusUpdateRequest = StatusUpdateIntents.consumeRequest(intent)
    }

    companion object {
        const val EXTRA_START_TAB = "com.jaustinjr.employeeattendance.extra.START_TAB"
        const val TAB_REPORTS = "reports"

        /** Opens the app on the Reports tab, replacing any existing task. */
        fun openReportsIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_START_TAB, TAB_REPORTS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
