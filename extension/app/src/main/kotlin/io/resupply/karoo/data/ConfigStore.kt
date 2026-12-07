package io.resupply.karoo.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import timber.log.Timber

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "resupply_config")

/**
 * Reads/writes [ResupplyConfig] via DataStore. Both the app UI and the build
 * flow use this so config is a single source of truth.
 */
class ConfigStore(private val context: Context) {

    val config: Flow<ResupplyConfig> = context.dataStore.data.map { prefs ->
        val detour = prefs[DETOUR_KEY] ?: ResupplyConfig.DEFAULT_DETOUR_METERS
        val enabledIds = prefs[CATEGORIES_KEY]
        val categories = if (enabledIds == null) {
            Category.entries.toSet()
        } else {
            enabledIds.mapNotNull { id -> Category.entries.find { it.id == id } }.toSet()
        }
        // Absent key reads as on, so existing installs get the safe-water default without a
        // first-run write and without a surprise flip.
        val safeWaterOnly = prefs[SAFE_WATER_KEY] ?: true
        // Absent key reads as on, so existing installs get smart distance without a first-run
        // write; detourMeters stays persisted for when the rider turns it off.
        val smartDistance = prefs[SMART_DISTANCE_KEY] ?: true
        // Absent key reads as on, so existing installs get auto-build on route load without a
        // first-run write or a surprise flip.
        val autoBuild = prefs[AUTO_BUILD_KEY] ?: true
        // Absent key reads as on, so existing installs keep live search on without a first-run
        // write or a surprise flip. The route-less preference; a loaded route takes precedence (the
        // forced-over-route override is transient, not stored here). See [effectiveLive].
        val liveSearchEnabled = prefs[LIVE_SEARCH_KEY] ?: true
        // Absent key reads as the 50 km default, so existing installs get gap warnings without a
        // first-run write. Stored in meters; the UI formats per the rider's unit preference.
        val resupplyGapMeters = prefs[RESUPPLY_GAP_KEY] ?: ResupplyConfig.DEFAULT_RESUPPLY_GAP_METERS
        // Live favorites are DERIVED, not stored separately: they're the cache entry for the
        // route currently loaded ([CURRENT_ROUTE_KEY]). One source of truth — the live set and
        // the per-route cache can't desync, and loading a route needs no restore step. Route-less
        // (nearby) has no current route key, so favorites are naturally empty.
        val routeKey = prefs[CURRENT_ROUTE_KEY]
        val favoriteIds = routeKey
            ?.let { key -> decodeRouteFavorites(prefs[FAVORITES_BY_ROUTE_KEY]).firstOrNull { it.key == key }?.ids?.toSet() }
            ?: emptySet()
        // Absent (or unrecognized) key reads as SYSTEM, so existing installs follow the Karoo
        // day/night mode without a first-run write.
        val themeMode = prefs[THEME_MODE_KEY]
            ?.let { id -> ThemeMode.entries.find { it.name == id } }
            ?: ThemeMode.SYSTEM
        ResupplyConfig(
            detourMeters = detour,
            smartDistance = smartDistance,
            enabledCategories = categories,
            safeWaterOnly = safeWaterOnly,
            favoritePoiIds = favoriteIds,
            favoritesOnly = prefs[FAVORITES_ONLY_KEY] ?: false,
            themeMode = themeMode,
            autoBuild = autoBuild,
            liveSearchEnabled = liveSearchEnabled,
            resupplyGapMeters = resupplyGapMeters,
        )
    }

    suspend fun setDetour(meters: Int) {
        context.dataStore.edit { it[DETOUR_KEY] = meters }
    }

    suspend fun setResupplyGap(meters: Int) {
        context.dataStore.edit { it[RESUPPLY_GAP_KEY] = meters }
    }

    suspend fun setSafeWaterOnly(enabled: Boolean) {
        context.dataStore.edit { it[SAFE_WATER_KEY] = enabled }
    }

    suspend fun setSmartDistance(enabled: Boolean) {
        context.dataStore.edit { it[SMART_DISTANCE_KEY] = enabled }
    }

