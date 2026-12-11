package io.resupply.karoo.data

import android.content.Context
import io.resupply.karoo.build.BuildState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import timber.log.Timber

/**
 * App-scoped holder for the currently shown POIs — the live roadbook the map layer and data
 * fields observe. In-memory only: durability lives in [RoadbookCache] (built sets, keyed by
 * route) and is realized into here when a route loads, so this set starts empty each session and
 * is filled only in response to a present route (or the nearby refresher). See [setPois].
 *
 * (Google Place IDs are the one thing persisted here — a small sibling file, unrelated to the
 * roadbook — since Maps ToS permits keeping them indefinitely.)
 */
class ResupplyRepository private constructor(filesDir: File) {

    private val json = Json { ignoreUnknownKeys = true }

    private val _pois = MutableStateFlow<List<Poi>>(emptyList())
    val pois: StateFlow<List<Poi>> = _pois.asStateFlow()

    private val _buildState = MutableStateFlow<BuildState>(BuildState.Idle)
    val buildState: StateFlow<BuildState> = _buildState.asStateFlow()

    /**
     * Total length of the route the current POIs were built against, in meters.
     * 0 when the last build was /nearby (no route) — the strip hides itself then.
     * Positions POI dots on the route strip. Set alongside the POIs whenever a roadbook becomes
     * current (build or cache realization); a nearby set zeroes it.
     */
    private val _routeLengthMeters = MutableStateFlow(0.0)
    val routeLengthMeters: StateFlow<Double> = _routeLengthMeters.asStateFlow()

    /**
     * The elevation profile of the route the current POIs were built against — decoded once per
     * build from the Karoo's `routeElevationPolyline`, so the climb-to-POI cue is a cheap lookup,
     * not per-frame decoding. [ElevationProfile.EMPTY] for a /nearby build (no route) or a route
     * with no elevation data; set alongside the POIs/length whenever a roadbook becomes current.
     */
    private val _routeElevationProfile = MutableStateFlow(ElevationProfile.EMPTY)
    val routeElevationProfile: StateFlow<ElevationProfile> = _routeElevationProfile.asStateFlow()

    /**
     * Whether nearby POIs are being kept fresh automatically as the rider moves (route-less
     * background refresh). Drives the overview's steady "Live" badge. Set true by the
     * refresher once it's tracking, false when a route loads or the roadbook is cleared. Not
     * persisted — a fresh session starts not-live until the refresher begins.
     */
    private val _nearbyLive = MutableStateFlow(false)
    val nearbyLive: StateFlow<Boolean> = _nearbyLive.asStateFlow()

    // ── Live-mode state ──────────────────────────────────────────────────────────────────────
    // The three inputs to the live/route precedence rule live HERE and nowhere else; everyone
    // (extension runtime, activity UI, data field) reads the derived [liveActive] /
    // [isLiveActive]. No component keeps its own copy, so they can never disagree on the mode.

    /**
     * The rider's ROUTE-LESS live preference — in-memory copy of the persisted
     * [ResupplyConfig.liveSearchEnabled] (DataStore stays the durable source), hydrated by the
     * extension at process start so synchronous readers needn't collect DataStore. Seeded false — a
     * cold boot stands down until the stored preference lands (sub-second), so it never shows live
     * activity before we know the rider wanted it on (cf. issue #152).
     */
    private val _liveSearchEnabled = MutableStateFlow(false)
    val liveSearchEnabled: StateFlow<Boolean> = _liveSearchEnabled.asStateFlow()

    fun setLiveSearchEnabled(enabled: Boolean) {
        _liveSearchEnabled.value = enabled
    }

    /**
     * Whether a route is currently loaded (true through a detour too, see `keepsRouteLoaded`).
     * Written only by the extension's nav watcher — the one consumer that also switches the
     * roadbook, so the UI never reasons from a separate (possibly stale) nav subscription. Seeded
     * false.
     */
    private val _routeLoaded = MutableStateFlow(false)
    val routeLoaded: StateFlow<Boolean> = _routeLoaded.asStateFlow()

    fun setRouteLoaded(loaded: Boolean) {
        _routeLoaded.value = loaded
    }

    /**
     * Transient, in-memory override: "search nearby over the loaded route instead of showing its
     * roadbook". NOT persisted and only meaningful while a route is loaded — the rider sets it via
     * the in-route live toggle, and the extension's nav watcher resets it to false whenever a new
     * route loads or the route is removed. So a loaded route always defaults to route mode, and the
     * persisted [liveSearchEnabled] takes back over once route-less. Seeded false.
     */
    private val _forceLiveOverRoute = MutableStateFlow(false)
    val forceLiveOverRoute: StateFlow<Boolean> = _forceLiveOverRoute.asStateFlow()

