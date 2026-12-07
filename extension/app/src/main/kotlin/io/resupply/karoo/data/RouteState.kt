package io.resupply.karoo.data

import io.hammerhead.karooext.models.OnNavigationState.NavigationState

/**
 * Whether a route is currently loaded on the Karoo, and if so its identity. Observed live
 * (see [io.resupply.karoo.util.navStateFlow]) so both the app landing screen and the data
 * field can tell "route ready" from "nothing loaded" — a roadbook can only be built along a
 * route, so we never offer a build without one.
 */
sealed interface RouteState {
    /** Not observed yet (before the first nav event / connection). */
    data object Unknown : RouteState

    /** Nav is idle or navigating a climb — nothing we can build a roadbook along. */
    data object None : RouteState

    /**
     * Navigating to a single destination (e.g. the rider tapped a POI pin to detour to it).
     * The Karoo drops the route context from this event, but the original route is still loaded
     * underneath and will resume when the detour ends — so we keep the current roadbook rather
     * than treating this as "route gone". Distinct from [None] so the fields can say "on a
     * detour" instead of the no-route prompt.
     */
    data object Detour : RouteState

    /** A route is being navigated. [name]/[distanceMeters] drive the landing hero. */
    data class Loaded(
        val name: String?,
        val distanceMeters: Double,
        val reversed: Boolean,
    ) : RouteState
}

/**
 * Map a raw Karoo nav state to our [RouteState]. Only [NavigationState.NavigatingRoute]
 * carries a polyline we can build a roadbook along; a [NavigationState.NavigatingToDestination]
 * is a temporary detour to a tapped waypoint ([RouteState.Detour]); idle/climb are
 * [RouteState.None].
 */
fun NavigationState.toRouteState(): RouteState = when (this) {
    is NavigationState.NavigatingRoute -> RouteState.Loaded(
        name = name,
        distanceMeters = routeDistance,
        reversed = reversed,
    )
    is NavigationState.NavigatingToDestination -> RouteState.Detour
    else -> RouteState.None
}

/**
 * Whether the route is still loaded for this nav state — the gate the extension's nearby refresher
 * reads to stay out of live mode. True while navigating a route AND during a detour
 * ([NavigationState.NavigatingToDestination]), since the route is still loaded underneath and
 * resumes when the detour ends. Only a genuine route removal ([NavigationState.Idle]) is false, so
 * live nearby mode engages only when there's truly no route — never for a mid-ride detour.
 */
fun NavigationState.keepsRouteLoaded(): Boolean =
    this is NavigationState.NavigatingRoute || this is NavigationState.NavigatingToDestination

/**
 * Whether a route (and so a route roadbook) is still loaded underneath for this [RouteState] —
 * the UI-side mirror of [NavigationState.keepsRouteLoaded]. True for [Loaded] and for [Detour]
 * (the route resumes when the detour ends, and the roadbook is kept), false for [None]/[Unknown].
 * Use this to gate route-mode affordances (e.g. the Settings "clear roadbook" trashcan) so they
 * don't vanish mid-ride the moment the rider detours to a tapped POI.
 */
fun RouteState.keepsRouteLoaded(): Boolean =
    this is RouteState.Loaded || this is RouteState.Detour

/**
 * Whether live (nearby) search is in charge right now — the single precedence rule shared by the
 * extension runtime, the activity UI and the data field so they can't disagree on the mode.
 *
 * A loaded route ALWAYS takes precedence: with a route on, live runs only when the rider has
 * explicitly forced it over that route ([forceLiveOverRoute], a transient in-memory override that
 * resets on route change/removal). Route-less, the rider's persisted preference
 * ([liveSearchEnabled]) decides. So loading a route defaults to route mode regardless of the
 * persisted preference, and removing the route falls back to that preference.
 */
fun effectiveLive(routeLoaded: Boolean, forceLiveOverRoute: Boolean, liveSearchEnabled: Boolean): Boolean =
    if (routeLoaded) forceLiveOverRoute else liveSearchEnabled
