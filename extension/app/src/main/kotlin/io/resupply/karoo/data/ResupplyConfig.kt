package io.resupply.karoo.data

/**
 * POI categories the rider can toggle. `id` matches the backend contract
 * (backend/src/contract.ts Category) and is what we send in the build request.
 */
enum class Category(val id: String, val label: String) {
    RESTAURANTS("restaurants", "Restaurants"),
    SUPERMARKETS("supermarkets", "Supermarkets"),
    CAFE_BAKERY("cafe_bakery", "Café & Bakery"),
    WATER("water", "Water"),
    TOILET("toilet", "Toilets"),
    BIKE("bike", "Bike shops"),
    FUEL("fuel", "Fuel stations"),
    ICE_CREAM("ice_cream", "Ice Cream"),
    HOTELS("hotels", "Hotels"),
    PHARMACY("pharmacy", "Pharmacies"),
    ATM("atm", "ATMs"),
    CAMPGROUND("campground", "Campgrounds");

    companion object {
        /** Map a POI `type` (as stored in the DB) back to its category. */
        fun ofType(type: String): Category? = when (type) {
            "FOOD" -> RESTAURANTS
            "CONVENIENCE_STORE" -> SUPERMARKETS
            "COFFEE", "BAR", "BAKERY" -> CAFE_BAKERY
            "REST_STOP" -> WATER
            "RESTROOM" -> TOILET
            "BIKE_SHOP" -> BIKE
            "GAS_STATION" -> FUEL
            "ICE_CREAM" -> ICE_CREAM
            "LODGING" -> HOTELS
            "PHARMACY" -> PHARMACY
            "ATM" -> ATM
            "CAMPING" -> CAMPGROUND
            else -> null
        }
    }
}

/**
 * App theme selection. [SYSTEM] follows the Karoo's day/night mode (the default); [LIGHT]/[DARK]
 * are explicit rider overrides. Resolved to a concrete scheme by `ResupplyTheme`.
 */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Rider-configurable build settings. */
data class ResupplyConfig(
    /** Detour search radius around the route, in meters. Ignored while [smartDistance] is on. */
    val detourMeters: Int = DEFAULT_DETOUR_METERS,
    /**
     * When true, the search distance is derived per area from local POI density instead of the
     * fixed [detourMeters] — tight where places are abundant, wider where they're sparse, and
     * per-category (see [selectAlongRoute]/[queryNearby]). [detourMeters] stays persisted so
     * turning this off restores the rider's last manual radius.
     */
    val smartDistance: Boolean = true,
    val enabledCategories: Set<Category> = setOf(Category.WATER, Category.BIKE),
    /**
     * When true, water POIs are narrowed to *safe* sources ([isSafeWaterSource]) —
     * unnamed/untagged fountains, springs and wells (potability unknown) are hidden.
     * A render-time filter over the built set, like the category toggles; no rebuild.
     * Only bites while [Category.WATER] is enabled.
     */
    val safeWaterOnly: Boolean = true,
    /**
     * The rider's starred POIs on the current roadbook, by id. Derived in the config flow as the
     * per-route favorites cache entry for the loaded route (see [ConfigStore]); route-mode only,
     * and it persists across rebuilds/restarts of that route. Drives the timeline stars and the
     * favorites data field; combined with [favoritesOnly] it also narrows [showsPoi].
     */
    val favoritePoiIds: Set<String> = emptySet(),
    /**
     * The "show favorites only" filter (the header star). When on, [showsPoi] hides every POI
     * that isn't a favorite — so the list, map pins and fields all narrow together.
     */
    val favoritesOnly: Boolean = false,
    /** How the app resolves its light/dark theme. Defaults to following the Karoo system mode. */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /**
     * When true, loading a route that has no cached roadbook builds one automatically — no "Tap to
     * build" step. A build-trigger preference, not a query input, so it's deliberately NOT part of
     * [io.resupply.karoo.build.routeBuildKey] (it doesn't change what a build returns). Off restores
     * the manual tap. Default on; honored only when the rider hasn't forced live search over the
     * route.
     */
    val autoBuild: Boolean = true,
    /**
     * Live (nearby) search preference for the ROUTE-LESS case: on → the background refresher keeps
     * nearby places fresh as you ride; off → it stands down (the pre-search invitation). Persisted
     * and sticky — survives restarts.
     *
     * A loaded route always takes PRECEDENCE over this preference (see [effectiveLive]): loading a
     * route shows the route roadbook regardless of this value, and removing the route falls back to
     * it. The rider can still force live search over a loaded route, but that is a transient
     * in-memory override ([io.resupply.karoo.data.ResupplyRepository.forceLiveOverRoute]) that resets
     * on route change/removal and never touches this preference. A view/behavior preference, not a
     * query input, so NOT part of [io.resupply.karoo.build.routeBuildKey]. Default on.
     */
    val liveSearchEnabled: Boolean = true,
    /**
     * Resupply-gap threshold in METERS: the route is flagged when a stretch this long (or longer)
     * has no resupply point (see [io.resupply.karoo.data.resupplyGaps]). Stored unit-agnostic in
     * meters; the UI formats it per the rider's km/mi preference. A render-time preference (drives
     * the overview brackets + header warning), not a query input, so NOT part of
     * [io.resupply.karoo.build.routeBuildKey]. Default 50 km.
     */
    val resupplyGapMeters: Int = DEFAULT_RESUPPLY_GAP_METERS,
) {
    /**
     * Whether [poi] should be shown under this config: its category must be enabled, and —
     * for water, when [safeWaterOnly] — it must be a safe source, and — when [favoritesOnly] —
     * it must be a favorite. The single render-time gate shared by the map pins, the overview
     * list and the Upcoming POIs field, so they can't disagree on what's visible.
     */
    fun showsPoi(poi: Poi): Boolean {
        val cat = Category.ofType(poi.type) ?: return false
        if (cat !in enabledCategories) return false
        if (cat == Category.WATER && safeWaterOnly && !isSafeWaterSource(poi.tags)) return false
        if (favoritesOnly && poi.id !in favoritePoiIds) return false
        return true
    }

    /** Whether [poi] is starred — for the list/detail/timeline star state. */
    fun isFavorite(poi: Poi): Boolean = poi.id in favoritePoiIds

    companion object {
        /**
         * Selectable detour radii. Irregular by design: tight 100/250 m options for
         * on-route resupply, then 500 m increments up to 5 km. The settings slider snaps
         * to these; nothing else assumes a uniform step.
         */
        val DETOUR_OPTIONS_METERS = listOf(100, 250, 500, 1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000)
        const val DEFAULT_DETOUR_METERS = 250

        /**
         * Selectable resupply-gap thresholds, 10–100 km in 5 km steps. The settings slider snaps
         * to these; stored in meters so the value is unit-agnostic (formatted km/mi at display).
         */
        val RESUPPLY_GAP_OPTIONS_METERS = (10_000..100_000 step 5_000).toList()
        const val DEFAULT_RESUPPLY_GAP_METERS = 50_000

        /**
         * A water POI is a *safe* source iff it's a tap (potable by definition), a graveyard
         * (heuristic: a tap is nearly always present), or explicitly tagged drinking water.
         * Reads the pipeline's synthetic `water_subtype`/`drinking_water` tags (load-into-sqlite.ts);
         * everything else — an unnamed fountain/spring/well with unknown potability — is not safe.
         */
        fun isSafeWaterSource(tags: Map<String, String>): Boolean =
            tags["water_subtype"] == "tap" ||
                tags["water_subtype"] == "graveyard" ||
                tags["drinking_water"] == "yes"
    }
}
