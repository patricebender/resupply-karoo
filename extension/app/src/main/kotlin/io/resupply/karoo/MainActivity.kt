package io.resupply.karoo

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.LaunchPinDrop
import io.hammerhead.karooext.models.OnLocationChanged
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.StreamState
import io.hammerhead.karooext.models.UserProfile
import io.resupply.karoo.build.BuildController
import io.resupply.karoo.build.BuildState
import io.resupply.karoo.data.Category
import io.resupply.karoo.data.ConfigStore
import io.resupply.karoo.data.CorridorTuning
import io.resupply.karoo.data.PlacesClient
import io.resupply.karoo.data.Poi
import io.resupply.karoo.data.PoiDatabase
import io.resupply.karoo.data.PoiQuery
import io.resupply.karoo.data.Region
import io.resupply.karoo.data.RegionCatalog
import io.resupply.karoo.data.RegionCatalogClient
import io.resupply.karoo.data.RegionManifestCache
import io.resupply.karoo.data.RegionDownloadStatus
import io.resupply.karoo.data.RegionManifestEntry
import io.resupply.karoo.data.ResupplyConfig
import io.resupply.karoo.data.ResupplyRepository
import io.resupply.karoo.data.RoadbookCache
import io.resupply.karoo.data.RouteState
import io.resupply.karoo.data.WikipediaClient
import io.resupply.karoo.data.keepsRouteLoaded
import io.resupply.karoo.data.toRouteState
import io.resupply.karoo.extension.toSymbol
import io.resupply.karoo.data.AppManifest
import io.resupply.karoo.data.AppUpdateClient
import io.resupply.karoo.service.AppUpdateService
import io.resupply.karoo.service.RegionDownloadService
import io.resupply.karoo.ui.AppUpdateCheck
import io.resupply.karoo.ui.AppUpdateInfo
import io.resupply.karoo.ui.SettingsScreen
import io.resupply.karoo.ui.theme.ResupplyTheme
import io.resupply.karoo.ui.PoiDetailScreen
import io.resupply.karoo.ui.PrivacyDataScreen
import io.resupply.karoo.ui.FeedbackScreen
import io.resupply.karoo.ui.RegionsScreen
import io.resupply.karoo.ui.WaybookScreen
import io.resupply.karoo.ui.WelcomeScreen
import io.resupply.karoo.util.Connectivity
import io.resupply.karoo.ui.field.ACTION_BUILD
import io.resupply.karoo.ui.field.EXTRA_ACTION
import io.resupply.karoo.ui.hoursFor
import io.resupply.karoo.util.LatLng
import io.resupply.karoo.util.HeadingHold
import io.resupply.karoo.util.awaitOnce
import io.resupply.karoo.util.locationFlow
import io.resupply.karoo.util.navStateFlow
import io.resupply.karoo.util.streamDataFlow
import io.resupply.karoo.util.userProfileFlow
import io.resupply.karoo.util.withKarooConnection
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** In-app screens. No nav framework — a small sealed state the host switches on. */
private sealed interface Screen {
    data object Waybook : Screen
    data object Settings : Screen
    /** [returnTo] is where Back lands — Settings when opened from there, else Waybook. */
    data class Regions(val returnTo: Screen = Settings) : Screen
    data object PrivacyData : Screen
    data object Feedback : Screen
    data object Welcome : Screen
    data class Detail(val poiId: String) : Screen
}

class MainActivity : ComponentActivity() {

    private lateinit var configStore: ConfigStore
    private lateinit var repository: ResupplyRepository
    private lateinit var roadbookCache: RoadbookCache
    private lateinit var query: Deferred<PoiQuery>

    // Live route progress for the overview: a long-lived connection streaming
    // DISTANCE_TO_DESTINATION so the Waybook timeline can show where the rider is and
    // the list can show how far each POI is ahead. Best-effort — null distance means
    // "no live position" and the screen renders as it did before.
    private val progressSystem by lazy { KarooSystemService(applicationContext) }
    private val toDestMeters = MutableStateFlow<Double?>(null)
    // Rider's ride-average speed (m/s), followed live off the same connection. Turns a POI's
    // distance-ahead into an estimated arrival time for the "open on arrival" list cue. Average
    // (not instantaneous) speed because a stop is kilometres out — the whole-ride pace predicts
    // arrival far better than a momentary value. Null until the first sample.
    private val avgSpeedMps = MutableStateFlow<Double?>(null)
    // Whether a route is loaded (and its name/distance), followed live off the same
    // connection. Drives the landing screen's route hero vs "load a route" explainer and
    // gates the build action — a roadbook only makes sense along a route.
    private val routeState = MutableStateFlow<RouteState>(RouteState.Unknown)
    // Rider location, followed live off the same connection. Powers the overview's nearby
    // list distances (straight-line to each POI) when the current set is a /nearby build.
    private val riderLocation = MutableStateFlow<LatLng?>(null)
    // Rider heading (degrees clockwise from north), off the same location events, held through the
    // Karoo's null gaps while stationary (see [HeadingHold]). Turns the nearby list's distance pin
    // into an arrow; null when no heading is known.
    private val riderHeading = MutableStateFlow<Double?>(null)
    private val headingHold = HeadingHold()
    // The Karoo's own distance-unit preference (imperial vs metric), followed live off the same
    // connection. Every distance the app shows is formatted to match it. False until the first
    // UserProfile arrives → treated as metric.
    private val systemImperial = MutableStateFlow(false)
    // The picker's region list. Seeded from the disk-cached manifest (authoritative, survives
    // restarts) or, failing that, the bundled regions.json fallback seed — so the Browse tree
    // renders instantly and offline. A successful manifest fetch re-derives it (see loadManifest),
    // which is how a region added to the manifest appears with no app release.
    private val regionList by lazy {
        androidx.compose.runtime.mutableStateOf(
            (RegionManifestCache.load(applicationContext)?.toRegions()
                ?: RegionCatalog.load(applicationContext)),
        )
    }