    fun setForceLiveOverRoute(force: Boolean) {
        _forceLiveOverRoute.value = force
    }

    /** Is live search in charge right now? The precedence rule ([effectiveLive]) over the inputs above. */
    fun isLiveActive(): Boolean =
        effectiveLive(_routeLoaded.value, _forceLiveOverRoute.value, _liveSearchEnabled.value)

    /** [isLiveActive] as a flow, for the UI and the data field. */
    val liveActive: Flow<Boolean> =
        combine(_routeLoaded, _forceLiveOverRoute, _liveSearchEnabled, ::effectiveLive).distinctUntilChanged()

    /** In-memory cache of fetched place descriptions, keyed by POI id. */
    private val descriptions = mutableMapOf<String, String>()

    /**
     * POI id → resolved Google Place ID. Persisted: Maps ToS permits caching Place IDs
     * indefinitely, so we skip the Text Search on repeat hours lookups. (Hours
     * themselves are never cached — those are fetched live each time.)
     */
    private val placeIdCache = mutableMapOf<String, String>()

    fun setBuildState(state: BuildState) {
        _buildState.value = state
    }

    fun setRouteLength(meters: Double) {
        _routeLengthMeters.value = meters
    }

    fun setRouteElevationProfile(profile: ElevationProfile) {
        _routeElevationProfile.value = profile
    }

    fun setNearbyLive(live: Boolean) {
        _nearbyLive.value = live
    }

    fun cachedDescription(poiId: String): String? = descriptions[poiId]

    fun cacheDescription(poiId: String, text: String) {
        descriptions[poiId] = text
    }

    /**
     * In-memory cache of fetched Google opening hours, keyed by POI id, with a short
     * TTL. Maps ToS permits temporary caching *solely for performance* (not a permanent
     * store) — a bike ride is well within that. NOT persisted; gone when the process
     * ends, and re-fetched once older than [HOURS_TTL_MS].
     */
    private data class CachedHours(val result: PlacesClient.Result, val atMs: Long)
    private val hoursCache = mutableMapOf<String, CachedHours>()

    fun cachedHours(poiId: String): PlacesClient.Result? =
        hoursCache[poiId]?.takeIf { System.currentTimeMillis() - it.atMs < HOURS_TTL_MS }?.result

    fun cacheHours(poiId: String, result: PlacesClient.Result) {
        hoursCache[poiId] = CachedHours(result, System.currentTimeMillis())
    }

    fun cachedPlaceId(poiId: String): String? = placeIdCache[poiId]

    fun cachePlaceId(poiId: String, placeId: String) {
        placeIdCache[poiId] = placeId
        persistPlaceIds()
    }

    // File for the persisted POI id → Google Place ID map.
    private val placeIdFile = File(filesDir, "resupply_place_ids.json")
    private val placeIdSerializer = MapSerializer(String.serializer(), String.serializer())

    init {
        // Load persisted Place IDs (allowed to keep indefinitely per Maps ToS).
        runCatching {
            if (placeIdFile.exists()) {
                placeIdCache.putAll(
                    json.decodeFromString(placeIdSerializer, placeIdFile.readText()),
                )
            }
        }.onFailure { Timber.w(it, "failed to load place-id cache") }
    }

    private fun persistPlaceIds() {
        runCatching { placeIdFile.writeText(json.encodeToString(placeIdSerializer, placeIdCache)) }
            .onFailure { Timber.w(it, "failed to persist place-id cache") }
    }

    /** Show [pois] as the current roadbook. The durable copy lives in [RoadbookCache], not here. */
    fun setPois(pois: List<Poi>) {
        _pois.value = pois
    }

    /** Clear the current roadbook (start of a new build, or route removed). */
    fun clear() {
        _pois.value = emptyList()
        _nearbyLive.value = false
        _routeElevationProfile.value = ElevationProfile.EMPTY
        // Reset the route length too: a cleared roadbook has no route, so anything keyed on
        // "route mode" (the timeline, the resupply-gap warning) must see length 0. Leaving the old
        // length non-zero made the gap detector run over an empty POI set with a stale length →
        // a phantom whole-route gap after the route was removed (stale (!) + modal). A rebuild
        // immediately re-sets the real length, so this only bites the no-route case.
        _routeLengthMeters.value = 0.0
    }

    companion object {
        // Performance-cache window for fetched Google hours (ToS: short-term only).
        private const val HOURS_TTL_MS = 12 * 60 * 60 * 1000L

        @Volatile
        private var instance: ResupplyRepository? = null

        fun get(context: Context): ResupplyRepository =
            instance ?: synchronized(this) {
                instance ?: ResupplyRepository(context.applicationContext.filesDir)
                    .also { instance = it }
            }
    }
}
