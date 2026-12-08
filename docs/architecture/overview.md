# Architecture Overview

## 1. Shape of the system

Single Gradle module (`:app`), single process, no DI framework, no persistence layer beyond
`SharedPreferences`. State flows one direction: platform sources → repositories → ViewModels →
stateless composables; user intent flows back as lambdas.

There are three things that make this app more interesting than a typical Compose sample, and every
one of them is a source of coupling you need to know about:

1. **Two producers of location, one consumer set.** A foreground `Service` (background permission)
   and a ViewModel-owned collector (foreground-only permission) both publish into the same
   `LocationStateRepository`. Consumers never know which one is running.
2. **Two producers of proximity, one state.** OS geofences (via a `BroadcastReceiver`) and in-app
   distance math both commit into the same `ProximityRepository`. It dedupes and emits one event
   stream.
3. **Process death is a first-class case.** Android cold-starts the process *just* to deliver a
   geofence transition, so proximity state is persisted to `SharedPreferences` and re-seeded on
   construction.

## 2. Layers

```mermaid
graph TB
    subgraph Presentation["Presentation — Compose + ViewModels"]
        MA["MainActivity<br/>SplashGate + StartupGate + OnboardingGate + NavHost + bottom bar: Attendance | Reports"]
        OBS["OnboardingScreen<br/>(first launch only)"]
        OBVM["OnboardingViewModel"]
        RS["ReportsScreen"]
        RVM["ReportsViewModel"]
        AS["AttendanceScreen"]
        LDS["LocationDetailScreen"]
        LPH["LocationPermissionHost<br/>(owns system launchers)"]
        SUOH["StatusUpdateOverlayHost<br/>(sibling over NavHost)"]
        ACS["AccountScreen<br/>name + status update history sections"]
        SUDS["StatusUpdateDetailScreen / StatusUpdateEditScreen"]
        HVM["AccountViewModel, StatusUpdateHistory/Detail/EditViewModel"]
        LVM["LocationViewModel<br/>+ foreground fix collector"]
        LPVM["LocationPermissionViewModel"]
        SUOVM["StatusUpdateOverlayViewModel"]
    end

    subgraph Coordination["Coordination — app-scoped"]
        APP["EmployeeAttendanceApplication<br/>startupJob / startupComplete"]
        AFT["DefaultAppForegroundTracker<br/>(built before the container)"]
        DIC["AppContainer / DefaultAppContainer"]
        LFC["LocationFeatureCoordinator<br/>2 reactive pipelines"]
        FG["ForegroundGate<br/>ProcessLifecycleForegroundGate"]
        SUC["StatusUpdateCoordinator"]
    end

    subgraph Domain["Domain / State — repositories"]
        LPR["LocationPermissionRepository"]
        WLR["WorkLocationRepository"]
        LSR["LocationStateRepository"]
        PR["ProximityRepository"]
        AR["AttendanceRepository"]
        SUR["StatusUpdateRepository"]
        LTC["LocationTrackingController"]
        ATR["AttendanceRepository<br/>(eventLog)"]
        RG["ReportGenerator<br/>(cached)"]
    end

    subgraph Platform["Platform edges — Android / Play Services"]
        LT["FusedLocationTracker"]
        LTS["LocationTrackingService<br/>(foreground service)"]
        GM["GeofenceManager"]
        GBR["GeofenceBroadcastReceiver"]
        CAR["ClockActionReceiver"]
        SUN["StatusUpdateNotifier"]
        SUDS2["SharedPrefsStatusUpdateLocalDataSource"]
        SPS["SharedPrefsProximityStateStore"]
        SLPR["SystemLocationPermissionRepository"]
        BRW["BiweeklyReportWorker<br/>(WorkManager, daily)"]
        FRS["FileReportSharer<br/>+ ReportFileProvider"]
    end

    MA --> OBS & AS & LDS & RS & SUOH & ACS & SUDS
    MA --> OBVM
    ACS & SUDS --> HVM
    HVM --> SUR
    RS --> RVM
    RVM --> ATR & WLR & RG & FRS
    BRW --> RG & ATR
    AS --> LPH
    AS --> LVM
    LPH --> LPVM
    LDS --> LVM
    SUOH --> SUOVM

    APP --> AFT
    APP --> DIC
    APP -->|construct in startupJob| LFC
    APP -->|onFirstForeground: start on applicationScope| FG
    FG -.->|releases start| LFC
    DIC -.creates.-> LPR & WLR & LSR & PR & AR & SUR & LTC & LFC & SUC & LT & GM

    LVM --> WLR & PR & LSR & LPR & LT & AR
    LVM -->|onClockOut MANUAL| SUC
    LPVM --> LPR
    SUOVM --> SUC

    LFC --> LPR & WLR & LTC & GM & LSR & PR

    CAR -->|confirm / undo via clockOutListener| SUC
    SUC --> AFT & SUR & AR & SUN
    SUR --> SUDS2

    LTC --> LTS
    LTS --> LT
    LTS --> LSR
    LT -.Fused Location Provider.-> LSR
    GM -.PendingIntent.-> GBR
    GBR --> PR
    PR --> SPS
    LPR -.implemented by.-> SLPR
    SUN -.PendingIntent with request extras.-> MA
```
### Layer rules