    // Region manifest (sizes/counts) + its fetch state. The download itself lives in the
    // foreground RegionDownloadService, observed via its liveDownload flow + persisted status.
    private val regionManifest by lazy {
        androidx.compose.runtime.mutableStateOf(
            RegionManifestCache.load(applicationContext)?.regions?.associateBy { it.id } ?: emptyMap(),
        )
    }
    private val manifestLoading = androidx.compose.runtime.mutableStateOf(false)
    private val manifestFailed = androidx.compose.runtime.mutableStateOf(false)
    // The manifest is refreshed once per app process (background, on first Regions entry): the
    // cached list shows instantly and a single fetch reconciles sizes/dataVersion. Subsequent
    // re-entries in the same session serve the cache; a newer region/update is picked up on the
    // next app restart. (Matches "re-fetch in background only after the next restart".)
    private var manifestRefreshed = false
    // True while a manifest fetch is in flight (independent of the spinner, which a silent
    // background refresh doesn't raise) so loadManifest can reject a concurrent refresh tap.
    private var manifestFetching = false

    // The app update check, run when Settings opens. Drives the always-present Update section:
    // Checking → UpToDate / Available / Failed. The manifest is kept on the Available/UpToDate
    // states so the install action has the APK URL. Starts Checking; a failed fetch keeps the
    // last good manifest but reports Failed only when there's nothing better to show.
    private val appManifest = androidx.compose.runtime.mutableStateOf<AppManifest?>(null)
    private val appCheckState =
        androidx.compose.runtime.mutableStateOf<AppUpdateCheck>(AppUpdateCheck.Checking)
    // The app-update check also runs once per process on app open (not just on Settings entry), so
    // the Waybook gear can carry an "update available" sparkle and Settings its jump-to shortcut.
    // Gated like manifestRefreshed — a fresh check lands on the next cold launch, rare enough.
    private var appUpdateChecked = false

    // Bumped on every fresh entry from the data field (onCreate + onNewIntent). The app is
    // singleTop, so a re-tap re-uses this Activity and the composition survives — observing
    // this tick lets the overview re-arm its "jump to current position" scroll each time,
    // even though the rider may have scrolled the list meanwhile.
    private val entryTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configStore = ConfigStore(applicationContext)
        repository = ResupplyRepository.get(applicationContext)
        roadbookCache = RoadbookCache.get(applicationContext)
        // Seeding the bundled DB on first launch is too slow for the main thread; build the
        // query off-thread and await it where a build actually needs it. The same async
        // opens (and, first run / after a version bump, seeds) the DB, so we reconcile the
        // installed-region set from it once it's ready — see reconcileInstalledRegions.
        query = lifecycleScope.async(Dispatchers.IO) { PoiQuery(PoiDatabase.get(applicationContext)) }
        lifecycleScope.launch(Dispatchers.IO) {
            query.await() // ensure the DB is opened + seeded before reading its region_ids
            reconcileInstalledRegions()
        }

        // Follow live route progress for the overview. One connection for the activity's
        // lifetime; the stream feeds toDestMeters, which the Waybook screen turns into a
        // position once it also knows the route length.
        progressSystem.connect { connected ->
            if (!connected) return@connect
            lifecycleScope.launch {
                progressSystem.streamDataFlow(DataType.Type.DISTANCE_TO_DESTINATION).collect { state ->
                    // Only overwrite on a real Streaming value. A transient non-Streaming state
                    // (brief GPS loss, tunnel, momentary stream gap) must NOT null this out — the
                    // last known distance-to-destination is the right thing to keep showing until a
                    // fresh value or the route is actually removed (handled in the nav collector
                    // below). Clearing it on every blip snapped the overview to the route-start
                    // fallback mid-ride.
                    (state as? StreamState.Streaming)
                        ?.dataPoint?.values?.get(DataType.Field.DISTANCE_TO_DESTINATION)
                        ?.let { toDestMeters.value = it }
                }
            }
            lifecycleScope.launch {
                progressSystem.navStateFlow().collect { nav ->
                    routeState.value = nav.toRouteState()
                    // Drop the retained distance only when the route genuinely goes away, so the
                    // stale remaining doesn't linger once there's no route to measure against.
                    if (!nav.keepsRouteLoaded()) toDestMeters.value = null
                }
            }
            lifecycleScope.launch {
                progressSystem.locationFlow().collect {
                    val at = LatLng(it.lat, it.lng)
                    riderLocation.value = at
                    riderHeading.value = headingHold.update(at, it.orientation)
                }
            }
            lifecycleScope.launch {
                progressSystem.streamDataFlow(DataType.Type.AVERAGE_SPEED).collect { state ->
                    avgSpeedMps.value = (state as? StreamState.Streaming)
                        ?.dataPoint?.values?.get(DataType.Field.AVERAGE_SPEED)
                }
            }
            lifecycleScope.launch {
                progressSystem.userProfileFlow().collect {
                    systemImperial.value = it.preferredUnit.distance == UserProfile.PreferredUnit.UnitType.IMPERIAL
                }
            }
        }

        // Launched from a "Tap to build" / "Tap for nearby" data field: kick off a build (see
        // buildFromField for the route/nearby/no-fix decision). Always land on Waybook (not
        // Settings): it carries the build feedback itself, and shows the NearbyReadyState
        // prompt when a build isn't started for want of a GPS fix.
        if (intent?.getStringExtra(EXTRA_ACTION) == ACTION_BUILD) buildFromField()

