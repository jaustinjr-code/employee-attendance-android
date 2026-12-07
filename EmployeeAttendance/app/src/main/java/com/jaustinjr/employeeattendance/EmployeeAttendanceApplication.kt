package com.jaustinjr.employeeattendance

import android.app.Application
import android.util.Log
import androidx.work.Configuration
import com.jaustinjr.employeeattendance.di.AppContainer
import com.jaustinjr.employeeattendance.di.DefaultAppContainer
import com.jaustinjr.employeeattendance.startup.appLifetimeScope
import com.jaustinjr.employeeattendance.statusupdate.AppForegroundTracker
import com.jaustinjr.employeeattendance.statusupdate.DefaultAppForegroundTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Application entry point that owns the app-scoped [AppContainer]. Screens and ViewModels reach
 * their dependencies through this container rather than constructing them ad hoc.
 *
 * ## Startup threading (issue #19)
 * [onCreate] runs on the main thread before any window exists, so it must not touch disk or the
 * Android Keystore. Six of the container's singletons are backed by `EncryptedSharedPreferences`
 * (Keystore key unwrap + file I/O + JSON decode each), so the feature wiring that pulls them in is
 * moved onto [applicationScope] (`Dispatchers.IO`) as [startupJob].
 *
 * ### Why this is still ordering-safe
 * 1. `DefaultAppContainer(this, appForegroundTracker)` itself stays on the main thread. Besides the
 *    eagerly-built [appForegroundTracker] passed in (pure callback registration, no I/O; see its
 *    KDoc for why it can't wait for the container's usual `by lazy` wiring), it only allocates the
 *    object — every other dependency inside it is `by lazy`, so no disk or crypto work happens here.
 *    That keeps `container` assigned before [onCreate] returns, so no component can ever observe the
 *    `lateinit` unset — which is exactly the crash a background assignment would risk.
 * 2. Kotlin's default `by lazy` is `LazyThreadSafetyMode.SYNCHRONIZED`, so a UI read racing the
 *    background wiring blocks until construction finishes and still sees a single instance --
 *    never a duplicate or a half-built object.
 *
 * 3. The proximity event stream is a `MutableSharedFlow(replay = 0)`: an event emitted while no
 *    collector is attached is dropped, and a dropped `Arrived`/`Departed` is a missed clock-in.
 *    So [startupJob] attaches the consumer FIRST and waits (via
 *    [com.jaustinjr.employeeattendance.attendance.AttendanceAutoClockController.awaitSubscribed])
 *    for the subscription to actually be live before starting the producer pipelines. Doing it in
 *    the other order — as the pre-fix code did — leaves a window in which the coordinator's
 *    foreground proximity pipeline can emit into a flow nobody is listening to.
 * 4. The other producer, [com.jaustinjr.employeeattendance.location.geofence.GeofenceBroadcastReceiver],
 *    is driven by the OS and can fire at any moment, including on a cold start whose only purpose
 *    is delivering that broadcast. It cannot be ordered by us, so it orders itself: it calls
 *    [awaitStarted] before forwarding the transition. See that class for details.
 *
 * ## The UI is gated too (issue #58)
 * Moving the Application's wiring off the main thread was not sufficient on its own. The ViewModel
 * factories dereference `container` repositories during `MainActivity`'s composition, microseconds
 * after [onCreate] returns and while [startupJob] is still constructing those same stores on IO.
 * Because the lazies are `SYNCHRONIZED`, main would block on a monitor held by an IO worker for the
 * length of a Keystore unwrap plus `SecurePreferences.migratePlaintext`'s synchronous `commit()`s —
 * a priority inversion, since main is priority-boosted and the IO worker is not, so the stall could
 * exceed the cost of just doing the work inline.
 *
 * A `ViewModelProvider.Factory` cannot suspend, so the fix is on the UI side: `MainActivity`
 * observes [startupComplete] and renders a loading state until the wiring settles, constructing no
 * ViewModel before then. The main thread stays free to render instead of blocking.
 *
 * The guarantee only holds for stores [startupJob] actually forces, so it forces **every**
 * `EncryptedSharedPreferences`-backed one a ViewModel factory can reach. Four come in transitively
 * via the wiring above (`attendanceRepository`, `workLocationRepository`, `proximityRepository`,
 * `clockNotificationSettingsStore`); `privacySettingsStore`, `userProfileStore`,
 * `statusUpdateSettingsStore`, `statusUpdateRepository` and `onboardingStore` do not, and are
 * forced explicitly — without that, `OnboardingViewModel.Factory` (the first factory to run once
 * the gate opens), `SettingsViewModel.Factory`, `WorksiteRegistrationViewModel.Factory` and
 * `LocationViewModel.Factory` (which now also reads `statusUpdateCoordinator`, transitively
 * touching `statusUpdateSettingsStore`) would still construct it on the main thread during a
 * navigation transition, after the gate had opened. The container's remaining dependencies
 * (`locationTracker`, `addressGeocoder`, `addressAutocomplete`) touch no disk and need no warm-up.
 *
 * ## Location coordination waits for the foreground (issue #49)
 * `LocationFeatureCoordinator.start` ends up calling `startForegroundService()`, which Android 12+
 * refuses while the process is in the background — and a process is still in the background during
 * [onCreate], even on a launcher tap. So [startupJob] only *constructs* the coordinator (keeping
 * its Keystore-backed stores inside the #58 warm-up); it is *started* from
 * [com.jaustinjr.employeeattendance.startup.ForegroundGate.onFirstForeground], after the consumer
 * is subscribed. The auto-clock consumer is not gated: it starts no service and has to be
 * listening when a geofence broadcast cold-starts the process with no screen.
 */
class EmployeeAttendanceApplication : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    /**
     * Whether any Activity is currently visible. Registered eagerly in [onCreate] — see the
     * comment there — rather than lazily via the container, so the very first `onStart` (which can
     * land microseconds after [onCreate] returns) is never missed.
     */
    lateinit var appForegroundTracker: AppForegroundTracker
        private set

    /**
     * App-lifetime scope for coordination that must run regardless of any screen being visible.
     * Carries a `CoroutineExceptionHandler`, so a pipeline that throws degrades that feature instead
     * of killing the process; see [appLifetimeScope].
     */
    val applicationScope = appLifetimeScope()

    /**
     * Completes once the proximity event consumer is subscribed and the location pipelines are
     * running. Producers that the app does not control (OS broadcasts) join on this before
     * emitting; see [awaitStarted].
     */
    private lateinit var startupJob: Job

    /**
     * Completes once the proximity consumer is subscribed — the point after which it is safe for the
     * location producers to start. Cancelled if startup fails first, so the gated location start
     * below is skipped (as it was when it ran inline) rather than waiting forever.
     */
    private val autoClockSubscribed = CompletableDeferred<Unit>()

    private val _startupComplete = MutableStateFlow(false)

    /**
     * Whether [startupJob] has reached a terminal state, for UI that must not construct
     * container-backed dependencies before then (issue #58).
     *
     * Distinct from [awaitStarted] because a `ViewModelProvider.Factory` cannot suspend: the UI
     * observes this instead and holds a loading state, so the main thread stays free to render
     * rather than blocking on a `by lazy` monitor held by the startup IO worker.
     *
     * Becomes `true` on **any** terminal state — success, failure, or cancellation — so a failed
     * startup degrades to "automatic clock in/out is off" rather than pinning the UI on a loading
     * screen forever. The stores are constructed by then either way, so the factories' reads are
     * cached-value returns rather than contended construction.
     */
    val startupComplete: StateFlow<Boolean> = _startupComplete.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        // Registered before anything else: DefaultAppForegroundTracker's activity count only sees
        // a matching onStart/onStop pair if the callback is already registered when the first one
        // fires. MainActivity's first onStart can land microseconds after this method returns, so
        // building this lazily (as the container's other dependencies are) risks registering after
        // that onStart — the count would then only ever see the matching onStop and never recover,
        // leaving isForeground stuck false for the rest of the process. Pure Application-callback
        // registration, no disk or crypto work, so doing it here on the main thread costs nothing.
        appForegroundTracker = DefaultAppForegroundTracker(this)
        // Allocation only — every dependency inside is `by lazy`, so this does no I/O.
        container = DefaultAppContainer(this, appForegroundTracker)
        // Dispatchers.IO: constructing the stores is blocking disk + Keystore work, which must not
        // occupy a Default worker (those are sized for CPU work and are what the collectors below
        // run on).
        startupJob = applicationScope.launch(Dispatchers.IO) {
            try {
                // Consumer before producers: proximity events are a replay-0 SharedFlow, so
                // anything emitted before this collector is subscribed would be silently dropped,
                // losing a hands-off clock in/out. Consume proximity Arrived/Departed to drive
                // auto clock in/out (the Worksite feature); runs for the whole process so it works
                // with no screen visible.
                val autoClock = container.attendanceAutoClockController
                autoClock.start(applicationScope)
                // `start` launches a coroutine, so the collector is not attached when it returns.
                // Wait for the subscription to be live before anything can emit into the flow.
                autoClock.awaitSubscribed()
                autoClockSubscribed.complete(Unit)
                // Construct (but do not start) the location coordinator here, so its stores are
                // built on IO as part of the #58 warm-up. Starting it reconciles the foreground
                // service, which is only legal once the process is foreground — see the gate below.
                container.locationFeatureCoordinator
                // Force the remaining EncryptedSharedPreferences-backed stores that the wiring
                // above does not pull in. Nothing here needs them, but SettingsViewModel.Factory,
                // WorksiteRegistrationViewModel.Factory and AttendanceViewModel.Factory do — and
                // they run on the main thread during a navigation transition (or, for attendance,
                // the moment the gate opens), long after [startupComplete] has opened it. Left
                // unforced, that first construction (Keystore unwrap, plus migratePlaintext's
                // synchronous commit()s on the migration path) lands on main mid-transition, which
                // is the exact stall this class exists to prevent and which the gate cannot help
                // with. Constructing it here keeps the gate's guarantee true for every factory.
                container.privacySettingsStore
                container.userProfileStore
                container.statusUpdateSettingsStore
                container.statusUpdateRepository
                // OnboardingViewModel.Factory reads this the moment the gate opens, before any
                // other screen composes.
                container.onboardingStore
                // Also the first WorkManager call in the process: on-demand initialization (its
                // startup provider is removed in the manifest) opens its database here on IO
                // instead of on the main thread before the first frame.
                container.biweeklyReportController.reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Constructing the container's stores does disk I/O and JSON decoding, either of
                // which can throw on a corrupt file. Uncaught, that reaches the thread's default
                // uncaught handler and kills the process, because applicationScope is a
                // SupervisorJob with no CoroutineExceptionHandler -- and it would do so while
                // every awaitStarted() caller raced the crash instead of being released cleanly by
                // the invokeOnCompletion paths the rest of this wiring is built around.
                //
                // Degrading to "automatic clock in/out is not running" beats taking the app down:
                // manual clock in/out is driven from the UI layer and still works.
                Log.e(TAG, "Startup wiring failed; automatic clock in/out is disabled", e)
            }
        }
        // Release the UI gate on ANY terminal state, mirroring how awaitSubscribed's waiters are
        // released: a cancelled or failed startup must not leave the app on a loading screen.
        startupJob.invokeOnCompletion {
            // No-op if already completed; otherwise startup failed before the consumer was live.
            autoClockSubscribed.cancel()
            _startupComplete.value = true
        }
        // Start location coordination once the process is foreground (issue #49). Registered here
        // because the gate must be used from the main thread; the work itself goes to IO.
        container.foregroundGate.onFirstForeground {
            applicationScope.launch(Dispatchers.IO) {
                try {
                    // Consumer before producers, as above.
                    autoClockSubscribed.await()
                } catch (e: CancellationException) {
                    Log.w(TAG, "Startup did not finish; location coordination not started")
                    return@launch
                }
                container.locationFeatureCoordinator.start(applicationScope)
            }
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    /**
     * Suspends until app startup wiring has completed. Callers that can be invoked by the platform
     * before [onCreate]'s background wiring finishes — notably geofence broadcasts, which Android
     * may use to cold-start the process — must await this before producing proximity events, so the
     * event isn't emitted into a flow that has no subscriber yet.
     *
     * Startup is a handful of prefs reads, so this returns in milliseconds; it is well inside a
     * broadcast receiver's time budget when combined with `goAsync()`.
     */
    suspend fun awaitStarted() {
        // join() rather than await(): a failed startup must not be rethrown into an unrelated
        // caller such as a broadcast receiver. Failures are already logged where they happen.
        startupJob.join()
    }

    private companion object {
        private const val TAG = "EmployeeApp"
    }
}