| Layer | May depend on | Must never depend on |
| --- | --- | --- |
| Composables (`*Screen.kt`, `*Card.kt`, `LocationPill`, `LocationComponents`) | UI-state data classes, `R`, theme | repositories, `Context`-backed services, Play Services |
| ViewModels | repositories, seam interfaces | `Activity`, `Context`, permission launchers, composables |
| Coordination (`LocationFeatureCoordinator`) | seam interfaces (`GeofenceRegistrar`, `ProximityUpdater`) and repositories | concrete platform classes, UI |
| Repositories | domain models, store seams | ViewModels, composables |
| Platform edges | Android SDK, Play Services | ViewModels, composables |

The diagram omits the auto-clock path (`AttendanceAutoClockController` and its strategies also
report auto clock-outs to `StatusUpdateCoordinator` through `AppContainer.clockOutListener`), the
settings stores, and the Settings and Worksites screens. The Status Update flow is drawn in
[sequence-diagrams.md §10](sequence-diagrams.md#10-status-update-after-a-clock-out).

Three composables are deliberate exceptions to "composables stay stateless":

- `LocationPermissionHost` touches `Activity`, `Intent`, and `ActivityResultContracts`, because
  permission launchers can only be owned there.
- The stateful `SettingsScreen` wrapper follows the same rule for one launcher — the notification
  permission behind the biweekly report opt-in — while `SettingsContent` stays stateless.
- `StatusUpdateOverlayHost` obtains the Activity-scoped `StatusUpdateOverlayViewModel` itself and
  receives the notification request from `MainActivity`, because it is mounted once at Activity
  level over the `NavHost` rather than inside a destination. Everything it renders
  (`StatusUpdateOverlayContent`, `StatusUpdatePromptDialog`, `StatusUpdateCardStack`) is stateless.

## 3. Package map

| Package | Owns | Key entry points |
| --- | --- | --- |
| `` (root) | app shell, navigation, DI bootstrap | `EmployeeAttendanceApplication`, `MainActivity` |
| `di` | hand-wired object graph | `AppContainer`, `DefaultAppContainer` |
| `ui.attendance` | home screen, clock in/out, live clock | `AttendanceScreen`, `AttendanceViewModel` |
| `ui.main` | top app bar, bottom navigation bar, destination tree, the splash and startup loading gates | `MainAppBar`, `MainBottomBar`, `AppNavGraph`, `SplashGate`, `StartupGate`, `StartupScreen` |
| `ui.splash` | the in-app half of the launch animation | `BrandSplash`, `SplashTiming` |
| `account.ui` | the Account screen and its display name section | `AccountScreen`, `AccountContent`, `AccountViewModel`, `displayNameSection` |
| `ui.reports` | the Reports tab and its charts | `ReportsScreen`, `ReportsViewModel`, `ReportCharts` |
| `reporting` | report periods, shift pairing, calculation, sharing, the biweekly notification | `ReportGenerator`, `ReportPeriod`, `FileReportSharer`, `BiweeklyReportController`, `BiweeklyReportWorker` |
| `ui.theme` | Material 3 theme, colors, typography | `EmployeeAttendanceTheme` |
| `startup` | *when* app-lifetime work may begin: the foreground gate, the app-scope exception handler | `ForegroundGate`, `ProcessLifecycleForegroundGate`, `appLifetimeScope`, `AppStartup`, `StartupTask` |
| `location` | cross-cutting orchestration for the location feature | `LocationFeatureCoordinator` |
| `location.permission` | permission model + reading grants | `LocationAccessLevel`, `LocationPermissions`, `LocationPermissionRepository` |
| `location.tracking` | producing location fixes, power policy, service | `LocationTracker`, `LocationTrackingService`, `LocationTrackingController`, `LocationPowerPolicy`, `LocationStateRepository` |
| `location.proximity` | inside/outside decisions and events | `ProximityRepository`, `ProximityCalculator`, `ProximityState`, `ProximityEvent`, `GeofenceTarget`, `ProximityStateStore` |
| `location.geofence` | OS geofence registration + delivery | `GeofenceManager`, `GeofenceBroadcastReceiver`, `GeofenceRegistrar` |
| `location.registration` | the work-location domain model and its store | `WorkLocation`, `WorkLocationRepository`, `LocationClockInRepository` |
| `location.ui` | location screens, chips, dialogs, ViewModels | `LocationViewModel`, `LocationPermissionViewModel`, `LocationDetailScreen`, `LocationPermissionHost` |
| `attendance` | the attendance event log, auto clock in/out, clock notifications and their actions, the clock-out listener seam | `AttendanceRepository`, `AttendanceAutoClockController`, `ClockNotificationStrategy`, `ClockActionReceiver`, `ClockOutListener`, `ClockOutSource` |
| `settings` | persisted user settings | `ClockNotificationSettingsStore`, `PrivacySettingsStore`, `UserProfileStore`, `StatusUpdateSettingsStore` |
| `statusupdate` | the Status Update policy, foreground tracking, its notification and launch-intent contract, completed updates | `StatusUpdateCoordinator`, `AppForegroundTracker`, `StatusUpdateNotifier`, `StatusUpdateIntents`, `StatusUpdateRepository`, `StatusUpdateTrigger`, `StatusUpdateRequest`, `StatusUpdate`, `StatusUpdateQuestion` |
| `statusupdate.ui` | the Status Update overlay: prompt dialog, card deck, and their ViewModel | `StatusUpdateOverlayHost`, `StatusUpdateOverlayViewModel`, `StatusUpdatePromptDialog`, `StatusUpdateCardStack` |
| `statusupdate.history` | status update history: grouping by day, and the history, detail and edit ViewModels | `groupStatusUpdatesByDay`, `StatusUpdateShift`, `StatusUpdateHistoryViewModel`, `StatusUpdateDetailViewModel`, `StatusUpdateEditViewModel` |
| `statusupdate.history.ui` | the history section, hold-to-peek, and the read-only and edit screens | `statusUpdateHistorySection`, `StatusUpdateShiftRow`, `StatusUpdateDetailScreen`, `StatusUpdateEditScreen` |
| `devtools` | **debug builds only** — state simulation, the permission override, log export | `DeveloperToolsController`, `DeveloperSettingsStore`, `DebugLocationPermissionRepository`, `DeveloperLogExporter`, `DevUnlockTapCounter` |
| `devtools.facade` | the seam developer actions reach user data through, so a dev write is never spelled like a user write | `DevAttendanceFacade`, `DevWorksiteFacade`, `DevNotificationPreview` |

## 4. Dependency injection

There is no Hilt/Koin. `DefaultAppContainer` creates every singleton with `by lazy` and the
`Application` exposes it:

```kotlin
(application as EmployeeAttendanceApplication).container.locationTracker
```

Three consumption patterns exist, and you should follow the matching one:

| Consumer | How it gets dependencies |
| --- | --- |
| ViewModel | a `companion object val Factory: ViewModelProvider.Factory` using `viewModelFactory { initializer { … APPLICATION_KEY … } }` |
| `Service` / `BroadcastReceiver` | casts `application` / `context.applicationContext` to `EmployeeAttendanceApplication` and reads `container` |
| Composable | never directly, always through a ViewModel. `StatusUpdateOverlayHost` obtains its own ViewModel with `viewModel(factory = StatusUpdateOverlayViewModel.Factory)` (see §2) |

**Adding a dependency means editing three places:** the `AppContainer` interface, the
`DefaultAppContainer` implementation, and the consuming ViewModel factory.

One binding is **build-type conditional**: `locationPermissionRepository` is wrapped in
`DebugLocationPermissionRepository` when `BuildConfig.DEBUG`, so developer settings can pin the
permission state the whole app observes — the coordinator, the tracking service's pre-check and both
ViewModels all read permission from that one binding. Release builds get the undecorated
`SystemLocationPermissionRepository`, so no override path exists at all. It is the only such
binding; see [../features/developer-settings.md](../features/developer-settings.md) before adding
another.

## 5. Lifetimes and scopes

| Scope | Created in | Lives as long as | What runs on it |
| --- | --- | --- | --- |
| `applicationScope` (`appLifetimeScope()`: `SupervisorJob + Dispatchers.Default + CoroutineExceptionHandler`) | `EmployeeAttendanceApplication` | the process | `startupJob` (on `Dispatchers.IO`), the gated location start (on `Dispatchers.IO`), both `LocationFeatureCoordinator` pipelines, `AttendanceAutoClockController` |
| `serviceScope` (`SupervisorJob + Dispatchers.Main.immediate`) | `LocationTrackingService` | the service | the background location collection job |
| `viewModelScope` | each ViewModel | its Activity (both location ViewModels and `StatusUpdateOverlayViewModel` are Activity-scoped from `MainActivity`) | `uiState` sharing, foreground fix collection, `undoneClockOuts` collection |
| repository and coordinator singletons | `DefaultAppContainer` | the process | hold `StateFlow` state; `StatusUpdateCoordinator` is here so a clock-out with no Activity still reaches it |
| `DefaultAppForegroundTracker` | `EmployeeAttendanceApplication.onCreate`, before the container | the process | an `ActivityLifecycleCallbacks` counter; no coroutines |
| unique periodic work `biweekly_report_check` | `WorkManagerReportScheduler` | until the user opts out (survives process death and reboot) | `BiweeklyReportWorker`, once a day |

`LocationViewModel` and `LocationPermissionViewModel` are created in `MainActivity` and passed down,
so the Attendance and LocationDetail destinations **share one instance each**. That is deliberate:
one foreground collector, one consistent permission state. If you create them per-destination
instead, you get two competing location streams.

`applicationScope` comes from `startup/AppStartup.kt`'s `appLifetimeScope()`, which adds a
`CoroutineExceptionHandler` that logs and swallows. `SupervisorJob` alone only isolates siblings; an
unhandled throw still reached the thread's default handler and killed the process (that is how a
refused foreground-service start became a crash, issue #49). `startupJob` additionally catches its
own exceptions (rethrowing `CancellationException`) and degrades to "automatic clock in/out is off"
instead of letting a corrupt store kill the process.

`SharingStarted.WhileSubscribed(5_000)` is used for both ViewModels' `uiState`, so upstream flows
stay warm across configuration changes but shut down 5 s after the last subscriber leaves.

`ReportsViewModel` is the one ViewModel scoped to its **back-stack entry** rather than the Activity:
it does no work until the Reports tab is first opened. Tab switches go through
`NavController.navigateToTab`, which saves and restores each tab's back stack, so the entry — and its
ViewModel — survive switching to Attendance and back.

## 6. Threading

| Where | Thread |
| --- | --- |
| Coordinator pipelines | `Dispatchers.Default` (background) |
| Geofence broadcast → `ProximityRepository` | main thread |
| Service location collection | `Dispatchers.Main.immediate` (deliberate: makes `trackingJob` single-threaded and removes a start/stop race) |
| Fused Location callbacks | main looper, immediately forwarded to a channel |

Because `ProximityRepository` is written from both the main thread (geofences) and a background
thread (foreground pipeline), `setState`, `onLocation`, and `reset` are all `@Synchronized`.
`DefaultAttendanceRepository`'s mutators and `hasClockOutEvent` are `@Synchronized` for the same
reason: a clock-out can be recorded from the auto-clock pipeline, a notification action, or the UI.
`StatusUpdateCoordinator` guards its prompt state with `synchronized(this)` and calls
`StatusUpdateNotifier` outside the lock.

## 7. Known stubs and follow-ups

These are intentional placeholders. Treat them as the natural next features.

| Stub | File | What "real" looks like |
| --- | --- | --- |
| `StubWorkLocationRepository` | `location/registration/WorkLocationRepository.kt` | persisted registration flow (map search, address confirm); in-memory, resets on process death |
| Map placeholder | `location/ui/WorkLocationMapCard.kt` | a `GoogleMap` composable once a Maps SDK key is provisioned |
| Clock-in state | `AttendanceScreen.TimeCheck` holds it in `rememberSaveable` | move into `AttendanceViewModel` / a repository |
| Single active geofence target | `ProximityRepository` holds one global state — see the class doc | per-target membership set |
| `DefaultStatusUpdateRepository` | `statusupdate/StatusUpdateRepository.kt` | backend-synced Status Updates; persisted on-device only today |

## 8. Constraints the architecture depends on

> `EmployeeAttendanceApplication.onCreate()` only allocates. Store construction runs in
> `startupJob` on `Dispatchers.IO`, and no ViewModel factory runs until `startupComplete` is `true`.

`onCreate()` runs on the main thread, and most container stores are backed by
`EncryptedSharedPreferences` (Keystore unwrap plus file I/O). `DefaultAppContainer` is therefore
allocation-only (every member `by lazy`), and `startupJob` does the wiring on
`applicationScope`: it starts `AttendanceAutoClockController` and waits for `awaitSubscribed()`
before the location producers may start, because proximity events are a replay-0 flow. It then
*constructs* `LocationFeatureCoordinator` (so its stores are built on IO) but does not start it. It
also forces `privacySettingsStore`, `userProfileStore`, `statusUpdateSettingsStore`,
`statusUpdateRepository`, and `onboardingStore`, which the wiring does not pull in.
`startupComplete` flips on any terminal state of `startupJob`, failure included.

> `LocationFeatureCoordinator.start` must not run until the process is foreground (issue #49).

`start` reaches `LocationTrackingController.sync`, which calls `startForegroundService()`. Since
Android 12 that throws `ForegroundServiceStartNotAllowedException` from a background process, and the
process is still background during `Application.onCreate()`, launcher tap included. So
`onCreate` registers the start with `container.foregroundGate.onFirstForeground`
(`ProcessLifecycleForegroundGate`, backed by `ProcessLifecycleOwner`'s first `ON_START`, once only,
main thread). The callback launches on `Dispatchers.IO`, awaits `autoClockSubscribed` (a
`CompletableDeferred` completed after `awaitSubscribed()` and cancelled when `startupJob` ends
without completing it, in which case the start is skipped and logged), then calls
`locationFeatureCoordinator.start(applicationScope)`. `start` is now idempotent and `@Synchronized`.
`AttendanceAutoClockController` is deliberately **not** gated: it starts no service and must be
listening when a geofence broadcast cold-starts the process with no screen.

If the platform still refuses, `LocationTrackingService.start` returns `false` (it catches
`IllegalStateException` and `SecurityException`), `TrackingServiceLauncher.start()` passes that on,
and `LocationTrackingController.sync` reports `FOREGROUND_ONLY` instead of claiming tracking.

`MainActivity` first shows the in-app half of the launch animation through `SplashGate`, which
holds the app back until `startupComplete` is `true` — see
[features/branding-and-launch.md](../features/branding-and-launch.md). Beneath it, `MainActivity`
wraps its content in `StartupGate(started)`, which does not compose its content until
`startupComplete` is `true` (issue #58). Inside it, `OnboardingGate` likewise does not compose the
app (`MainContent`) while first-launch onboarding is showing — see
[features/onboarding.md](../features/onboarding.md). A factory reading a `by lazy` store that startup has not
forced would construct it on the main thread after the gate opened, so **a new store-backed
dependency reachable from any ViewModel factory must be forced in `startupJob`**. `LocationViewModel`
reaches `statusUpdateSettingsStore` through `statusUpdateCoordinator`, which is why that store is
forced. `GeofenceBroadcastReceiver` cannot be gated by the UI, so it calls `awaitStarted()` before
forwarding a transition.

> `DefaultAppForegroundTracker` is constructed in `onCreate()` **before** `DefaultAppContainer` and
> passed into its constructor. It is the one dependency that is not lazy.

It counts `onActivityStarted`/`onActivityStopped`. Registered after `MainActivity`'s first
`onStart`, it would only see the matching `onStop` and `isForeground` would stay `false` for the
process lifetime. Registration does no I/O, so it is safe on the main thread.

> `ProximityRepository` keeps **one global proximity state**, not per-target state, even though
> every event carries a `targetId`. This is only safe because `LocationFeatureCoordinator` registers
> exactly one active work location at a time.

If you ever register multiple concurrent geofences, an EXIT for target B while still inside target A
will flip the global state and fire a spurious `Departed(B)`. The fix is documented in the
`ProximityRepository` KDoc: replace the single state with a set of inside target ids and derive
aggregate state from it.