        setContent {
            // Theme is driven by the persisted mode; collect it here so the very first frame is
            // already the right theme (initialValue = default SYSTEM) and there's no purple flash
            // before the config flow emits. One ResupplyTheme at the root wraps the whole app.
            val config by configStore.config.collectAsStateWithLifecycle(initialValue = ResupplyConfig())
            ResupplyTheme(config.themeMode) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ResupplyApp(config = config, initialScreen = Screen.Waybook)
                }
            }
        }
    }

    // singleTop: a re-tap of the field lands here instead of a fresh onCreate. Re-handle
    // the build extra and bump the entry tick so the overview snaps back to the rider's
    // current position (the composition — and its scroll guard — outlived the last visit).
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getStringExtra(EXTRA_ACTION) == ACTION_BUILD) buildFromField()
        entryTick.intValue++
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { progressSystem.disconnect() }
    }

    @Composable
    private fun ResupplyApp(config: ResupplyConfig, initialScreen: Screen = Screen.Waybook) {
        val buildState by repository.buildState.collectAsStateWithLifecycle()
        val pois by repository.pois.collectAsStateWithLifecycle()
        val routeLength by repository.routeLengthMeters.collectAsStateWithLifecycle()
        val routeElevationProfile by repository.routeElevationProfile.collectAsStateWithLifecycle()
        val toDest by toDestMeters.collectAsStateWithLifecycle()
        val avgSpeed by avgSpeedMps.collectAsStateWithLifecycle()
        val route by routeState.collectAsStateWithLifecycle()
        val rider by riderLocation.collectAsStateWithLifecycle()
        val heading by riderHeading.collectAsStateWithLifecycle()
        // Live-mode state comes from the repository — the single home of the precedence inputs,
        // shared with the extension (which switches the roadbook) and the data field, so the UI can
        // never disagree with what's actually running. [routeLoaded] is the extension's nav-watcher
        // value, NOT this activity's own nav subscription ([route]): that one can miss a nav change
        // (activity backgrounded/recreated while the rider picks a route), which once left Settings
        // showing live ON over a route the extension was correctly showing in route mode.
        val routeLoaded by repository.routeLoaded.collectAsStateWithLifecycle()
        // Whether live search is in charge right now (see [effectiveLive]). Drives every "live
        // on/off" look in the UI (overview + Settings).
        val liveEnabled by repository.liveActive.collectAsStateWithLifecycle(initialValue = repository.isLiveActive())
        // Live position along the route, mirroring the field's math
        // (UpcomingPoisDataType): route length − distance-to-destination. Null when we
        // have no route or no live stream — the overview then drops the position cues.
        val progressMeters: Double? = toDest?.takeIf { routeLength > 0.0 }
            ?.let { (routeLength - it).coerceIn(0.0, routeLength) }

        // The nearby list/radar must scale to the query's ACTUAL reach, not the raw setting:
        // in smart mode the query fetches out to CorridorTuning.maxReachMeters (≫ detourMeters),
        // so a fixed detourMeters here would drop POIs the query surfaced and mis-scale the radar.
        val nearbyRadiusMeters = if (config.smartDistance) {
            CorridorTuning.maxReachMeters(config.detourMeters, smart = true)
        } else {
            config.detourMeters
        }

        // Distances follow the Karoo's own unit preference (imperial vs metric). Threaded into
        // every distance formatter.
        val useImperial by systemImperial.collectAsStateWithLifecycle()

        var screen: Screen by remember { mutableStateOf(initialScreen) }

        // First-run onboarding: if nothing is installed and the welcome hasn't been shown, land
        // on it once. Gated on a persisted flag, not just emptiness, so it never reappears after
        // the rider removes all their regions.
        val onboardingSeen by configStore.onboardingSeen.collectAsStateWithLifecycle(initialValue = true)
        val installedRegions by configStore.installedRegions.collectAsStateWithLifecycle(initialValue = emptySet())
        LaunchedEffect(onboardingSeen, installedRegions) {
            if (!onboardingSeen && installedRegions.isEmpty()) {
                screen = Screen.Welcome
            }
        }
        // Hoisted here so the list scroll position is preserved across navigation to
        // the detail/filter screens and back.
        val waybookListState = rememberLazyListState()
        // Likewise for Settings: opening Regions/Privacy/Feedback drops the SettingsScreen from the
        // composition, so hoist its scroll state here to return the rider to where they were.
        val settingsScrollState = androidx.compose.foundation.rememberScrollState()
        // Position-following flag, hoisted so it SURVIVES a POI-detail round-trip (the Waybook
        // screen leaves the composition there, so a flag living inside it would reset to true on
        // return and yank the rider back to the current position). Only a fresh field-tap
        // (entryTick bump, below) re-arms it; a manual scroll in the list clears it.
        var followPosition by remember { mutableStateOf(true) }

        // Each fresh field-tap (entryTick bump) re-engages position-following and returns to
        // the overview: the rider wants "what's next from here", not wherever they'd scrolled.
        // Skips the initial composition (tick 0) so first launch keeps initialScreen.
        val tick = entryTick.intValue
        LaunchedEffect(tick) {
            if (tick == 0) return@LaunchedEffect
            followPosition = true
            screen = Screen.Waybook
        }

        // Check for an app update once per process on open (silent, WiFi-gated — see loadAppManifest),
        // so the home gear can carry an "update available" sparkle without waiting for a Settings visit.
        LaunchedEffect(Unit) {
            if (!appUpdateChecked) {
                appUpdateChecked = true
                loadAppManifest()
            }
        }
        // A newer release is waiting → drives the Waybook gear dot and the Settings top-bar shortcut.
        val updateAvailable = appCheckState.value is AppUpdateCheck.Available

        when (val s = screen) {
            is Screen.Waybook -> WaybookScreen(
                pois = pois,
                enabledCategories = config.enabledCategories,
                safeWaterOnly = config.safeWaterOnly,
                routeLengthMeters = routeLength,
                routeElevationProfile = routeElevationProfile,
                progressMeters = progressMeters,
                avgSpeedMps = avgSpeed,
                routeState = route,
                riderLocation = rider,
                riderHeading = heading,
                liveEnabled = liveEnabled,
                routeLoaded = routeLoaded,
                nearbyRadiusMeters = nearbyRadiusMeters,
                resupplyGapMeters = config.resupplyGapMeters,
                useImperial = useImperial,
                buildState = buildState,
                installedRegions = installedRegions,
                favoritePoiIds = config.favoritePoiIds,
                favoritesOnly = config.favoritesOnly,
                onToggleFavorite = { poi, fav ->
                    lifecycleScope.launch { configStore.setFavorite(poi.id, fav) }
                },
                onToggleFavoritesFilter = {
                    lifecycleScope.launch { configStore.setFavoritesOnly(!config.favoritesOnly) }
                },
                onBuild = ::runBuild,
                // Turning live on from the overview (route-less only face) arms the route-less
                // preference — the refresher searches on the next GPS tick. No build, so it never
                // greys out the UI.
                onEnableLive = { enableLiveSearch(on = true, routeLoaded = routeLoaded) },
                // The header Live chip toggle: route-less flips the persisted preference; over a
                // route, off drops the force-over-route override, restoring the route's roadbook.
                onToggleLive = { on -> enableLiveSearch(on = on, routeLoaded = routeLoaded) },
                updateAvailable = updateAvailable,
                onOpenSettings = { screen = Screen.Settings },
                onOpenRegions = { screen = Screen.Regions(returnTo = Screen.Waybook) },
                onOpenPoi = { screen = Screen.Detail(it.id) },
                following = followPosition,
                onUserScrolled = { followPosition = false },
                // OSM hours, or a Google result already fetched this session → badge in list.
                hoursOf = { poi -> hoursFor(poi, repository.cachedHours(poi.id)?.hours) },
                listState = waybookListState,
            )

            is Screen.Settings -> {
                // Check for an app update on entering Settings (mirrors the Regions screen's
                // manifest fetch). Keeps the last good value on failure; silent — no spinner.
                LaunchedEffect(Unit) { loadAppManifest() }
                val updateProgress by AppUpdateService.progress.collectAsStateWithLifecycle()
                // Clear a stale terminal (DONE/FAILED) state when re-entering Settings, so a prior
                // attempt doesn't linger over a fresh "update available".
                LaunchedEffect(Unit) { AppUpdateService.clear() }
                val manifest = appManifest.value
                val checkState = appCheckState.value
                // Re-read the "install unknown apps" grant on every resume, not just first
                // composition: returning from the OS settings page (where the rider just granted
                // it) resumes us, and the button must flip "Allow installs" → "Install now".
                var canInstallApp by remember { mutableStateOf(canRequestInstalls()) }
                LifecycleResumeEffect(Unit) {
                    canInstallApp = canRequestInstalls()
                    onPauseOrDispose { }
                }
                SettingsScreen(
                    config = config,
                    buildState = buildState,
                    // No route = live (nearby) mode. Route mode gets rebuild + trashcan; live mode
                    // gets the "Stop live search" control instead. Gated on the route (not
                    // nearbyLive) so the mode is stable from the moment there's no route. Uses
                    // keepsRouteLoaded() so a mid-ride detour (NavigatingToDestination → Detour)
                    // still counts as route-loaded — the roadbook is kept underneath, so the
                    // trashcan to clear it must stay reachable rather than vanish.
                    routeLoaded = routeLoaded,
                    // Live search on/off — one persisted preference across both modes. hasFix gates
                    // whether it can actually run; together they drive the toggle's look.
                    liveEnabled = liveEnabled,
                    hasFix = rider != null,
                    pois = pois,
                    installedSummary = installedSummary(installedRegions),
                    onDetourChange = { m -> lifecycleScope.launch { configStore.setDetour(m) } },
                    onResupplyGapChange = { m -> lifecycleScope.launch { configStore.setResupplyGap(m) } },
                    onCategoryToggle = { c, on ->
                        lifecycleScope.launch { configStore.setCategoryEnabled(c, on) }
                    },
                    onAllCategoriesToggle = { on ->
                        lifecycleScope.launch { configStore.setAllCategories(on) }
                    },
                    onSafeWaterToggle = { on ->
                        lifecycleScope.launch { configStore.setSafeWaterOnly(on) }
                    },
                    onSmartDistanceToggle = { on ->
                        lifecycleScope.launch { configStore.setSmartDistance(on) }
                    },
                    autoBuild = config.autoBuild,
                    onAutoBuildToggle = { on ->
                        lifecycleScope.launch { configStore.setAutoBuild(on) }
                    },
                    themeMode = config.themeMode,
                    onThemeModeChange = { mode ->
                        lifecycleScope.launch { configStore.setThemeMode(mode) }
                    },
                    useImperial = useImperial,
                    updateCheck = checkState,
                    currentVersion = BuildConfig.VERSION_NAME,
                    updateProgress = updateProgress,
                    canInstallApp = canInstallApp,
                    onInstallUpdate = {
                        manifest?.let { AppUpdateService.start(applicationContext, it.latestApkUrl) }
                    },
                    onAllowInstalls = { openUnknownSourcesSettings() },
                    onRetryCheck = { loadAppManifest() },
                    updateAvailable = updateAvailable,
                    onClear = {
                        repository.clear()
                        repository.setBuildState(BuildState.Idle)
                        lifecycleScope.launch {
                            // The trashcan is a full reset: forget this route's cached places AND
                            // its saved favorites so a rebuild starts genuinely fresh.
                            configStore.currentRouteKey()?.let { routeKey ->
                                roadbookCache.removeRoute(routeKey)
                                configStore.forgetRouteFavorites(routeKey)
                            }
                            configStore.clearCurrentRouteKey()
                        }
                    },
                    // Live search toggle: route-less writes the persisted preference, routed writes
                    // the transient force-over-route override. Either way the extension owns every
                    // roadbook/visibility effect (clear, restore, Live flag). No build is kicked off
                    // here — a build sets BuildState.Building, which would grey out the build-input
                    // settings rows until it lands.
                    onToggleLive = { turnOn -> enableLiveSearch(on = turnOn, routeLoaded = routeLoaded) },
                    onOpenRegions = { screen = Screen.Regions(returnTo = Screen.Settings) },
                    onOpenPrivacy = { screen = Screen.PrivacyData },
                    onOpenFeedback = { screen = Screen.Feedback },
                    scrollState = settingsScrollState,
                    onBack = { screen = Screen.Waybook },
                )
            }

            is Screen.Welcome -> WelcomeScreen(
                onChooseRegion = {
                    lifecycleScope.launch { configStore.setOnboardingSeen() }
                    screen = Screen.Regions(returnTo = Screen.Waybook)
                },
                onSkip = {
                    lifecycleScope.launch { configStore.setOnboardingSeen() }
                    screen = Screen.Waybook
                },
            )

            is Screen.Regions -> {
                val installed by configStore.installedRegions
                    .collectAsStateWithLifecycle(initialValue = emptySet())
                val installedVersions by configStore.installedRegionVersions
                    .collectAsStateWithLifecycle(initialValue = emptyMap())
                val onWifi by Connectivity.wifiFlow(applicationContext)
                    .collectAsStateWithLifecycle(initialValue = Connectivity.isOnWifi(applicationContext))
                val live by RegionDownloadService.liveDownload.collectAsStateWithLifecycle()
                val statuses by configStore.downloadStatuses.collectAsStateWithLifecycle(initialValue = emptyList())
                val failed = remember(statuses) {
                    statuses.filter { it.phase == RegionDownloadStatus.Phase.FAILED }
                        .associate { it.regionId to (it.reason ?: "Download failed") }
                }
                // Refresh the manifest once per app process: the cached/seeded list shows
                // instantly and a single background fetch reconciles sizes + dataVersion (→
                // "Update available") and re-derives the Browse list, picking up any newly-
                // published region. Same-session re-entries serve the cache; a newer region or
                // update lands on the next app restart. The spinner shows only when we have no
                // list to display yet (cold, no cache, no bundled seed).
                LaunchedEffect(Unit) {
                    if (!manifestRefreshed) {
                        manifestRefreshed = true
                        loadManifest(showSpinner = regionList.value.isEmpty())
                    }
                }
                RegionsScreen(
                    regions = regionList.value,
                    manifest = regionManifest.value,
                    installedRegions = installed,
                    installedVersions = installedVersions,
                    onWifi = onWifi,
                    manifestLoading = manifestLoading.value,
                    manifestFailed = manifestFailed.value,
                    live = live,
                    failedRegionIds = failed,
                    removingRegionId = removingRegion.value,
                    onDownload = ::downloadRegion,
                    onUpdate = ::updateRegion,
                    onRemove = ::removeRegion,
                    // On-demand refresh: fetch now regardless of the once-per-process gate, and
                    // show the spinner (the list is already populated, but the rider asked, so
                    // surface that work is happening).
                    onRefresh = {
                        manifestRefreshed = true
                        loadManifest(showSpinner = true)
                    },
                    onBack = { screen = s.returnTo },
                )
            }

            is Screen.PrivacyData -> PrivacyDataScreen(onBack = { screen = Screen.Settings })

            is Screen.Feedback -> FeedbackScreen(onBack = { screen = Screen.Settings })

            is Screen.Detail -> {
                val poi = pois.firstOrNull { it.id == s.poiId }
                if (poi == null) {
                    // POI vanished (e.g. cleared while open) — bounce back.
                    screen = Screen.Waybook
                } else {
                    // Offer a Google lookup for any hours-relevant category with a key
                    // configured — whether OSM has hours (the rider can *verify* them) or
                    // not (the original fallback). The screen picks "search" vs "verify".
                    val googleEligible = Category.ofType(poi.type) in GOOGLE_HOURS_CATEGORIES &&
                        BuildConfig.PLACES_API_KEY.isNotEmpty()
                    // "Open on arrival" for the detail view: the estimated arrival time at this
                    // POI, same math as the list row (distance-ahead + average speed). Only for a
                    // POI still ahead on a route; null otherwise → the detail omits the ETA.
                    val detailArrival = progressMeters
                        ?.let { io.resupply.karoo.data.aheadMetersFor(poi, it) }
                        ?.let { io.resupply.karoo.data.etaArrival(it, avgSpeed) }
                    // Stats-panel distance: route distance-ahead with progress; straight-line from
                    // the rider in live/nearby mode (no route). Null = passed (progress but no
                    // crossing ahead) → the panel's absolute fallbacks below don't fire for it.
                    val detailAhead = if (routeLength > 0.0) {
                        progressMeters?.let { io.resupply.karoo.data.aheadMetersFor(poi, it) }
                    } else {
                        rider?.let { io.resupply.karoo.util.haversine(it, LatLng(poi.lat, poi.lng)) }
                    }
                    val detailAscent = progressMeters?.let {
                        io.resupply.karoo.data.ascentForPoi(poi, it, routeElevationProfile)
                    }
                    // Absolute fallbacks ONLY when there's no progress at all (no fix / not started),
                    // so the panel still anchors the POI. With progress, a passed POI shows nothing
                    // rather than a climb-from-start to a stop that's already behind the rider.
                    val noProgress = routeLength > 0.0 && progressMeters == null
                    val detailAlong = if (noProgress) poi.distancesAlongRoute.firstOrNull() else null
                    val detailAscentFromStart = if (noProgress) {
                        io.resupply.karoo.data.ascentFromStartForPoi(poi, routeElevationProfile)
                    } else null
                    PoiDetailScreen(
                        poi = poi,
                        hasRoute = routeLength > 0,
                        arrival = detailArrival,
                        aheadMeters = detailAhead,
                        ascentMeters = detailAscent,
                        alongMeters = detailAlong,
                        ascentFromStartMeters = detailAscentFromStart,
                        useImperial = useImperial,
                        cachedDescription = repository.cachedDescription(poi.id),
                        loadDescription = { fetchDescription(poi) },
                        cachedGoogleHours = repository.cachedHours(poi.id),
                        loadGoogleHours = if (googleEligible) {
                            { fetchGoogleHours(poi) }
                        } else {
                            null
                        },
                        canFavorite = routeLength > 0,
                        isFavorite = poi.id in config.favoritePoiIds,
                        onToggleFavorite = { fav ->
                            lifecycleScope.launch { configStore.setFavorite(poi.id, fav) }
                        },
                        onNavigate = { navigateToPoi(poi) },
                        onBack = { screen = Screen.Waybook },
                    )
                }
            }
        }
    }

    /**
     * Start navigation to [poi] the same way tapping its map pin does: dispatch a
     * [LaunchPinDrop] with the POI's symbol. The Karoo drops a pin and routes to it as a
     * detour; the loaded route stays underneath and resumes on arrival (the extension's
     * nav watcher treats NavigatingToDestination as route-preserving). Then background the
     * app so the map/navigation comes forward — moveTaskToBack (not finish) keeps this
     * singleTop activity and its composition alive for the next field tap.
     */
    private fun navigateToPoi(poi: Poi) {
        progressSystem.dispatch(LaunchPinDrop(poi.toSymbol()))
        moveTaskToBack(true)
    }

    /**
     * Build on a data-field tap ([ACTION_BUILD]). A route build if one is loaded, otherwise a
     * nearby build around the rider — the field prompt ("Tap for nearby") made that intent
     * explicit, so this is never a surprise search. [BuildController] itself picks route vs
     * nearby from the live nav state; we just trigger it.
     *
     * One case we *don't* auto-build: no route AND no location fix. A nearby build would just
     * spin on "Waiting for GPS…" and fail, so we drop the rider on the overview instead — its
     * [NearbyReadyState] shows a "Waiting for GPS signal" face with the Find button disabled
     * until a fix lands, at which point the button enables and they can search.
     *
     * The observed [routeState]/[riderLocation] flows are still at their initial values at
     * intent time (the [progressSystem] connection hasn't emitted yet on a cold launch), so we
     * can't read them synchronously here. Resolve both once over a short-lived connection,
     * bounded so a tap never hangs, then decide.
     */
    private fun buildFromField() = lifecycleScope.launch {
        val hasRoute = routeState.value is RouteState.Loaded
        val hasFix = riderLocation.value != null
        // Fast path: a flow already settled to a usable value → build without re-resolving.
        if (hasRoute || hasFix) return@launch runBuild()

        val resolved = withKarooConnection(applicationContext) { system ->
            val route = withTimeoutOrNull(STATE_READ_TIMEOUT_MS) {
                system.awaitOnce<OnNavigationState>()
            }?.state?.toRouteState()
            if (route is RouteState.Loaded) return@withKarooConnection true
            // No route: only build if a location fix is actually available.
            withTimeoutOrNull(STATE_READ_TIMEOUT_MS) {
                system.awaitOnce<OnLocationChanged>()
            } != null
        } ?: false

        // Only build once we have a route or a fix. With neither, do nothing here: the overview's
        // "Waiting for GPS signal" face (driven by the live riderLocation flow) carries the state
        // and enables its Find button the moment a fix arrives — no error, no timeout to explain.
        if (resolved) runBuild()
    }

    /**
     * Turn live (nearby) search on/off. A loaded route takes precedence over the persisted
     * preference, so the toggle writes a different knob depending on context:
     *  - route-less → the persisted [ResupplyConfig.liveSearchEnabled] (sticky, survives restarts);
     *  - route loaded → the transient [ResupplyRepository.forceLiveOverRoute] override (in-memory,
     *    reset by the extension on route change/removal), so forcing live over a route never changes
     *    the rider's route-less preference.
     * Deliberately does NOT build: the extension's watchers own the roadbook effects
     * (clear/restore/Live flag) and the background refresher starts searching on its own, so flipping
     * never enters a BuildState.Building that would grey out the build-input settings rows. The lone
     * UI nicety is clearing a stale build error on ON, so the overview shows the searching face rather
     * than a leftover error while the refresher spins up (the refresher also clears it once a fix
     * arrives, but not before — so we do it here for the no-fix case).
     */
    private fun enableLiveSearch(on: Boolean, routeLoaded: Boolean) {
        if (routeLoaded) {
            repository.setForceLiveOverRoute(on)
        } else {
            lifecycleScope.launch { configStore.setLiveSearchEnabled(on) }
        }
        if (on && repository.buildState.value is BuildState.Error) {
            repository.setBuildState(BuildState.Idle)
        }
    }

    /**
     * Build from the app by spinning up a short-lived Karoo connection. Builds whatever context
     * applies (route roadbook if a route is loaded, else a nearby set) and does NOT touch the live
     * search preference — that's managed only by [enableLiveSearch]. Used by the route face's "Find
     * places" button and the data-field entry.
     */
    private fun runBuild() {
        repository.setBuildState(BuildState.Building("Connecting…"))
        val system = KarooSystemService(applicationContext)
        system.connect { connected ->
            if (!connected) {
                repository.setBuildState(BuildState.Error("Karoo not connected"))
                return@connect
            }
            lifecycleScope.launch {
                BuildController(system, configStore, repository, roadbookCache, query.await()).runBuild()
                system.disconnect()
            }
        }
    }

    /**
     * Fetch a place description via the Karoo HTTP bridge (works over the paired
     * phone, not just WiFi), caching the result so re-opening is instant and it
     * survives offline. Uses a short-lived connection like [runBuild].
     */
    private suspend fun fetchDescription(poi: Poi): String? {
        repository.cachedDescription(poi.id)?.let { return it }
        return withKarooConnection(applicationContext) { system ->
            WikipediaClient(system).summaryFor(poi.tags["wikipedia"])
                ?.also { repository.cacheDescription(poi.id, it) }
        }
    }

    /**
     * Live opening-hours lookup via Google Places — the "search" fallback when OSM has no
     * hours, and the "verify" path when it does. The Place ID is cached (allowed by Maps
     * ToS); the hours are returned for display but never persisted. Short-lived connection
     * like [fetchDescription].
     */
    private suspend fun fetchGoogleHours(poi: Poi): PlacesClient.Result? {
        // Serve a still-fresh cached fetch (performance cache) without a network call — but
        // only when it actually carries hours. A cached *empty* result would otherwise make
        // "Check again" a no-op for the TTL window; let it fall through to a real re-query
        // (the cached Place ID still skips the Text Search, so it's one cheap call).
        repository.cachedHours(poi.id)?.takeIf { it.hours.hasHours }?.let { return it }
        return withKarooConnection(applicationContext) { system ->
            PlacesClient(system)
                .hoursFor(
                    name = poi.name,
                    lat = poi.lat,
                    lng = poi.lng,
                    knownPlaceId = repository.cachedPlaceId(poi.id),
                )
                ?.also {
                    repository.cachePlaceId(poi.id, it.placeId) // Place ID: persisted
                    repository.cacheHours(poi.id, it)           // hours: memory, short TTL
                }
        }
    }

    /**
     * A short "what's installed" line for the Settings → Data row. The set is reconciled
     * from the DB, so it's exactly what's installed — empty only on the lean edition before
     * any download. One or two labels are spelled out; more collapse to "France +N".
     */
    private fun installedSummary(installed: Set<String>): String {
        if (installed.isEmpty()) return "No regions yet: download one"
        val labels = installed.mapNotNull { id -> regionList.value.firstOrNull { it.id == id }?.label }
        if (labels.isEmpty()) return "No regions yet: download one"
        return when {
            labels.size <= 2 -> labels.sorted().joinToString(", ")
            else -> "${labels.sorted().first()} +${labels.size - 1}"
        }
    }

    /**
     * Make the persisted installed-region set exactly match the live DB (the source of
     * truth). Run once at startup after the DB is opened/seeded, this subsumes: the
     * first-run record of the bundled seed's regions, the reset after a version-bump reseed
     * (which drops downloaded regions), and recovery from a crash mid-install. Without it,
     * config could claim regions the DB no longer has, or miss the bundled ones.
     */
    private suspend fun reconcileInstalledRegions() {
        val dbRegions = PoiDatabase.installedRegionIdsFromDb(applicationContext)
        if (dbRegions != configStore.installedRegions.first()) {
            Timber.d("reconciling installed regions to DB: $dbRegions")
            configStore.setInstalledRegions(dbRegions)
        }
        val dbVersions = PoiDatabase.installedRegionVersionsFromDb(applicationContext)
        if (dbVersions != configStore.installedRegionVersions.first()) {
            Timber.d("reconciling installed region versions to DB: $dbVersions")
            configStore.setInstalledRegionVersions(dbVersions)
        }
    }

    /**
     * Fetch the region manifest (per-region sizes/counts + dataVersion for "update available").
     * Runs once per process on first Regions entry, and on demand via the header refresh button;
     * either way it picks up a newly-published rebuild. Keeps the last good value on failure.
     * [showSpinner] gates the loading row — false for a silent background refresh when we already
     * have a manifest to display. A fetch already in flight is a no-op, so the auto-refresh and a
     * refresh tap can't race into two concurrent requests.
     */
    private fun loadManifest(showSpinner: Boolean = true) {
        // Guard on a dedicated in-flight flag, not manifestLoading: a silent refresh
        // (showSpinner = false) never sets manifestLoading, so that alone wouldn't block a
        // concurrent refresh tap.
        if (manifestFetching) return
        manifestFetching = true
        if (showSpinner) manifestLoading.value = true
        manifestFailed.value = false
        lifecycleScope.launch {
            try {
                // Always attempt the fetch: the phone bridge doesn't surface as an Android network,
                // so the only way to know we can reach the internet through it is to try. failFast
                // caps the wait (~12 s, not the full 30 s bridge timeout) so a truly-dead state
                // surfaces the offline banner reasonably quickly without blocking a live bridge.
                val manifest = withKarooConnection(applicationContext) { system ->
                    RegionCatalogClient(system).fetchManifest(failFast = true)
                }
                if (manifest == null) {
                    // Only surface a failure when we have nothing to show; a failed background
                    // refresh silently keeps the last good manifest.
                    if (regionManifest.value.isEmpty()) manifestFailed.value = true
                } else {
                    regionManifest.value = manifest.regions.associateBy { it.id }
                    // The manifest is now the authoritative Browse list; re-derive it and persist to
                    // disk so the next cold start renders from it (superseding the bundled seed).
                    regionList.value = manifest.toRegions()
                    RegionManifestCache.save(applicationContext, manifest)
                }
            } finally {
                manifestLoading.value = false
                manifestFetching = false
            }
        }
    }

    /**
     * Fetch the app release manifest (the same manifest.json the Karoo store reads) so Settings
     * can offer an in-app update. Small JSON over the Karoo bridge; keeps the last good value on
     * failure — a failed check just leaves the Update section absent.
     */
    private fun loadAppManifest() {
        // The check resolves the newest app release via the GitHub API and reads its manifest over
        // a direct OkHttp connection — that needs WiFi (the bridge can't carry the releases listing
        // under its size cap, and the APK download needs WiFi anyway). Off WiFi, don't try: keep
        // the last good result, else say so plainly.
        if (!Connectivity.isOnWifi(applicationContext)) {
            if (appManifest.value == null) {
                appCheckState.value = AppUpdateCheck.Failed("Connect to Wi‑Fi to check for updates.")
            }
            return
        }
        // Only show the "Checking…" state when we have nothing better on screen; a silent refresh
        // over an existing result keeps that result visible until the new one lands.
        if (appManifest.value == null) appCheckState.value = AppUpdateCheck.Checking
        lifecycleScope.launch {
            val manifest = withContext(Dispatchers.IO) { AppUpdateClient().fetchManifest() }
            if (manifest != null) {
                appManifest.value = manifest
                appCheckState.value = if (AppUpdateClient.isNewer(manifest)) {
                    AppUpdateCheck.Available(
                        run {
                            val notes = releaseNotes(manifest.releaseNotes)
                            AppUpdateInfo(
                                versionName = manifest.latestVersion,
                                whatsNew = notes.firstOrNull().orEmpty(),
                                notes = notes,
                            )
                        },
                    )
                } else {
                    AppUpdateCheck.UpToDate
                }
            } else if (appManifest.value == null) {
                // Nothing good to fall back to → surface the failure (retryable). On WiFi but the
                // fetch still failed: a network/parse problem, not connectivity.
                appCheckState.value = AppUpdateCheck.Failed("Couldn't check for updates. Try again.")
            }
        }
    }

    /**
     * Route the rider to the OS "install unknown apps" permission for us, so the in-app updater
     * can drive the installer. Needed once when [android.content.pm.PackageManager.canRequestPackageInstalls]
     * is false; the setting page is per-app on Android O+.
     */
    /**
     * The release-note bullets as plain prose: each `* `/`- ` line, with markdown links
     * `[text](url)` reduced to their text and `(#nn)`/`(hash)` refs dropped — the CHANGELOG is
     * release-please Markdown, but the settings row + changelog dialog show plain text. First
     * entry feeds the inline "what's new" line; the whole list feeds the dialog.
     */
    private fun releaseNotes(notes: String): List<String> =
        notes.lineSequence()
            .filter { it.trimStart().startsWith("* ") || it.trimStart().startsWith("- ") }
            .map { line ->
                line.trim().removePrefix("* ").removePrefix("- ")
                    .replace(Regex("""\[([^\]]+)\]\([^)]*\)"""), "$1") // [text](url) -> text
                    .replace(Regex("""\s*\(#\d+\)"""), "")             // drop (#123) PR refs
                    .replace(Regex("""\s*\(\[[0-9a-f]{6,}\]\([^)]*\)\)"""), "") // drop ([hash](url))
                    .replace(Regex("""\s{2,}"""), " ")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .toList()

    /** Whether the OS grants us "install unknown apps" (always true pre-O, where it's implicit). */
    private fun canRequestInstalls(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun openUnknownSourcesSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            android.net.Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }
            .onFailure { Timber.e(it, "couldn't open unknown-sources settings") }
    }

    /**
     * Start downloading [region] in the foreground [RegionDownloadService] (direct WiFi
     * transport). The service owns progress/state — it survives the picker closing and the
     * screen sleeping — and the UI observes its live flow + the persisted status.
     */
    private fun downloadRegion(region: Region) {
        RegionDownloadService.start(applicationContext, region.id, region.label)
    }

    /**
     * Refresh an installed region to the latest data: the service removes its rows then
     * re-downloads and merges, as one foreground unit of work (survives screen sleep, shows
     * the same progress as a fresh download). The reconcile/on-success write updates the
     * stored data version, so the Update affordance clears once done.
     */
    private fun updateRegion(region: Region) {
        RegionDownloadService.startUpdate(applicationContext, region.id, region.label)
    }

    /** Remove an installed region's POIs, then drop it from the installed set. */
    private fun removeRegion(region: Region) {
        removingRegion.value = region.id
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                PoiDatabase.removeRegion(applicationContext, region.id)
            }
            configStore.removeInstalledRegion(region.id)
            configStore.setInstalledRegionVersions(
                PoiDatabase.installedRegionVersionsFromDb(applicationContext),
            )
            configStore.clearDownloadStatus(region.id)
            removingRegion.value = null
        }
    }

    private val removingRegion = androidx.compose.runtime.mutableStateOf<String?>(null)

    private companion object {
        // Bounded wait for the nav/location state on a field-tap build decision, so a tap
        // never hangs while the Karoo connection settles.
        const val STATE_READ_TIMEOUT_MS = 5_000L

        // Categories where opening hours matter enough to spend a Google lookup — every
        // named business with a real schedule. Excluded: WATER/TOILET (no business hours,
        // generic names that resolve badly on Text Search).
        val GOOGLE_HOURS_CATEGORIES = setOf(
            Category.SUPERMARKETS, Category.CAFE_BAKERY, Category.RESTAURANTS, Category.FUEL,
            Category.ICE_CREAM, Category.HOTELS, Category.BIKE, Category.PHARMACY,
            Category.ATM, Category.CAMPGROUND,
        )
    }
}
