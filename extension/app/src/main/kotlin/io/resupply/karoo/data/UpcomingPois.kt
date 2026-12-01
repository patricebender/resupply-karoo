package io.resupply.karoo.data

/**
 * Pure selection + formatting for the "Upcoming POIs" data field. No Android
 * dependencies so it can be unit-tested on the JVM.
 *
 * The field answers, per enabled category: what are the next POIs ahead on the
 * route and how far. "Ahead on route" is the POI's distance-along-route minus the
 * rider's current progress; POIs already passed drop out.
 */

/** One upcoming POI, resolved against the rider's current route progress. */
data class UpcomingPoi(
    val name: String?,
    val category: Category,
    /** Distance still to ride along the route to reach it, in meters. */
    val aheadMeters: Double,
    /** Cross-track detour off the route line, in meters (0 when unknown). */
    val detourMeters: Int,
)

/**
 * Group the next [perCat] POIs per enabled category, ordered by how far away they are.
 * The distance metric is pluggable via [distanceOf]: the route fields pass distance *ahead
 * on the route* ([aheadMetersFor] against the rider's progress); the nearby fields pass
 * straight-line distance from the rider. A POI whose [distanceOf] is null is dropped (behind
 * the rider on a route, or no location fix yet for nearby).
 *
 * One function, two metrics — so the field and the overview can't disagree on which POIs
 * count or how far they are (the reason [aheadMetersFor] is shared, below).
 *
 * @param distanceOf meters to reach a POI, or null to drop it.
 */
fun upcomingByCategory(
    pois: List<Poi>,
    enabledCategories: Set<Category>,
    perCat: Int = 3,
    // Narrow water to safe sources (see [ResupplyConfig.isSafeWaterSource]); only bites for
    // the water category. Kept parallel to the map/overview so the field agrees with them.
    safeWaterOnly: Boolean = true,
    distanceOf: (Poi) -> Double?,
): Map<Category, List<UpcomingPoi>> {
    if (enabledCategories.isEmpty()) return emptyMap()

    val byCat = LinkedHashMap<Category, MutableList<UpcomingPoi>>()
    for (cat in enabledCategories) byCat[cat] = mutableListOf()

    for (poi in pois) {
        val cat = Category.ofType(poi.type) ?: continue
        val bucket = byCat[cat] ?: continue
        if (cat == Category.WATER && safeWaterOnly && !ResupplyConfig.isSafeWaterSource(poi.tags)) continue
        val dist = distanceOf(poi) ?: continue
        bucket.add(UpcomingPoi(poi.name, cat, dist, poi.detourMeters))
    }

    return byCat.mapValues { (_, list) ->
        list.sortedBy { it.aheadMeters }.take(perCat)
    }
}

/**
 * Like [upcomingByCategory], but narrowed to the rider's favorites ([favoriteIds]). Favorites
 * span categories, so the result is still grouped per category (the favorites field lays each
 * out as its own card, nearest-first) — it's the same shape [upcomingByCategory] returns, just
 * pre-filtered to starred POIs. Category enable + safe-water gates still apply, so the field
 * agrees with the overview list under the same [distanceOf] metric.
 */
fun favoritesUpcoming(
    pois: List<Poi>,
    enabledCategories: Set<Category>,
    favoriteIds: Set<String>,
    perCat: Int = 3,
    safeWaterOnly: Boolean = true,
    distanceOf: (Poi) -> Double?,
): Map<Category, List<UpcomingPoi>> {
    if (favoriteIds.isEmpty()) return emptyMap()
    return upcomingByCategory(
        pois.filter { it.id in favoriteIds },
        enabledCategories,
        perCat,
        safeWaterOnly,
        distanceOf,
    )
}

/**
 * How far ahead a POI is for a rider at [progressMeters], or null if it's behind (more
 * than [toleranceMeters] past). A POI can touch the route more than once
 * ([Poi.distancesAlongRoute]); we take its nearest crossing that is still ahead. Shared
 * by the Upcoming POIs field and the overview list so the two never disagree on which
 * POIs are ahead or by how much.
 */
fun aheadMetersFor(
    poi: Poi,
    progressMeters: Double,
    toleranceMeters: Double = DEFAULT_TOLERANCE_METERS,
): Double? =
    poi.distancesAlongRoute
        .map { it - progressMeters }
        .filter { it >= -toleranceMeters }
        .minOrNull()

/**
 * How far *behind* the rider a passed POI is, in meters (always ≥ 0), or null if it's
 * still ahead. The mirror of [aheadMetersFor]: for a POI with no crossing ahead, the
 * nearest crossing is behind, and this is how far back it is — so the list can say
 * "2.1km back" rather than a bare "passed" for a rider who might double back.
 */
fun behindMetersFor(poi: Poi, progressMeters: Double): Double? {
    if (aheadMetersFor(poi, progressMeters) != null) return null
    return poi.distancesAlongRoute
        .map { progressMeters - it } // positive = behind
        .filter { it > 0.0 }
        .minOrNull()
}

