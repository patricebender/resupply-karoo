package io.resupply.karoo.data

/**
 * Pure resupply-gap detection. No Android dependencies so it can be unit-tested on the JVM
 * (mirrors [UpcomingPois]).
 *
 * A **resupply gap** is a stretch of the route, measured along-route, of length ≥ the configured
 * threshold that contains no *resupply point*. A resupply point is a visible POI whose category
 * actually refills water or food — [RESUPPLY_CATEGORIES] intersected with the rider's enabled
 * categories, after the same visibility gates the map/overview use ([ResupplyConfig.showsPoi]:
 * safe-water, favorites-only).
 *
 * Route start (km 0) and finish (km total) are virtual boundaries, NOT resupply — you can't fill a
 * bottle at the start line — so the start→first-point and last-point→finish stretches are measured
 * as gaps like any other.
 */

/**
 * The categories that can actually break a gap: they sell water and/or food. Hotels, bike shops,
 * toilets, ATMs, pharmacies, campgrounds don't refill a bidon, so they never count — enabling them
 * for the map must not silently "fix" a water gap. Fuel is in because on long remote routes a
 * petrol station is often the only supply for tens of km (it sells water + snacks). Ice cream is
 * out as too seasonal/incidental.
 *
 * The effective set is this ∩ the rider's enabled categories (see [resupplyGaps]); when that
 * intersection is empty, gap detection is off (an empty set would otherwise read as "the whole
 * route is one gap", which is nonsense).
 */
val RESUPPLY_CATEGORIES: Set<Category> = setOf(
    Category.WATER,
    Category.SUPERMARKETS,
    Category.RESTAURANTS,
    Category.CAFE_BAKERY,
    Category.FUEL,
)

/**
 * One resupply gap: a span [startMeters, endMeters] along the route with no resupply point.
 *
 * [startPoi]/[endPoi] are the resupply POIs that bound the gap — the last place to stock up before
 * it ([startPoi]) and the first place after it ([endPoi]). Null means that end is the route start
 * (km 0) or finish, which aren't resupply — so a null [startPoi] reads as "from the start line" and
 * a null [endPoi] as "to the finish". These drive the popover's "stock up here → next supply there".
 */
data class ResupplyGap(
    val startMeters: Double,
    val endMeters: Double,
    val startPoi: Poi? = null,
    val endPoi: Poi? = null,
) {
    val lengthMeters: Double get() = endMeters - startMeters
}

/**
 * The resupply gaps on a route, each ≥ [thresholdMeters] long.
 *
 * Every crossing of every resupply POI ([Poi.distancesAlongRoute] — a POI can touch the route more
 * than once on a lollipop/out-and-back) is flattened into one sorted list of along-route positions,
 * bounded by 0 and [routeLengthMeters]; the gaps are the spans between consecutive positions that
 * reach the threshold. One flattened axis, so two crossings of the same POI both break their gap.
 *
 * @param enabledCategories the rider's enabled set; the effective resupply set is this ∩
 *        [RESUPPLY_CATEGORIES]. Empty intersection → no gaps (detection off).
 * @param safeWaterOnly narrow water to safe sources, matching [ResupplyConfig.isSafeWaterSource] —
 *        an unnamed fountain of unknown potability does not break a water gap.
 * @param favoritePoiIds / favoritesOnly when the "favorites only" filter is on, only starred POIs
 *        are visible, so only they can break a gap — the gaps track exactly what the rider sees.
 */
fun resupplyGaps(
    pois: List<Poi>,
    routeLengthMeters: Double,
    enabledCategories: Set<Category>,
    thresholdMeters: Double,
    safeWaterOnly: Boolean = true,
    favoritePoiIds: Set<String> = emptySet(),
    favoritesOnly: Boolean = false,
): List<ResupplyGap> {
    if (routeLengthMeters <= 0.0) return emptyList()
    // No POIs at all in the built set → we have no data for this route (typically the region
    // isn't installed, so the corridor query returned nothing), not a confirmed dry route. Treat
    // it as "unknown", not "one route-long gap": return no gaps so the danger indicator and the
    // bracket/banner stay off. Distinct from a non-empty set with no *resupply* points — that's a
    // real finding (e.g. a route past only toilets/ATMs) and still warns.
    if (pois.isEmpty()) return emptyList()
    val resupply = enabledCategories intersect RESUPPLY_CATEGORIES
    if (resupply.isEmpty()) return emptyList()

    // Flatten every crossing of every resupply-visible POI into along-route positions within
    // [0, routeLength]. Start (0) and finish (routeLength) bound the walk but are NOT resupply, so
    // the first/last stretch counts as a gap — they're added only as the outer walk boundaries.
    // Each crossing position remembers the POI that made it (so the popover can name the resupply
    // bounding each gap); a named POI wins when several share a position.
    val stops = sortedSetOf(0.0, routeLengthMeters)
    val poiAt = HashMap<Double, Poi>()
    for (poi in pois) {
        if (!breaksGap(poi, resupply, safeWaterOnly, favoritePoiIds, favoritesOnly)) continue
        for (along in poi.distancesAlongRoute) {
            if (along !in 0.0..routeLengthMeters) continue
            stops.add(along)
            val existing = poiAt[along]
            if (existing == null || (existing.name.isNullOrBlank() && !poi.name.isNullOrBlank())) {
                poiAt[along] = poi
            }
        }
    }

    val positions = stops.toList()
    val gaps = mutableListOf<ResupplyGap>()
    for (i in 0 until positions.size - 1) {
        val start = positions[i]
        val end = positions[i + 1]
        if (end - start >= thresholdMeters) {
            // poiAt has no entry for the route's own 0/length boundaries → null, which reads as
            // "from the start" / "to the finish".
            gaps.add(ResupplyGap(start, end, startPoi = poiAt[start], endPoi = poiAt[end]))
        }
    }
    return gaps
}

/** The longest gap on the route, or null when there are none — drives the header indicator + summary. */
fun longestGap(gaps: List<ResupplyGap>): ResupplyGap? = gaps.maxByOrNull { it.lengthMeters }

/**
 * Whether [poi] is a resupply point under the current gates: its category is in the effective
 * [resupply] set, it passes the safe-water filter (water only), and — when [favoritesOnly] — it's a
 * favorite. Mirrors [ResupplyConfig.showsPoi] so the gaps can't disagree with what the rider sees.
 */
private fun breaksGap(
    poi: Poi,
    resupply: Set<Category>,
    safeWaterOnly: Boolean,
    favoritePoiIds: Set<String>,
    favoritesOnly: Boolean,
): Boolean {
    val cat = Category.ofType(poi.type) ?: return false
    if (cat !in resupply) return false
    if (cat == Category.WATER && safeWaterOnly && !ResupplyConfig.isSafeWaterSource(poi.tags)) return false
    if (favoritesOnly && poi.id !in favoritePoiIds) return false
    return true
}
