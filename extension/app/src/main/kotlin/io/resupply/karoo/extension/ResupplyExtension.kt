package io.resupply.karoo.extension

import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.internal.Emitter
import io.hammerhead.karooext.models.HideSymbols
import io.hammerhead.karooext.models.MapEffect
import io.hammerhead.karooext.models.OnNavigationState
import io.hammerhead.karooext.models.ShowSymbols
import io.resupply.karoo.BuildConfig
import io.resupply.karoo.build.BuildController
import io.resupply.karoo.build.BuildState
import io.resupply.karoo.build.promoteCachedRoadbook
import io.resupply.karoo.build.refetchThresholdMeters
import io.resupply.karoo.data.Category
import io.resupply.karoo.data.ConfigStore
import io.resupply.karoo.data.PoiDatabase
import io.resupply.karoo.data.PoiQuery
import io.resupply.karoo.data.RoadbookCache
import io.resupply.karoo.data.ResupplyRepository
import io.resupply.karoo.data.keepsRouteLoaded
import io.resupply.karoo.util.LatLng
import io.resupply.karoo.util.haversine
import io.resupply.karoo.util.locationFlow
import io.resupply.karoo.util.withKarooConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * The Resupply map-layer extension.
 *
 * - `onBonusAction("build")` triggers a build for the current route/location.
 * - `startMap` observes the shared [ResupplyRepository] and draws the built POIs
 *   as map pins, redrawing whenever a build updates them.
 */