// Imperial conversion for the `data`-package formatters. Kept here (not imported from ui/Format.kt)
// so this JVM-only package carries no `ui` dependency; the values match Format.kt. internal so
// sibling data files (e.g. RouteElevation) share one copy.
internal const val METERS_PER_MILE = 1609.344
internal const val METERS_PER_FOOT = 0.3048

/**
 * Distance shown to the rider in the data field, in the compact no-space style the ~255dp width
 * needs. Metric: under 10 km one decimal (`5.2km`), at or above a whole km (`12km`) — decimals are
 * noise at that range on a small screen. Imperial: under 0.1 mi in feet (`450ft`), then miles with
 * the same 10-mi decimal cutover (`5.2mi` / `12mi`).
 */
fun formatKm(meters: Double, useImperial: Boolean = false): String {
    val m = meters.coerceAtLeast(0.0)
    if (useImperial) {
        val miles = m / METERS_PER_MILE
        return when {
            miles < 0.1 -> "${(m / METERS_PER_FOOT).toInt()}ft"
            miles < 10.0 -> "${(miles * 10).toInt() / 10.0}mi"
            else -> "${miles.toInt()}mi"
        }
    }
    val km = m / 1000.0
    return if (km < 10.0) "${(km * 10).toInt() / 10.0}km" else "${km.toInt()}km"
}

/** Detour suffix for the nearest POI in a row, e.g. `·+200m` (or `·+650ft`). Empty when negligible. */
fun formatDetour(detourMeters: Int, useImperial: Boolean = false): String = when {
    detourMeters <= 0 -> ""
    useImperial -> "·+${(detourMeters / METERS_PER_FOOT).toInt()}ft"
    else -> "·+${detourMeters}m"
}

/** Truncate a POI name so it can't push the distance columns out of alignment. */
fun elideName(name: String?, maxChars: Int): String? {
    if (name == null) return null
    return if (name.length <= maxChars) name else name.take(maxChars - 1).trimEnd() + "…"
}

/** Absorbs GPS jitter around the rider's position (meters). */
const val DEFAULT_TOLERANCE_METERS = 50.0

/**
 * Below this average speed we have no trustworthy basis for an ETA: the rider is stopped, or —
 * critically — hasn't started the ride yet (a loaded-but-unridden route reports a ~0 average).
 * We show NO ETA rather than inventing one from a guessed pace, which reads as a confident-but-
 * fictional arrival time before the wheels have turned. ~5.4 km/h.
 */
const val MIN_ETA_SPEED_MPS = 1.5

/**
 * Minutes to ride [aheadMeters] at [speedMps], or null when [speedMps] is missing or below
 * [MIN_ETA_SPEED_MPS] — i.e. we don't have a real moving average to project from, so there's no
 * honest ETA to give. Returns 0 for a POI underfoot. The arrival time an ETA yields is only as
 * good as the average speed behind it, so this is deliberately conservative: a genuine ride
 * average is required, never a placeholder.
 */
fun etaMinutes(aheadMeters: Double, speedMps: Double?): Double? {
    val speed = speedMps?.takeIf { it >= MIN_ETA_SPEED_MPS } ?: return null
    return aheadMeters.coerceAtLeast(0.0) / speed / 60.0
}

/**
 * Clock arrival time: [now] plus the ride time for [aheadMeters] at [speedMps], or null when
 * there's no trustworthy speed to project from (see [etaMinutes] — e.g. the ride hasn't started).
 * The arrival [java.util.Calendar] is what opening hours are judged against
 * ([OpeningHours.Hours.arrivalStatus]).
 */
fun etaArrival(
    aheadMeters: Double,
    speedMps: Double?,
    now: java.util.Calendar = java.util.Calendar.getInstance(),
): java.util.Calendar? {
    val minutes = etaMinutes(aheadMeters, speedMps) ?: return null
    val arrival = now.clone() as java.util.Calendar
    arrival.add(java.util.Calendar.SECOND, (minutes * 60.0).toInt())
    return arrival
}

/**
 * Clock time of arrival for display, e.g. "14:35". 24-hour, matching the opening-hours table.
 */
fun formatEtaClock(arrival: java.util.Calendar): String =
    "%02d:%02d".format(
        arrival.get(java.util.Calendar.HOUR_OF_DAY),
        arrival.get(java.util.Calendar.MINUTE),
    )

/**
 * Arrival clock, prefixed with the weekday when it lands on a different calendar day than [now],
 * e.g. "Wed 14:35" for a next-day arrival — so a long-route ETA isn't a bare, ambiguous "14:35".
 * Same weekday labels as the opening-hours edge ("opens Mon 08:00"). Today stays a plain "14:35".
 * Compared by day-of-year + year so a roll past midnight (or across a year boundary) is caught.
 */
fun formatEtaClockDated(
    arrival: java.util.Calendar,
    now: java.util.Calendar = java.util.Calendar.getInstance(),
): String {
    val clock = formatEtaClock(arrival)
    val sameDay = arrival.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
        arrival.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    if (sameDay) return clock
    // Calendar.DAY_OF_WEEK is 1=Sunday..7=Saturday → DAY_LABELS index (0=Mon).
    val label = OpeningHours.DAY_LABELS[(arrival.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7]
    return "$label $clock"
}