    suspend fun setAutoBuild(enabled: Boolean) {
        context.dataStore.edit { it[AUTO_BUILD_KEY] = enabled }
    }

    /** Turn route-less live (nearby) search on/off — the persisted preference the refresher reads. */
    suspend fun setLiveSearchEnabled(enabled: Boolean) {
        context.dataStore.edit { it[LIVE_SEARCH_KEY] = enabled }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[THEME_MODE_KEY] = mode.name }
    }

    suspend fun setCategoryEnabled(category: Category, enabled: Boolean) {
        context.dataStore.edit { prefs ->
            val current = prefs[CATEGORIES_KEY]?.toMutableSet()
                ?: Category.entries.map { it.id }.toMutableSet()
            if (enabled) current.add(category.id) else current.remove(category.id)
            prefs[CATEGORIES_KEY] = current
        }
    }

    /**
     * Flip every category on or off in one write (the Categories "all on / all off" switch).
     * Off writes an explicit empty set — distinct from the absent key, which reads as all-on —
     * so "none" survives a restart instead of silently defaulting back to all enabled.
     */
    suspend fun setAllCategories(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[CATEGORIES_KEY] = if (enabled) Category.entries.map { it.id }.toSet() else emptySet()
        }
    }

    // --- Favorites -----------------------------------------------------------------------------
    //
    // Favorites are stored per route in [FAVORITES_BY_ROUTE_KEY], keyed by the route's polyline
    // hash. The "live" set the UI reads ([ResupplyConfig.favoritePoiIds]) is DERIVED in the config
    // flow as the entry for [CURRENT_ROUTE_KEY] — there is no separate live copy to keep in sync.
    // A route survives rebuilds and restarts: loading the same route again shows the same stars.
    // Visibility under the current settings is still decided at render time by
    // [ResupplyConfig.showsPoi] (categories/safe-water), so a favorite whose category is off simply
    // isn't shown and returns when re-enabled — nothing is intersected or pruned here.

    /**
     * Star/unstar a POI on the current roadbook. Writes straight into the current route's cache
     * entry (the single source of truth), so the derived live set updates and the stars persist
     * across rebuilds/restarts of that route. A no-op with no route loaded ([CURRENT_ROUTE_KEY]
     * unset) — there's nothing to favorite against.
     */
    suspend fun setFavorite(poiId: String, favorite: Boolean) {
        context.dataStore.edit { prefs ->
            val routeKey = prefs[CURRENT_ROUTE_KEY] ?: return@edit
            val entries = decodeRouteFavorites(prefs[FAVORITES_BY_ROUTE_KEY]).toMutableList()
            val existing = entries.firstOrNull { it.key == routeKey }?.ids?.toMutableSet() ?: mutableSetOf()
            if (favorite) existing.add(poiId) else existing.remove(poiId)
            entries.removeAll { it.key == routeKey }
            if (existing.isNotEmpty()) {
                entries += RouteFavorites(routeKey, existing.toList(), System.currentTimeMillis())
                if (entries.size > MAX_CACHED_ROUTES) {
                    entries.sortBy { it.atMs } // oldest first
                    repeat(entries.size - MAX_CACHED_ROUTES) { entries.removeAt(0) }
                }
            }
            prefs[FAVORITES_BY_ROUTE_KEY] = encodeRouteFavorites(entries)
        }
    }

    /** Toggle the "show favorites only" filter (the header star). A global view filter, not per-route. */
    suspend fun setFavoritesOnly(enabled: Boolean) {
        context.dataStore.edit { it[FAVORITES_ONLY_KEY] = enabled }
    }

    /** Forget a route's cached favorites (the Settings trashcan). */
    suspend fun forgetRouteFavorites(routeKey: String) {
        context.dataStore.edit { prefs ->
            val entries = decodeRouteFavorites(prefs[FAVORITES_BY_ROUTE_KEY])
                .filterNot { it.key == routeKey }
            prefs[FAVORITES_BY_ROUTE_KEY] = encodeRouteFavorites(entries)
        }
    }

    /**
     * The route key of the roadbook currently loaded, or null when route-less. The derived live
     * favorites are this route's cache entry; loading a route sets this and the stars follow.
     */
    suspend fun currentRouteKey(): String? =
        context.dataStore.data.first()[CURRENT_ROUTE_KEY]

    /**
     * Point the derived favorites at [routeKey]'s entry. Called when a route's roadbook becomes
     * current (build or cache realization). Also clears the favorites-only filter on a genuine
     * route *change* so the header star doesn't silently persist across routes.
     */
    suspend fun setCurrentRouteKey(routeKey: String) {
        context.dataStore.edit { prefs ->
            if (prefs[CURRENT_ROUTE_KEY] != routeKey) prefs.remove(FAVORITES_ONLY_KEY)
            prefs[CURRENT_ROUTE_KEY] = routeKey
        }
    }

    /** Route-less (nearby): no current route → derived favorites are empty; drop the view filter too. */
    suspend fun clearCurrentRouteKey() {
        context.dataStore.edit { prefs ->
            prefs.remove(CURRENT_ROUTE_KEY)
            prefs.remove(FAVORITES_ONLY_KEY)
        }
    }

    /**
     * The set of installed region ids — the regions whose POIs are in the live DB. Kept in
     * lockstep with the DB by the startup reconcile ([setInstalledRegions] from the DB's
     * distinct `region_id`s), then grown/shrunk as the rider downloads/removes regions. On a
     * seeded edition the bundled countries are written here on first run; on lean it starts
     * empty.
     */
    val installedRegions: Flow<Set<String>> =
        context.dataStore.data.map { it[REGIONS_KEY] ?: emptySet() }

    suspend fun addInstalledRegion(regionId: String) {
        context.dataStore.edit { prefs ->
            prefs[REGIONS_KEY] = (prefs[REGIONS_KEY] ?: emptySet()) + regionId
        }
    }

    /**
     * Overwrite the installed-region set atomically. Used by the startup reconcile to make
     * the persisted set exactly match what's in the DB (the source of truth), so config
     * can't drift from the data after seeding, a version-bump reseed, or a crash mid-install.
     */
    suspend fun setInstalledRegions(ids: Set<String>) {
        context.dataStore.edit { prefs -> prefs[REGIONS_KEY] = ids }
    }

    suspend fun removeInstalledRegion(regionId: String) {
        context.dataStore.edit { prefs ->
            prefs[REGIONS_KEY] = (prefs[REGIONS_KEY] ?: emptySet()) - regionId
        }
    }

    /**
     * Installed data version per region id — the observable projection of the DB's
     * `region_meta` the Regions screen collects to decide "update available"
     * (manifest.dataVersion > this). The DB stays the source of truth; this map is
     * rewritten to match it by the startup reconcile ([setInstalledRegionVersions]) and on
     * each successful (re)install. A region absent from the map is treated as version 1.
     */
    val installedRegionVersions: Flow<Map<String, Int>> =
        context.dataStore.data.map { decodeRegionVersions(it[REGION_VERSIONS_KEY]) }

    /** Overwrite the installed-region-version map atomically (startup reconcile). */
    suspend fun setInstalledRegionVersions(versions: Map<String, Int>) {
        context.dataStore.edit { prefs ->
            prefs[REGION_VERSIONS_KEY] = encodeRegionVersions(versions)
        }
    }

    private fun decodeRegionVersions(raw: String?): Map<String, Int> {
        if (raw.isNullOrEmpty()) return emptyMap()
        return runCatching { json.decodeFromString(regionVersionsSerializer, raw) }
            .onFailure { Timber.w(it, "failed to decode installed region versions") }
            .getOrDefault(emptyMap())
    }

    private fun encodeRegionVersions(versions: Map<String, Int>): String =
        json.encodeToString(regionVersionsSerializer, versions)

    // --- Region download state (durable across process death) --------------------
    // Only the coarse phase (active/failed) is persisted; live progress/rate is in the
    // download service's memory. On launch, an ACTIVE entry with no running service means a
    // download was interrupted → surface it as resumable/retryable.

    val downloadStatuses: Flow<List<RegionDownloadStatus>> =
        context.dataStore.data.map { decodeDownloadStatuses(it[DOWNLOAD_STATUS_KEY]) }

    /** Mark a region's download active/failed (or clear it by passing null). */
    suspend fun setDownloadStatus(regionId: String, status: RegionDownloadStatus?) {
        context.dataStore.edit { prefs ->
            val current = decodeDownloadStatuses(prefs[DOWNLOAD_STATUS_KEY])
                .filterNot { it.regionId == regionId }
            val next = if (status == null) current else current + status
            prefs[DOWNLOAD_STATUS_KEY] = encodeDownloadStatuses(next)
        }
    }

    /** Clear a region's download status entirely (on success or when dismissed). */
    suspend fun clearDownloadStatus(regionId: String) = setDownloadStatus(regionId, null)

    private fun decodeDownloadStatuses(raw: String?): List<RegionDownloadStatus> {
        if (raw.isNullOrEmpty()) return emptyList()
        return runCatching { json.decodeFromString(downloadStatusSerializer, raw) }
            .onFailure { Timber.w(it, "failed to decode download statuses") }
            .getOrDefault(emptyList())
    }

    private fun encodeDownloadStatuses(entries: List<RegionDownloadStatus>): String =
        json.encodeToString(downloadStatusSerializer, entries)

    // --- First-run onboarding (lean edition) ------------------------------------

    /** Whether the rider has seen the first-run "set up your homebase" welcome. */
    val onboardingSeen: Flow<Boolean> =
        context.dataStore.data.map { it[ONBOARDING_SEEN_KEY] ?: false }

    suspend fun setOnboardingSeen() {
        context.dataStore.edit { prefs -> prefs[ONBOARDING_SEEN_KEY] = true }
    }

    /** One route's cached favorites: the route key, its starred POI ids, and last-touch time (LRU). */
    @Serializable
    private data class RouteFavorites(val key: String, val ids: List<String>, val atMs: Long)

    private fun decodeRouteFavorites(raw: String?): List<RouteFavorites> {
        if (raw.isNullOrEmpty()) return emptyList()
        return runCatching { json.decodeFromString(routeFavoritesSerializer, raw) }
            .onFailure { Timber.w(it, "failed to decode route favorites cache") }
            .getOrDefault(emptyList())
    }

    private fun encodeRouteFavorites(entries: List<RouteFavorites>): String =
        json.encodeToString(routeFavoritesSerializer, entries)

    private companion object {
        val DETOUR_KEY = intPreferencesKey("detour_meters")
        val CATEGORIES_KEY = stringSetPreferencesKey("enabled_categories")
        val SAFE_WATER_KEY = booleanPreferencesKey("safe_water_only")
        val SMART_DISTANCE_KEY = booleanPreferencesKey("smart_distance")
        val AUTO_BUILD_KEY = booleanPreferencesKey("auto_build")
        val LIVE_SEARCH_KEY = booleanPreferencesKey("live_search_enabled")
        val RESUPPLY_GAP_KEY = intPreferencesKey("resupply_gap_meters")
        val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
        val REGIONS_KEY = stringSetPreferencesKey("installed_regions")
        val REGION_VERSIONS_KEY = stringPreferencesKey("installed_region_versions")
        val FAVORITES_ONLY_KEY = booleanPreferencesKey("favorites_only")
        val FAVORITES_BY_ROUTE_KEY = stringPreferencesKey("favorites_by_route")
        val CURRENT_ROUTE_KEY = stringPreferencesKey("current_route_key")
        val DOWNLOAD_STATUS_KEY = stringPreferencesKey("region_download_status")
        val ONBOARDING_SEEN_KEY = booleanPreferencesKey("onboarding_seen")

        private val json = Json { ignoreUnknownKeys = true }
        private val routeFavoritesSerializer = ListSerializer(RouteFavorites.serializer())
        private val downloadStatusSerializer = ListSerializer(RegionDownloadStatus.serializer())
        private val regionVersionsSerializer =
            MapSerializer(String.serializer(), Int.serializer())
    }
}