class ResupplyExtension : KarooExtension("resupply", BuildConfig.VERSION_NAME) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: ResupplyRepository
    private lateinit var configStore: ConfigStore
    private lateinit var roadbookCache: RoadbookCache
    private lateinit var query: Deferred<PoiQuery>

    // Shared, connected system service the data field streams route progress from.
    // Connected in onCreate, disconnected in onDestroy.
    private lateinit var karooSystem: KarooSystemService

    // Whether a route is currently loaded. The nearby refresher only runs route-less (a route
    // build is a deliberate one-shot along a fixed polyline). Atomic: written by the nav
    // consumer thread, read by the refresher loop.
    private val routeLoaded = java.util.concurrent.atomic.AtomicBoolean(false)
    // The rider's ROUTE-LESS live preference (ResupplyConfig.liveSearchEnabled), mirrored into an
    // Atomic so the refresher/ticker/radius loops read it synchronously without collecting the flow.
    // It only decides the route-less mode; a loaded route takes precedence (see [liveActive] /
    // [forceLiveOverRoute]). Seeded false and hydrated by [watchLiveSearch] the moment the stored
    // value lands — so a cold boot never fires a nearby query before we know the rider's preference
    // (which would show resupply the moment they wanted it off; cf. issue #152).
    private val liveEnabled = java.util.concurrent.atomic.AtomicBoolean(false)
    // Transient override: "force live (nearby) search over the loaded route". NOT persisted; set by
    // the in-route live toggle and reset to false by [watchNavState] on every route change/removal,
    // so a loaded route always defaults to route mode and the route-less preference takes back over
    // once there's no route. Only meaningful while a route is loaded. See [liveActive].
    private val forceLiveOverRoute = java.util.concurrent.atomic.AtomicBoolean(false)
    // Identity of the last route we saw navigating (name + distance), so we can tell a genuine
    // route *change* from repeated events for the same route. Null when route-less.
    @Volatile private var lastRouteKey: String? = null
    // The last route we saw navigating (polyline + distance), so a radius-change rebuild can target
    // it directly without re-reading nav state (which mid-ride often doesn't re-emit). Null when
    // route-less. Written by the nav consumer, read by the radius watcher.
    @Volatile private var lastRoute: OnNavigationState.NavigationState.NavigatingRoute? = null
    // Lifetime consumer id for the nav-state watcher (removed in onDestroy).
    private var navConsumerId: String? = null

    // Last location the nearby refresher queried around. Shared between the move-driven collector
    // and the periodic tick so both re-query the same center; null when route-less tracking hasn't
    // started (or a route is loaded). Volatile: written/read from separate refresher coroutines.
    @Volatile private var lastFetchCenter: LatLng? = null

    override fun onCreate() {
        super.onCreate()
        repository = ResupplyRepository.get(applicationContext)
        configStore = ConfigStore(applicationContext)
        roadbookCache = RoadbookCache.get(applicationContext)
        // PoiDatabase.get() seeds the ~310k-row Germany DB on first launch; that's far too
        // slow for the main thread (ANRs the service). Build it off-thread and hand out a
        // Deferred so a build triggered before the seed finishes awaits it instead of
        // racing an uninitialized query.
        query = scope.async { PoiQuery(PoiDatabase.get(applicationContext)) }

        karooSystem = KarooSystemService(applicationContext)
        karooSystem.connect { connected ->
            Timber.d("karooSystem connected=$connected")
            if (connected) {
                watchNavState()
                watchLiveSearch()
                watchForceLiveOverRoute()
                startNearbyRefresher()
                startRadiusChangeWatcher()
                startNearbyTicker()
                startRegionInstallWatcher()
            }
        }
    }

    /**
     * Track route-loaded state for the extension's lifetime and keep the roadbook in step with
     * navigation. When a (new or changed) route loads, [realizeRoadbookForRoute] shows its cached
     * roadbook instantly or, failing that, auto-builds or clears to the build prompt; when
     * navigation ends, the route roadbook is dropped. Either way the overview reflects the current
     * context with no manual rebuild. [realizeRoadbookForRoute] is the single authority on the
     * outcome and reads the live-search state itself, so route events are handed to it
     * unconditionally — the nav IPC thread never branches on the asynchronously-mirrored
     * [liveEnabled] (which could lag a toggle and skip an auto-build). Lives here — not in
     * [startMap] — because the map layer is subscribed/cancelled as the ride view comes and goes,
     * but this must run whenever the extension is alive so the refresher's gate stays current.
     */
    private fun watchNavState() {
        navConsumerId = karooSystem.addConsumer<OnNavigationState> { event ->
            val state = event.state
            // A detour (NavigatingToDestination) still has the route loaded underneath, so it
            // counts as "routing" for the refresher gate — otherwise the nav watcher would clear
            // routeLoaded and the nearby refresher would wrongly start live mode mid-detour. Live
            // engages only when the route is genuinely removed (Idle). See [keepsRouteLoaded].
            val nowRouting = state.keepsRouteLoaded()
            routeLoaded.set(nowRouting)
            repository.setRouteLoadedMirror(nowRouting)

            // A detour to a tapped POI (NavigatingToDestination) drops the route context from the
            // event, but the original route is still loaded underneath and resumes when the detour
            // ends. Clearing the roadbook here would cost the rider their whole roadbook +
            // favorites for a quick side-trip, then force a rebuild on rejoin. So we leave the
            // roadbook — and lastRouteKey — untouched during the detour; the fields show an "on a
            // detour" note and recover automatically on resume.
            when (state) {
                is OnNavigationState.NavigationState.NavigatingToDestination -> return@addConsumer

                is OnNavigationState.NavigationState.NavigatingRoute -> {
                    // Hold the current route so a radius-change rebuild can target it directly
                    // (no nav re-read). Updated on every event so the polyline stays fresh.
                    lastRoute = state
                    // Cheap change-detector only: name+distance is enough to tell "same route as the
                    // last event" from "a new/changed route", so we don't decode+hash the polyline on
                    // every repeated NavigatingRoute event. The authoritative route match (and the
                    // cache lookup) happens in realizeRoadbookForRoute via the polyline hash — this
                    // key just decides whether to bother. Same route reloaded keeps whatever is
                    // showing (its roadbook, or a prompt if never built).
                    val key = "${state.name}|${state.routeDistance}"
                    if (key != lastRouteKey) {
                        lastRouteKey = key
                        // A new/changed route always starts in route mode: drop any transient
                        // force-live-over-route override from the previous route so the roadbook —
                        // not a nearby set — is what loads. (A repeated event for the SAME route
                        // doesn't reach here, so a forced-live session the rider just enabled on this
                        // route survives mid-ride re-emits.)
                        forceLiveOverRoute.set(false)
                        repository.setForceLiveOverRoute(false)
                        // Route mode now owns the roadbook: drop the nearby "Live" flag NOW (not on
                        // the next location tick) so the header can't briefly show the nearby "Live"
                        // chip alongside route-mode UI after leaving a route-less live session.
                        repository.setNearbyLive(false)
                        // Always hand the new/changed route to realizeRoadbookForRoute — it is the
                        // single authority on the outcome and re-reads the live-search state itself
                        // (forced live → leave the live set alone; otherwise promote the cache or
                        // auto-build). Gating here on the mirrored flags would reintroduce a race:
                        // this runs on the nav IPC thread while they're mirrored asynchronously, so a
                        // route event arriving just after a toggle could read a stale value and
                        // silently skip the auto-build, leaving the rider to tap "Find places".
                        // Deferring the decision to realization time removes that window.
                        realizeRoadbookForRoute(state)
                    }
                }

                is OnNavigationState.NavigationState.Idle -> {
                    // Navigation truly ended (not a detour). The route no longer takes precedence, so
                    // we fall back to the rider's route-less preference. Either way the route's
                    // roadbook must go NOW — leaving it would strand route-positioned POIs (anchored
                    // to the route strip, framed as "distance along route") on a route that no longer
                    // exists until the next GPS tick happened to swap them. Drop any force-over-route
                    // override too — it was scoped to the route that just ended.
                    //   - live OFF → clear to the pre-search invitation, done.
                    //   - live ON  → clear AND reset lastFetchCenter so the refresher refetches from
                    //                scratch; the overview shows the searching / "Waiting for GPS"
                    //                face until it repopulates (mirrors watchLiveSearch's ON branch).
                    forceLiveOverRoute.set(false)
                    repository.setForceLiveOverRoute(false)
                    if (lastRouteKey != null && repository.pois.value.isNotEmpty()) {
                        Timber.d("navigation ended → clearing route roadbook")
                        repository.clear()
                        repository.setBuildState(BuildState.Idle)
                    }
                    // routeLoaded is already false here, so liveActive() reads the persisted
                    // route-less preference; reset the refetch center so live mode starts clean.
                    if (liveActive()) lastFetchCenter = null
                    lastRouteKey = null
                    lastRoute = null
                }
            }
        }
    }

    /**
     * Whether the nearby refresher is in charge right now — the precedence rule (see [effectiveLive]):
     * a loaded route wins, so with a route on the refresher runs only when the rider forced live over
     * it ([forceLiveOverRoute]); route-less it follows the persisted preference ([liveEnabled]). Off →
     * a route owns the roadbook (or route-less shows the pre-search invitation) and the nearby loops
     * stand down. Read synchronously by the refresher/ticker/radius loops and the realization guard.
     */
    private fun liveActive(): Boolean =
        io.resupply.karoo.data.effectiveLive(
            routeLoaded = routeLoaded.get(),
            forceLiveOverRoute = forceLiveOverRoute.get(),
            liveSearchEnabled = liveEnabled.get(),
        )

    /**
     * Single owner of the persisted route-less preference's runtime effects. Follows
     * [ResupplyConfig.liveSearchEnabled], mirrors it into the [liveEnabled] Atomic the nearby loops
     * read and the repository's read-side flow. Because a loaded route takes precedence, flipping the
     * persisted preference only drives live state when route-less — the in-route toggle writes the
     * transient [forceLiveOverRoute] override instead, whose effects live in [watchForceLiveOverRoute].
     *
     * Route-less transitions:
     *  - OFF → return to the pre-search state (clear the nearby set), drop the "Live" flag.
     *  - ON → clear the shown set and reset the refetch center so the nearby face starts clean while
     *    the refresher takes over (it only swaps the set on a GPS tick after the rider moves, which
     *    may never come stationary / with no fix, so without the clear a prior build would linger).
     *
     * With a route loaded a persisted flip changes nothing on screen (route mode owns the roadbook):
     * we only update the mirrors. The new preference takes effect once the route is removed. The
     * first emission is the *stored* value (not a neutral default), so it only hydrates — no
     * clear/restore — and genuine transitions after that drive the side effects.
     */
    private fun watchLiveSearch() {
        scope.launch {
            var seeded = false
            configStore.config
                .map { it.liveSearchEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    liveEnabled.set(enabled)
                    repository.setLiveSearchEnabledMirror(enabled)
                    if (!seeded) {
                        // Boot hydration only: adopt the stored value without treating it as a
                        // toggle. The nav watcher + refresher produce the right state from here.
                        seeded = true
                        return@collect
                    }
                    // A loaded route takes precedence: the persisted preference doesn't drive live
                    // state while routing, so don't touch the shown roadbook. It only matters again
                    // once the route is removed (handled by the nav watcher's Idle fallback).
                    if (routeLoaded.get()) return@collect
                    if (!enabled) {
                        // Route-less, live OFF: return to the pre-search state. Drop the "Live" flag
                        // NOW, not on the next location tick — the refresher stands down (liveActive
                        // is false) and won't fire setNearbyLive(false) until the rider moves, so a
                        // stale "Live" chip would otherwise linger after toggling off while stationary.
                        repository.setNearbyLive(false)
                        if (repository.pois.value.isNotEmpty()) repository.clear()
                        repository.setBuildState(BuildState.Idle)
                    } else {
                        // Route-less, live ON: reset the shown set NOW so the nearby face starts
                        // clean. Whatever is in [repository.pois] belongs to a prior build; from here
                        // the refresher owns the set, but it only replaces it on a GPS tick after the
                        // rider moves (never, if stationary / no fix), so without this clear the old
                        // POIs leak into live mode. Reset lastFetchCenter so the next fix refetches
                        // from scratch; the overview shows "Waiting for GPS signal" until it repopulates.
                        lastFetchCenter = null
                        if (repository.pois.value.isNotEmpty()) repository.clear()
                        repository.setBuildState(BuildState.Idle)
                    }
                }
        }
    }

    /**
     * Owner of the transient [forceLiveOverRoute] override's runtime effects — the in-route "search
     * nearby over the loaded route" toggle. The override only matters with a route loaded (it's reset
     * by the nav watcher on route change/removal), so the first emission is a seed and genuine flips
     * drive the same clear/restore the route-less preference does, but against the loaded route:
     *  - ON → clear the route roadbook and reset the refetch center so the nearby face starts clean
     *    and the refresher takes over.
     *  - OFF → restore THIS route's cached roadbook via [realizeRoadbookForRoute] (no rebuild).
     *
     * Observing the repository flow (written by the activity/field) keeps one place reacting no
     * matter where the toggle came from, mirroring [watchLiveSearch].
     */
    private fun watchForceLiveOverRoute() {
        scope.launch {
            var seeded = false
            // StateFlow already conflates equal values, so no distinctUntilChanged needed.
            repository.forceLiveOverRoute
                .collect { force ->
                    // Mirror into the Atomic the refresher/ticker/radius loops read synchronously via
                    // liveActive() — on EVERY emission (incl. the seed), before the guards below. The
                    // app/field write the override through repository.forceLiveOverRoute; without this
                    // mirror liveActive() would never see a forced-live enable (only watchNavState ever
                    // cleared the Atomic, never set it), so the refresher stayed down and the overview
                    // stuck on "No places nearby" over a loaded route.
                    forceLiveOverRoute.set(force)
                    if (!seeded) {
                        seeded = true
                        return@collect
                    }
                    // Only meaningful with a route loaded; the nav watcher resets it to false on
                    // route change/removal (which re-enters route mode on its own), so a reset while
                    // route-less is a no-op here.
                    if (!routeLoaded.get()) return@collect
                    if (force) {
                        // Forcing live over the route: clear the route roadbook and let the refresher
                        // repopulate from the next fix. Same rationale as watchLiveSearch's ON branch.
                        lastFetchCenter = null
                        if (repository.pois.value.isNotEmpty()) repository.clear()
                        repository.setBuildState(BuildState.Idle)
                    } else {
                        // Back to route mode: drop the "Live" flag now and re-show the route roadbook.
                        repository.setNearbyLive(false)
                        lastRoute?.let { realizeRoadbookForRoute(it) }
                    }
                }
        }
    }

    /**
     * A (new or changed) route just loaded: show its roadbook instantly if we've built it before.
     * Looks the route up in [RoadbookCache] by its full build key and, on a hit, promotes the
     * cached POIs into the live set with no DB query and no rebuild tap — so the data field jumps
     * straight from "Tap to build" to showing places the moment the route is on screen. On a miss
     * the previous roadbook is cleared, leaving the field's build prompt for this new context.
     *
     * Runs off the nav-consumer thread (the promotion touches DataStore/disk). A stale build state
     * is reset either way so a leftover "Success" from the last route can't linger.
     */
    private fun realizeRoadbookForRoute(state: OnNavigationState.NavigationState.NavigatingRoute) {
        scope.launch {
            // Authoritative live read at realization time (not on the caller's thread): if the rider
            // has forced live over this route, the shown set is a nearby set the refresher owns —
            // don't promote/clear/auto-build for the route. Turning the force off later re-enters
            // here via watchForceLiveOverRoute and restores THIS route's roadbook. (liveActive() with
            // a route loaded is exactly forceLiveOverRoute.)
            if (liveActive()) return@launch
            val config = configStore.config.first()
            val regions = configStore.installedRegions.first()
            val hit = promoteCachedRoadbook(
                routePolyline = state.routePolyline,
                routeDistance = state.routeDistance,
                routeElevationPolyline = state.routeElevationPolyline,
                config = config,
                installedRegions = regions,
                repository = repository,
                roadbookCache = roadbookCache,
                configStore = configStore,
            )
            if (!hit) {
                // Re-check the live state: the early return above covers forced-live at entry, but
                // this coroutine suspended on config/region reads, so the force could have flipped on
                // since — never auto-build into a live session.
                if (config.autoBuild && !liveActive()) {
                    // New route, nothing cached, auto-build on → build it for the rider with no tap.
                    // Same known-route path the radius watcher uses (won't fall through to a nearby
                    // build if nav state doesn't re-emit) and serialized through BuildController's
                    // mutex, so it can't race a concurrent radius-change rebuild. rebuildForRoute
                    // publishes Building/Success/Error, so the field shows progress on its own.
                    BuildController(karooSystem, configStore, repository, roadbookCache, query.await())
                        .rebuildForRoute(state.routePolyline, state.routeDistance, state.routeElevationPolyline)
                } else {
                    // Auto-build off: drop any prior roadbook so the field prompts to build for this
                    // route rather than showing the last route's places.
                    if (repository.pois.value.isNotEmpty()) repository.clear()
                    repository.setBuildState(BuildState.Idle)
                }
            }
        }
    }

    /**
     * Background nearby refresh: while riding without a route, keep the nearest POIs fresh as
     * the rider moves — no manual rebuild. Runs for the extension's lifetime (NOT tied to the
     * transient map layer). Distance-driven, not a timer: refetch once the rider has moved past
     * [refetchThresholdMeters] (half the detour radius, floored). Silent — no clear/flash, no
     * notification, no BuildState churn — so it never disturbs the ride. Keeps the last set on
     * an empty result or a query failure.
     */
    private fun startNearbyRefresher() {
        scope.launch {
            karooSystem.locationFlow().collect { loc ->
                if (!liveActive()) {
                    // Live search off: a route owns the roadbook, or route-less shows the pre-search
                    // invitation → not our job. Reset so re-enabling live refetches.
                    lastFetchCenter = null
                    repository.setNearbyLive(false)
                    return@collect
                }
                val here = LatLng(loc.lat, loc.lng)
                val config = configStore.config.first()

                // We're route-less with a fix and something to search → auto-refresh is active.
                // Set the "Live" flag now (not only on a changed refetch) so the badge reflects
                // "tracking you", including right after a manual nearby build. It stays true
                // until a route loads or the roadbook is cleared.
                repository.setNearbyLive(true)
                // A fix just arrived → a "No GPS signal" error from an earlier failed attempt is
                // now stale. Clear it (Idle) so the overview/Settings banner drops without a
                // manual rebuild. Only touch an Error — never clobber a Building/Success.
                if (repository.buildState.value is BuildState.Error) {
                    repository.setBuildState(BuildState.Idle)
                }

                val threshold = refetchThresholdMeters(config.detourMeters, config.smartDistance)
                val moved = lastFetchCenter?.let { haversine(it, here) } ?: Double.MAX_VALUE
                if (moved < threshold) return@collect

                refreshNearbyAt(here, config)
            }
        }
    }

    /**
     * Re-run the search when the rider changes the search radius (the detour distance or the
     * smart-distance toggle) so the shown POIs never go stale under a changed setting — the rider
     * might not think to rebuild, so we do it for them:
     *  - route loaded, with a roadbook already built → rebuild that KNOWN route via
     *    [BuildController.rebuildForRoute] (the new radius is a cache miss → recompute + re-cache).
     *    We target the held [lastRoute] directly rather than re-reading nav state: mid-ride the nav
     *    state often doesn't re-emit, so a re-read would time out and fall through to a nearby build,
     *    clobbering the route roadbook. (No build if nothing's built yet — a route build is
     *    deliberate; a radius change shouldn't start one unasked.)
     *  - route-less (live) → re-query at the last center via [refreshNearbyAt].
     * Watches only those two config fields (via [distinctUntilChanged] on the pair) so unrelated
     * writes — category toggles, theme — don't trigger a re-query. Drops the initial emission (not a
     * change). The detour slider commits to config only on release (see SettingsScreen), so a drag
     * lands here as a single settled value — no debounce needed to coalesce intermediate steps.
     */
    private fun startRadiusChangeWatcher() {
        scope.launch {
            configStore.config
                .map { it.detourMeters to it.smartDistance }
                .distinctUntilChanged()
                .drop(1) // initial value is the current setting, not a change
                .collect {
                    when {
                        // Live search off and a route owns the roadbook → rebuild that known route.
                        !liveActive() -> {
                            // Only rebuild a roadbook that actually exists — don't start a build
                            // the rider never asked for just because they nudged the slider. (Also
                            // covers route-less-off: no lastRoute → nothing to rebuild, return.)
                            val route = lastRoute ?: return@collect
                            if (repository.pois.value.isEmpty()) return@collect
                            BuildController(karooSystem, configStore, repository, roadbookCache, query.await())
                                .rebuildForRoute(route.routePolyline, route.routeDistance, route.routeElevationPolyline)
                        }
                        else -> {
                            val center = lastFetchCenter ?: return@collect
                            refreshNearbyAt(center, configStore.config.first())
                        }
                    }
                }
        }
    }

    /**
     * Periodic nearby re-query: while riding route-less, refresh the set every [NEARBY_TICK_MS]
     * at the last known location even when the rider is stationary (the move-driven
     * [startNearbyRefresher] alone wouldn't fire then). Reads config fresh each tick. No-op until
     * the move-driven refresher has established a center. Local SQLite query, no network.
     */
    private fun startNearbyTicker() {
        scope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(NEARBY_TICK_MS)
                if (!liveActive()) continue
                val center = lastFetchCenter ?: continue
                refreshNearbyAt(center, configStore.config.first())
            }
        }
    }

    /**
     * A newly installed region makes a previous "nothing found — download this region?" error
     * stale. Clear it to Idle so the overview returns to the ready-to-search face without
     * requiring a manual rebuild. Mirrors the GPS-fix clear in [startNearbyRefresher].
     * Lives here (process lifetime) rather than in [MainActivity] so it fires even when the
     * app is backgrounded and only the ride extension is running.
     */
    private fun startRegionInstallWatcher() {
        scope.launch {
            configStore.installedRegions
                .drop(1) // initial value is current state, not a change
                .distinctUntilChanged()
                .collect {
                    if (repository.buildState.value is BuildState.Error) {
                        repository.setBuildState(BuildState.Idle)
                    }
                }
        }
    }

    /**
     * Query nearby POIs around [center] with the current [config] and publish them, advancing
     * [lastFetchCenter]. Shared by the move-driven refresher and the periodic ticker so both stay
     * in step. Keeps the last non-empty set on a query failure; advances the center even on an
     * empty result so a POI-free area isn't re-queried every tick.
     */
    private suspend fun refreshNearbyAt(center: LatLng, config: io.resupply.karoo.data.ResupplyConfig) {
        val pois = try {
            withContext(Dispatchers.IO) {
                query.await().queryNearby(center, config.detourMeters, config.smartDistance)
            }
        } catch (e: Exception) {
            Timber.w(e, "nearby refresh query failed")
            return // keep last set, retry next tick (lastFetchCenter unchanged)
        }
        if (pois.isNotEmpty()) {
            repository.setPois(pois)
            repository.setRouteLength(0.0) // nearby: no route → strip hidden
            Timber.d("nearby refresh: ${pois.size} POIs @ ${center.lat},${center.lng}")
        }
        lastFetchCenter = center
    }

    /**
     * Custom data fields the rider can add to a ride page. Evaluated lazily after
     * [onCreate] so [karooSystem]/[repository]/[configStore] are ready.
     */
    override val types: List<DataTypeImpl> by lazy {
        // The all-categories rotating field, plus one single-category field per category so a
        // rider can pin just the amenity they care about. Generated from the enum so adding a
        // category needs no wiring here (only an extension_info.xml <DataType> + strings).
        listOf(
            UpcomingPoisDataType(karooSystem, repository, configStore, extension),
            FavoritePoisDataType(karooSystem, repository, configStore, extension),
        ) +
            Category.entries.map { CategoryPoiDataType(it, karooSystem, repository, configStore, extension) }
    }

    override fun onBonusAction(actionId: String) {
        if (actionId != ACTION_BUILD) return
        Timber.d("onBonusAction: build")
        scope.launch {
            withKarooConnection(applicationContext) { system ->
                BuildController(system, configStore, repository, roadbookCache, query.await()).runBuild()
            }
        }
    }

    override fun startMap(emitter: Emitter<MapEffect>) {
        Timber.d("startMap: observing roadbook POIs")
        var shownIds = emptyList<String>()

        // Draw pins whenever the built set OR the enabled-category filter changes (build,
        // clear, route-removed, background nearby refresh, or a category toggle). The build
        // holds every category in memory; only the enabled subset is drawn, so toggling a
        // category on/off adds/removes its pins instantly with no rebuild. Only the pin
        // drawing lives here — the route-removed clear and the nearby refresher are
        // extension-lifetime (see onCreate), since the map layer is subscribed/cancelled as
        // the ride view comes and goes.
        val drawJob = combine(repository.pois, configStore.config) { pois, cfg ->
            // The built set (every category) and the visible subset (enabled only). We hide
            // against the *whole* built set, not just what this session drew, so a category
            // toggled off — or pins left over from a previous map session (shownIds resets when
            // the map layer is re-subscribed) — are always cleared.
            val visible = pois.filter { cfg.showsPoi(it) }
            pois.map { it.id } to visible
        }
            .onEach { (allIds, visible) ->
                // Hide every built pin that isn't currently visible (disabled category, removed,
                // or stale from a prior session), then show the visible subset.
                val visibleIds = visible.map { it.id }.toSet()
                val toHide = (shownIds.toSet() + allIds) - visibleIds
                if (toHide.isNotEmpty()) emitter.onNext(HideSymbols(toHide.toList()))
                if (visible.isNotEmpty()) emitter.onNext(ShowSymbols(visible.map { it.toSymbol() }))
                shownIds = visibleIds.toList()
                Timber.d("map: drew ${visible.size}/${allIds.size} POIs")
            }
            .launchIn(scope)

        emitter.setCancellable {
            Timber.d("startMap: cancelled")
            drawJob.cancel()
        }
    }

    override fun onDestroy() {
        navConsumerId?.let { karooSystem.removeConsumer(it) }
        karooSystem.disconnect()
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val ACTION_BUILD = "build"
        // Live-mode periodic re-query cadence: keeps the nearby set fresh when the rider is
        // stationary or has just changed the search radius, without waiting for movement.
        const val NEARBY_TICK_MS = 30_000L
    }
}
