package io.resupply.karoo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.resupply.karoo.R
import io.resupply.karoo.build.BuildState
import io.resupply.karoo.data.Category
import io.resupply.karoo.data.ElevationProfile
import io.resupply.karoo.data.ResupplyConfig
import io.resupply.karoo.data.OpeningHours
import io.resupply.karoo.data.Poi
import io.resupply.karoo.data.ResupplyGap
import io.resupply.karoo.data.PoiSource
import io.resupply.karoo.data.aheadMetersFor
import io.resupply.karoo.data.behindMetersFor
import io.resupply.karoo.data.RouteState
import io.resupply.karoo.data.resupplyGaps
import io.resupply.karoo.data.ascentForPoi
import io.resupply.karoo.data.ascentFromStartForPoi
import io.resupply.karoo.data.etaArrival
import io.resupply.karoo.data.formatAscentCompact
import io.resupply.karoo.data.formatEtaClock
import io.resupply.karoo.data.formatKm
import io.resupply.karoo.data.poiSourceFor
import io.resupply.karoo.util.LatLng
import io.resupply.karoo.util.haversine
import io.resupply.karoo.util.initialBearing
import kotlin.math.abs
import kotlin.math.roundToInt

// Position-follow: advances within this many rows animate (smooth, normal progress); larger
// jumps snap instantly, so a discontinuity re-syncs the list without the range bracket
// visibly crawling toward the (instantly-moved) strip bike glyph.
private const val SMOOTH_FOLLOW_ROWS = 3

// Fixed width of a POI row's trailing control (favorite star). Much tighter than the
// default 48dp IconButton target so the rail's extra width doesn't cost the middle column — the
// star glyph is 24dp and stays comfortably tappable.
private val TRAILING_WIDTH = 28.dp

// True when the active theme is dark (dark surface). Drives the logo swap below.
@Composable
private fun isDarkTheme(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

/**
 * The Resupply squircle mark, themed: the dark-tile [R.drawable.ic_resupply] on the light theme,
 * the cream-tile [R.drawable.ic_resupply_light] on the dark theme, so the tile contrasts with the
 * surface either way. [ResupplyLoadingLogo] mirrors this swap for its animated variant.
 */
@Composable
private fun resupplyLogo(): Painter =
    painterResource(if (isDarkTheme()) R.drawable.ic_resupply_light else R.drawable.ic_resupply)

/**
 * The Waybook ROUTE view: a header with build + settings shortcuts and a live build
 * status line, the route distance strip, and a scrollable list of the POIs found along
 * the route. Tapping a row opens the place detail.
 */
@Composable
fun WaybookScreen(
    pois: List<Poi>,
    // The categories the rider currently wants shown. The build holds every category in
    // memory; this filters `pois` to the enabled subset at render time, so toggling a
    // category updates the overview instantly with no rebuild.
    enabledCategories: Set<Category>,
    // Narrow water to safe sources (taps, graveyards, explicitly-potable) at render time.
    // Only bites when the water category is enabled; the build keeps every water POI.
    safeWaterOnly: Boolean,
    routeLengthMeters: Double,
    // The route's elevation profile, for the per-row signed climb-to-POI cue. Empty on a nearby
    // build or a route with no elevation data — the row then omits the climb line.
    routeElevationProfile: ElevationProfile,
    // Live along-route position of the rider, or null when there's no route/live
    // stream. Drives the timeline marker, per-row distance-ahead, and the initial
    // scroll to the first POI ahead.
    progressMeters: Double?,
    // Rider's ride-average speed (m/s) for the per-row ETA + "open on arrival" cue. Null until
    // the first sample or with no live stream; the row then omits the ETA and falls back to the
    // now-relative open/closed badge only.
    avgSpeedMps: Double?,
    // Whether a route is loaded on the Karoo (and its name/distance). Drives the empty
    // state: route hero + "Find places" when loaded, a "find places near you" prompt when not.
    routeState: RouteState,
    // Rider location, for a nearby build's straight-line list distances. Null when unknown.
    riderLocation: LatLng?,
    // Nearby POIs are being auto-refreshed as the rider moves → the proximity band shows a
    // "Live" indicator.
    // Rider heading (degrees from north), null when unknown. Nearby rows turn their distance pin
    // into an arrow pointing at the POI relative to it.
    riderHeading: Double?,
    // Live (nearby) search on/off — one persisted preference across both modes. Drives the empty
    // face: off → the "find live resupply" invitation; on → the nearby (live) face (including its
    // "Waiting for GPS signal" state) instead of the route hero, so a live session over a route reads
    // consistently with a route-less one.
    liveEnabled: Boolean,
    // A route is loaded (incl. a detour). The header Live chip then only shows while live is on
    // (the (!)/star need its slots in route mode), and turning it off returns to the roadbook.
    routeLoaded: Boolean,
    // The detour radius (meters) — sets the nearby proximity band's right-edge scale.
    nearbyRadiusMeters: Int,
    // Resupply-gap threshold (meters): stretches this long with no water/food resupply are flagged
    // with red brackets on the timeline + a header warning. Route mode only.
    resupplyGapMeters: Int,
    // Render distances in miles/feet instead of km/m (resolved units mode).
    useImperial: Boolean,
    buildState: BuildState,
    // The rider's starred POIs (ids) on the current roadbook, and whether the "favorites only"
    // filter is on. Route-mode only — both are ignored/hidden when there's no route.
    favoritePoiIds: Set<String>,
    favoritesOnly: Boolean,
    // Installed region ids — used by the empty state to gate the Find button and surface a hint
    // when no data is available to search against.
    installedRegions: Set<String>,
    onToggleFavorite: (Poi, Boolean) -> Unit,
    onToggleFavoritesFilter: () -> Unit,
    // Build the roadbook for the loaded route (the route face's "Find places" button). A deliberate
    // one-shot build, so the route face shows its loading state while it runs.
    onBuild: () -> Unit,
    // Turn live (nearby) search on (the route-less face's button). Just arms the persisted
    // preference — the background refresher does the searching — so it never blocks the UI with a
    // build state.
    onEnableLive: () -> Unit,
    // The header Live chip toggle: on/off route-less; over a route, off returns to its roadbook.
    onToggleLive: (Boolean) -> Unit,
    // A newer app version is available → the header settings gear carries a small sparkle as a hint.
    // Purely indicative; tapping the gear still just opens Settings (where the update lives).
    updateAvailable: Boolean,
    onOpenSettings: () -> Unit,
    onOpenRegions: () -> Unit,
    onOpenPoi: (Poi) -> Unit,
    // Resolves a POI's hours (OSM, or a Google result already fetched this session) so
    // the list badge shows for both sources once known.
    hoursOf: (Poi) -> OpeningHours.Hours?,
    // Hoisted so the scroll position survives opening/closing the detail view.
    listState: LazyListState,
    // Whether the list should follow the live position (hoisted in MainActivity so it survives
    // a POI-detail round-trip; re-armed only on a fresh field-tap). While true, the list keeps
    // the first-POI-ahead at the top as the rider progresses.
    following: Boolean,
    // Called on the rider's first manual scroll, so the host can end following for this session.
    onUserScrolled: () -> Unit,
) {
    // Favorites are a route-mode feature: a nearby set is ephemeral, so the star toggles, the
    // filter, and the timeline stars are all hidden without a route.
    val routeMode = routeLengthMeters > 0.0

    // Show only the enabled categories. The build keeps every category in memory, so this is
    // the sole gate on what the overview renders — re-enabling a category surfaces it instantly.
    // We keep the raw [pois] to tell "nothing built" apart from "built, but every category is
    // toggled off", and keep this category-filtered set separate from the favorites-filtered one
    // so "no favorites yet" is distinguishable from "no categories" (each wants its own face).
    val categoryVisible = remember(pois, enabledCategories, safeWaterOnly) {
        pois.filter { poi ->
            val cat = Category.ofType(poi.type) ?: return@filter false
            cat in enabledCategories &&
                !(cat == Category.WATER && safeWaterOnly && !ResupplyConfig.isSafeWaterSource(poi.tags))
        }
    }

    // The final rendered set: category-filtered, then narrowed to favorites when the filter is
    // on (route mode only). This mirrors [ResupplyConfig.showsPoi] so the list agrees with the
    // map pins and the fields under the same filter.
    val visiblePois = remember(categoryVisible, routeMode, favoritesOnly, favoritePoiIds) {
        if (routeMode && favoritesOnly) categoryVisible.filter { it.id in favoritePoiIds }
        else categoryVisible
    }

    // Resupply gaps: stretches ≥ threshold with no enabled water/food resupply. Computed over the
    // full built set ([resupplyGaps] applies the same category/safe-water gates as the overview, so
    // the brackets agree with what's shown). Route mode only; empty otherwise, which naturally hides
    // the brackets + header warning + list banners. Also OFF in favorites-only mode: the list is then
    // the rider's hand-picked shortlist, not a resupply plan, so "gaps between my favorites" is
    // noise — and skipping it lets the timeline collapse its gap lane for a shorter strip there.
    // See [io.resupply.karoo.data.resupplyGaps].
    val gaps = remember(pois, routeLengthMeters, enabledCategories, resupplyGapMeters, safeWaterOnly, favoritesOnly) {
        // Favorites-only short-circuits above, so the favorites gates are moot here — detection runs
        // over the full visible set.
        if (!routeMode || favoritesOnly) emptyList()
        else resupplyGaps(
            pois = pois,
            routeLengthMeters = routeLengthMeters,
            enabledCategories = enabledCategories,
            thresholdMeters = resupplyGapMeters.toDouble(),
            safeWaterOnly = safeWaterOnly,
        )
    }
    // The resupply-gap popover: opened from the header (!); lists every gap with
    // where it is + the resupply bounding it. Dismissed on its own close. Kept local to the overview.
    var showGapDialog by remember { mutableStateOf(false) }
    // Close the popover if the gaps vanish while it's open (e.g. the route is removed, or a category
    // change clears every gap) — otherwise the open flag would linger and the dialog could pop back.
    LaunchedEffect(gaps.isEmpty()) { if (gaps.isEmpty()) showGapDialog = false }
    if (showGapDialog && gaps.isNotEmpty()) {
        ResupplyGapDialog(
            gaps = gaps,
            routeLengthMeters = routeLengthMeters,
            progressMeters = progressMeters,
            useImperial = useImperial,
            onDismiss = { showGapDialog = false },
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Header(
            buildState = buildState,
            // When the body shows the big animated logo (first build, no pins yet),
            // keep the header status line quiet so there's only one progress cue. Keyed on the
            // built set (not the filtered one) so filtering all categories out doesn't yank the
            // header back to its pre-build look.
            showStatusLine = pois.isNotEmpty() || buildState !is BuildState.Building,
            // The header icon only appears once the list takes over the body. While the body
            // shows the big mark — nothing built (empty state) OR built-but-all-categories-off
            // (NoCategoriesState) — the header icon stays hidden so there's never two at once.
            // Keyed on the VISIBLE set, not the raw built set, so the all-off face counts as
            // "big mark showing".
            showIcon = visiblePois.isNotEmpty(),
            // Live search on → header shows the "Live" chip, from the moment it's on (not only once
            // the refresher tracks), so the mode is visible while waiting on GPS / searching too.
            liveOn = liveEnabled,
            hasFix = riderLocation != null,
            overRoute = routeLoaded,
            onToggleLive = onToggleLive,
            // The favorites filter star, shown only in route mode. Hidden until there's a built
            // set with an enabled category to filter (nothing to narrow before then).
            showFavoritesFilter = routeMode && categoryVisible.isNotEmpty(),
            favoritesOnly = favoritesOnly,
            onToggleFavoritesFilter = onToggleFavoritesFilter,
            // A (!) warning appears when the route has a resupply gap (route mode only); tapping it
            // opens the gap popover.
            hasResupplyGap = gaps.isNotEmpty(),
            onShowGaps = { showGapDialog = true },
            updateAvailable = updateAvailable,
            onOpenSettings = onOpenSettings,
        )
        HorizontalDivider()

        // Point the rider at Settings (not a pointless rebuild) whenever the built set can't
        // surface anything under the current category selection:
        //  - no categories enabled at all, OR
        //  - route mode with a built roadbook whose POIs are all in disabled categories (a rebuild
        //    re-runs the same query → same set; the fix is to enable a category, in Settings).
        // Live mode is excluded here: an empty visible set there means "nothing of interest nearby
        // right now", which [NearbyReadyState] handles with its keep-looking face — no Settings trip.
        val routeBuiltButFiltered = routeMode && pois.isNotEmpty() && categoryVisible.isEmpty()
        if (enabledCategories.isEmpty() || routeBuiltButFiltered) {
            NoCategoriesState(onOpenSettings)
            return@Column
        }

        // Categories resolve to POIs, but the favorites filter is on and nothing's starred yet →
        // a dedicated "no favorites" face with a one-tap "show all" escape, rather than a blank
        // list. Only reachable in route mode (the filter is route-only).
        if (categoryVisible.isNotEmpty() && visiblePois.isEmpty()) {
            NoFavoritesState(onShowAll = onToggleFavoritesFilter)
            return@Column
        }

        // No visible places: either nothing is built yet, or a set is built but none of it falls
        // under the enabled categories (a category is selected but has nothing nearby/along-route).
        // Both land on the mode's empty face — route hero + "Find places", or the nearby prompt /
        // "No places nearby" — rather than a blank list.
        if (visiblePois.isEmpty()) {
            EmptyState(
                routeState,
                buildState,
                hasFix = riderLocation != null,
                // Live off → the "find live resupply" invitation; live on → the nearby (live) face,
                // so no-GPS shows "Waiting for GPS signal" rather than the route hero's "Find places".
                paused = !liveEnabled,
                liveOn = liveEnabled,
                hasData = installedRegions.isNotEmpty(),
                useImperial = useImperial,
                onBuild = onBuild,
                onEnableLive = onEnableLive,
                onOpenRegions = onOpenRegions,
            )
            return@Column
        }

        // Past both empty guards: there IS a roadbook and at least one enabled category resolves
        // to POIs. From here on the list/strip/scroll render the visible (filtered) set only.
        @Suppress("NAME_SHADOWING")
        val pois = visiblePois

        // Route vs nearby, derived from the built route length (same signal the fields use).
        // A nearby set has no along-route positions, so the strip/scroll/detour cues don't
        // apply; distance is straight-line from the rider instead.
        val source = poiSourceFor(routeLengthMeters)

        // For a nearby build, keep only POIs still within the detour radius of the rider (the
        // cached set was filtered at fetch time, but the rider has since moved — drop the ones
        // now out of range so the list agrees with the data field and the radar band), and
        // order nearest-first. Route sets arrive pre-sorted along-route from PoiQuery.
        val sortedPois = if (source == PoiSource.NEARBY && riderLocation != null) {
            pois.map { it to haversine(riderLocation, LatLng(it.lat, it.lng)) }
                .filter { (_, d) -> d <= nearbyRadiusMeters.toDouble() }
                .sortedBy { (_, d) -> d }
                .map { (poi, _) -> poi }
        } else {
            pois
        }

        // Defer live churn to the LIST while the rider is interacting with it. A background
        // nearby refresh (or the continuous re-sort as they move) would otherwise shuffle rows
        // under their finger — jarring when they've scrolled down. So for a nearby set we
        // render a *snapshot* and only refresh it when they're back at the top and not
        // scrolling. (Opening a POI detail unmounts this screen entirely, so returning always
        // re-snapshots fresh — no separate guard needed for that.) Route sets don't
        // auto-refresh, so they render live as before. Map pins + data fields are NOT deferred
        // — only this list holds the rider's scroll focus.
        val interacting = listState.isScrollInProgress || listState.firstVisibleItemIndex > 0
        val displayPois = if (source == PoiSource.NEARBY) {
            val snapshot = remember { mutableStateOf(sortedPois) }
            if (!interacting) snapshot.value = sortedPois
            snapshot.value
        } else {
            sortedPois
        }

        // The actual LazyColumn row model: the displayed POIs with the resupply-gap banners
        // interleaved (each gap dropped in right AFTER its stock-up POI — "last resupply, then N km
        // of nothing"; a from-the-start gap leads the list). Route mode only ([gaps] is empty
        // otherwise), so nearby lists are pure POIs. Everything downstream that used to index into
        // [displayPois] by LazyColumn position now goes through THIS list so list index == entry
        // index stays true with the banners interleaved — see [visibleSpanMeters], the scrubber, and
        // the follow effect, which all translate via [ListEntry].
        val listEntries = remember(displayPois, gaps, source) {
            if (source != PoiSource.ROUTE || gaps.isEmpty()) displayPois.map { ListEntry.PoiEntry(it) }
            else buildGapInterleavedEntries(displayPois, gaps)
        }

        // The along-route km span of the currently visible list window (first..last visible
        // row) — drives the range bracket on the strip. Reading the LAST visible row (not just
        // the first) is what lets the indicator reach the end of the route when scrolled to the
        // bottom; a first-only read saturates several rows short of the final POIs.
        // derivedStateOf so it only recomputes when the visible window changes.
        val visibleSpanMeters by remember(listEntries, routeLengthMeters) {
            derivedStateOf {
                if (routeLengthMeters <= 0.0) return@derivedStateOf null
                val visible = listState.layoutInfo.visibleItemsInfo
                val firstIdx = visible.firstOrNull()?.index ?: return@derivedStateOf null
                val lastIdx = visible.last().index
                // The window may open/close on a gap banner; take the first/last POI entry within it
                // so the bracket spans real POIs, never a banner row (which has no along-route mark).
                val startM = (firstIdx..lastIdx).firstNotNullOfOrNull { listEntries.getOrNull(it)?.poiOrNull()?.distancesAlongRoute?.firstOrNull() }
                val endM = (lastIdx downTo firstIdx).firstNotNullOfOrNull { listEntries.getOrNull(it)?.poiOrNull()?.distancesAlongRoute?.firstOrNull() }
                if (startM == null || endM == null) return@derivedStateOf null
                // POIs arrive pre-sorted along-route, but clamp defensively so start <= end.
                minOf(startM, endM) to maxOf(startM, endM)
            }
        }

        // Nearby analog of [visibleSpanMeters]: the straight-line distance span of the visible
        // list window, feeding the SAME range bracket on the radar. Reads distances off the
        // rendered [displayPois] (nearest-first), so scrolling the list moves the bracket over the
        // proximity axis just as it does on the route timeline.
        val visibleNearbySpanMeters by remember(displayPois, riderLocation, source) {
            derivedStateOf {
                if (source != PoiSource.NEARBY || riderLocation == null) return@derivedStateOf null
                val visible = listState.layoutInfo.visibleItemsInfo
                val firstIdx = visible.firstOrNull()?.index ?: return@derivedStateOf null
                val lastIdx = visible.last().index
                val startPoi = displayPois.getOrNull(firstIdx) ?: return@derivedStateOf null
                val endPoi = displayPois.getOrNull(lastIdx) ?: return@derivedStateOf null
                val startM = haversine(riderLocation, LatLng(startPoi.lat, startPoi.lng))
                val endM = haversine(riderLocation, LatLng(endPoi.lat, endPoi.lng))
                minOf(startM, endM) to maxOf(startM, endM)
            }
        }

        // Manual-control latch, local to this composition and flipped SYNCHRONOUSLY the instant the
        // rider scrubs or drags. The authoritative [following] flag is hoisted in MainActivity, so
        // releasing it via [onUserScrolled] is an async round-trip; a live-position tick can fire
        // the follow effect in that gap and yank the list back (the "glued to the left after a
        // favorites toggle" bug — a header-button toggle never drags the list, so following was
        // never released, and the async release always lost the race to the next GPS tick). This
        // local latch lets the follow effect bail immediately, with no round-trip. It re-arms (back
        // to false) whenever the host re-engages [following] on a fresh field-tap entry.
        var userTookControl by remember { mutableStateOf(false) }
        LaunchedEffect(following) { if (following) userTookControl = false }

        // Timeline scrubbing: dragging the strip reports the finger's position as a fraction of the
        // strip width, which we map straight to a list index — the reverse of the strip mirroring
        // the list. Mapping to INDEX (not along-route distance) is what keeps it responsive when
        // POIs are few and far apart: each row gets an equal slice of the width, so even finger
        // travel scrolls evenly instead of forcing a long drag to reach a distant dot's true km.
        // A scrub is manual exploration, so it ends position-following (the same hook a hand scroll
        // uses). Guarded to >1 POI — a single-row strip has nothing to scrub.
        //
        // Smoothness without starving the scroll: a drag fires pointer moves dozens of times a
        // second. Cancelling an in-flight scrollToItem per move (to "avoid stacking") starves it —
        // each suspend call is cancelled by the next before it applies, so the list sticks. Instead
        // the handler just records the latest target index in a state; a single effect below
        // consumes it and scrolls. snapshotFlow coalesces bursts to the newest value, so we scroll
        // once per settled target, never stacking, never starved.
        // The strip's dots are POIs only (no gap banners), so the scrub fraction maps over the POI
        // count; the chosen POI is then translated to its LazyColumn entry index (banners shift it)
        // before scrolling. [lastPoiIndex] guards scrubbability against the POI count, not the row
        // count, so a list of one POI + a banner still correctly has nothing to scrub.
        val lastPoiIndex = displayPois.lastIndex
        val scrubbable = lastPoiIndex > 0
        var scrubTarget by remember { mutableStateOf(-1) }
        val onScrubFraction: ((Float) -> Unit)? = if (!scrubbable) null else { frac ->
            val poiIndex = (frac * lastPoiIndex).roundToInt().coerceIn(0, lastPoiIndex)
            val entryIndex = listEntries.entryIndexOfPoi(poiIndex)
            if (entryIndex != listState.firstVisibleItemIndex) {
                // Take manual control SYNCHRONOUSLY (local flag below), not only via the async
                // onUserScrolled hop to the host — otherwise a live-position tick fires the follow
                // effect before `following` flips and yanks the list back, gluing the scrub.
                userTookControl = true
                onUserScrolled()
                scrubTarget = entryIndex
            }
        }
        LaunchedEffect(listState, listEntries) {
            snapshotFlow { scrubTarget }
                .collect { target ->
                    if (target in listEntries.indices && target != listState.firstVisibleItemIndex) {
                        listState.scrollToItem(target)
                    }
                }
        }

        // The band above the list: a route timeline for a route build, or a proximity "radar"
        // for a nearby build (rider at the left edge, POIs by straight-line distance). Both
        // reuse RouteStrip; the nearby mode also carries the "Live" indicator, which has room
        // here that the header lacks.
        when (source) {
            PoiSource.ROUTE -> {
                RouteStrip(
                    pois = pois,
                    routeLengthMeters = routeLengthMeters,
                    progressMeters = progressMeters,
                    listStartMeters = visibleSpanMeters?.first,
                    listEndMeters = visibleSpanMeters?.second,
                    // Little yellow stars above favorite dots (route timeline only).
                    favoritePoiIds = favoritePoiIds,
                    // Red brackets over the no-resupply stretches, in a lane above the dots.
                    gaps = gaps,
                    useImperial = useImperial,
                    onScrub = onScrubFraction,
                )
                HorizontalDivider()
            }
            PoiSource.NEARBY -> {
                // Only show the radar once we can place dots (need a rider fix); otherwise the
                // list alone carries the screen until the first location arrives.
                if (riderLocation != null) {
                    RouteStrip(
                        pois = displayPois,
                        routeLengthMeters = 0.0,
                        riderLocation = riderLocation,
                        nearbyRadiusMeters = nearbyRadiusMeters,
                        // Straight-line span of the visible list window → the shared range bracket.
                        listStartMeters = visibleNearbySpanMeters?.first,
                        listEndMeters = visibleNearbySpanMeters?.second,
                        useImperial = useImperial,
                        onScrub = onScrubFraction,
                    )
                    HorizontalDivider()
                }
            }
        }

        // Mid-ride the list FOLLOWS the live position: the first POI still ahead is kept at the
        // top so "what's next" is always in view as the rider progresses — the list moves with
        // the bike glyph on the strip. The FIRST manual scroll ends following for good (the rider
        // is now exploring ahead; don't yank them back), via [onUserScrolled] on the hoisted
        // flag. It re-engages only on a fresh field-tap entry — NOT on returning from a POI
        // detail, where [following] survives the round-trip because it's hoisted in MainActivity.
        val canFollow = progressMeters != null && pois.isNotEmpty() && routeLengthMeters > 0.0

        // The row to keep at the top: the first POI still ahead of the rider (fall back to the
        // last row once all are passed). A PLAIN val, recomputed every recomposition — which is
        // how it tracks [progressMeters], a plain param the parent re-hands us on each position
        // tick. (derivedStateOf/snapshotFlow can't observe a plain param — only a snapshot State
        // — so they'd freeze at the first value; that was the "stuck" bug.) The follow effect
        // below is keyed on this, so it only *acts* when the index actually changes → one scroll
        // per POI crossing, not per metre.
        val followPoiIndex = progressMeters?.let { p ->
            pois.indexOfFirst { aheadMetersFor(it, p) != null }
                .let { if (it < 0) pois.lastIndex else it }
        } ?: -1
        // Translated to its LazyColumn entry index (gap banners shift it), so the follow scroll lands
        // on the right row with the banners interleaved.
        val followIndex = if (followPoiIndex < 0) -1 else listEntries.entryIndexOfPoi(followPoiIndex)

        // A hand drag (not our programmatic scroll — that emits no DragInteraction) ends
        // following via the host, which no-ops if already off — so this is safe to leave always
        // subscribed (no need to re-key on `following`, which would open a teardown race).
        LaunchedEffect(listState) {
            listState.interactionSource.interactions.collect {
                if (it is DragInteraction.Start) {
                    userTookControl = true   // synchronous local latch, same as the scrub path
                    onUserScrolled()
                }
            }
        }

        // The follow itself: keyed on the target row + following, so it re-runs exactly when the
        // rider crosses into a new POI (or following re-engages) — and moves there in THIS
        // coroutine, so a re-key cancels an in-flight scroll instead of stacking animations.
        // Near advances animate, large jumps snap (see [SMOOTH_FOLLOW_ROWS]).
        LaunchedEffect(followIndex, following, canFollow, userTookControl) {
            // Bail the moment the rider has taken manual control (scrub or drag). This local latch
            // is set synchronously, unlike the hoisted [following] whose release is an async hop —
            // without it a live-position tick re-runs this effect before [following] flips and yanks
            // the list back to [followIndex], gluing a scrub to the top (notably after a favorites
            // toggle, which never drags the list so nothing else releases following).
            if (userTookControl || !canFollow || !following || followIndex < 0) return@LaunchedEffect
            val current = listState.firstVisibleItemIndex
            if (followIndex == current && listState.firstVisibleItemScrollOffset == 0) return@LaunchedEffect
            if (abs(followIndex - current) <= SMOOTH_FOLLOW_ROWS) listState.animateScrollToItem(followIndex)
            else listState.scrollToItem(followIndex)
        }

        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(
                listEntries,
                key = { entry ->
                    when (entry) {
                        is ListEntry.PoiEntry -> entry.poi.id
                        is ListEntry.GapEntry -> "gap:${entry.gap.startMeters}:${entry.gap.endMeters}"
                    }
                },
            ) { entry ->
                if (entry is ListEntry.GapEntry) {
                    GapBanner(
                        gap = entry.gap,
                        progressMeters = progressMeters,
                        useImperial = useImperial,
                    )
                    HorizontalDivider()
                    return@items
                }
                val poi = (entry as ListEntry.PoiEntry).poi
                // Route: distance ahead/behind along the route. Nearby: straight-line from the
                // rider (shown in the "ahead" slot; a nearby POI is never "behind").
                val ahead: Double?
                val behind: Double?
                // Nearby: direction to the POI relative to the rider's heading (0 = straight on),
                // so the row answers "which way?". Null without a heading → the plain pin stays.
                val bearing: Float? = if (source == PoiSource.NEARBY && riderLocation != null && riderHeading != null) {
                    ((initialBearing(riderLocation, LatLng(poi.lat, poi.lng)) - riderHeading + 360.0) % 360.0).toFloat()
                } else {
                    null
                }
                if (source == PoiSource.NEARBY) {
                    ahead = riderLocation?.let { haversine(it, LatLng(poi.lat, poi.lng)) }
                    behind = null
                } else {
                    ahead = progressMeters?.let { aheadMetersFor(poi, it) }
                    // Known progress but no ahead-crossing ⇒ behind the rider; how far back.
                    behind = progressMeters?.takeIf { ahead == null }?.let { behindMetersFor(poi, it) }
                }
                // "Open on arrival": estimate the arrival clock time from the along-route distance
                // ahead + the rider's average speed, then judge the hours against *that* time (not
                // "now"). Route only: nearby places are minutes away and only straight-line distant,
                // so an ETA would be a poor guess that almost always agrees with "open now" — the
                // subheading shows the live verdict instead. Null (no ETA line) until there's a real
                // moving average — before the ride starts we don't fabricate one (see [etaArrival]).
                val arrival = if (source == PoiSource.ROUTE) ahead?.let { etaArrival(it, avgSpeedMps) } else null
                // Climb to a POI on a route: from the rider when we have progress, else the total
                // from the route start (position-independent fallback for no GPS / not started).
                val ascentMeters: Double? = when {
                    source != PoiSource.ROUTE -> null
                    progressMeters != null -> ascentForPoi(poi, progressMeters, routeElevationProfile)
                    else -> ascentFromStartForPoi(poi, routeElevationProfile)
                }
                // Absolute route mark, shown in the distance slot when there's no live progress so
                // the row still anchors the POI on the route (no GPS / not started). Null for nearby.
                val alongMeters = if (source == PoiSource.ROUTE && ahead == null && behind == null) {
                    poi.distancesAlongRoute.firstOrNull()
                } else {
                    null
                }
                PoiRow(
                    poi = poi,
                    hours = hoursOf(poi),
                    hasRoute = routeLengthMeters > 0,
                    aheadMeters = ahead,
                    behindMeters = behind,
                    alongMeters = alongMeters,
                    arrival = arrival,
                    ascentMeters = ascentMeters,
                    bearingDeg = bearing,
                    onClick = { onOpenPoi(poi) },
                    // Route mode: a per-row star (trailing) to favorite straight from the list.
                    // Live mode: no star (favorites are route-only) — direction + distance instead.
                    favoritable = routeMode,
                    isFavorite = poi.id in favoritePoiIds,
                    onToggleFavorite = { fav -> onToggleFavorite(poi, fav) },
                    useImperial = useImperial,
                )
                HorizontalDivider()
            }
        }
    }
}

/**
 * One row in the overview [LazyColumn]: either a POI or a resupply-gap banner wedged between POIs.
 * Interleaving the two into a single list keeps the LazyColumn's item index == entry index, so the
 * range bracket, scrubber, and position-follow can all keep translating POI↔row positions through
 * this list rather than guessing where the banners landed.
 */
private sealed interface ListEntry {
    data class PoiEntry(val poi: Poi) : ListEntry
    data class GapEntry(val gap: ResupplyGap) : ListEntry
}

/** The POI carried by this entry, or null for a gap banner (so index scans can skip banners). */
private fun ListEntry.poiOrNull(): Poi? = (this as? ListEntry.PoiEntry)?.poi

/**
 * The entry (row) index of the [poiIndex]-th POI in the list — i.e. where that POI actually sits once
 * the gap banners are interleaved. Scans for the Nth [ListEntry.PoiEntry]; falls back to the last row
 * if the POI index runs past the end (defensive — callers already clamp to the POI count).
 */
private fun List<ListEntry>.entryIndexOfPoi(poiIndex: Int): Int {
    var seen = -1
    forEachIndexed { entryIdx, entry ->
        if (entry is ListEntry.PoiEntry) {
            seen++
            if (seen == poiIndex) return entryIdx
        }
    }
    return lastIndex.coerceAtLeast(0)
}

/**
 * Interleave the resupply-gap banners into the sorted POI list. Each gap is dropped in right AFTER
 * the row for its stock-up POI ([ResupplyGap.startPoi]) — so the list reads "last resupply … then N
 * km of nothing". A gap running from the route start (null [ResupplyGap.startPoi]) leads the list; a
 * gap whose stock-up POI isn't in the visible/rendered set (e.g. filtered out) also leads, so the
 * warning is never silently dropped. Matched by POI id. [pois] is assumed pre-sorted along-route.
 */
private fun buildGapInterleavedEntries(pois: List<Poi>, gaps: List<ResupplyGap>): List<ListEntry> {
    // Group gaps by the id of the POI they should follow (null → lead the list).
    val afterId: Map<String?, List<ResupplyGap>> = gaps.groupBy { it.startPoi?.id }
    val visibleIds = pois.mapTo(HashSet()) { it.id }
    val out = ArrayList<ListEntry>(pois.size + gaps.size)
    // Gaps whose stock-up POI leads the list OR isn't rendered: surface them at the very top.
    afterId[null].orEmpty().forEach { out.add(ListEntry.GapEntry(it)) }
    gaps.filter { it.startPoi != null && it.startPoi.id !in visibleIds }
        .forEach { out.add(ListEntry.GapEntry(it)) }
    for (poi in pois) {
        out.add(ListEntry.PoiEntry(poi))
        afterId[poi.id].orEmpty().forEach { out.add(ListEntry.GapEntry(it)) }
    }
    return out
}

// Gap-severity thresholds (metres) for the banner's colour ramp: a gap is worse the longer it runs
// with no way to refill. Below [GAP_SEVERE_M] it's amber (notable), beyond it red (plan ahead).
private const val GAP_SEVERE_M = 25_000.0

/**
 * The inline resupply-gap banner — a compact, color-coded strip wedged into the overview list right
 * after the last place to stock up. Reads as "⚠ N km with no resupply", with a thin red/amber route
 * segment echoing the timeline bracket + the detail popover, and a mid-ride status trailer ("you're
 * in it" / "ahead"). Shares the gap-red language with the header (!) and the popover so the whole
 * feature reads as one. Severity ([GAP_SEVERE_M]) picks amber vs red so a monster gap stands out
 * from a merely-notable one.
 */
@Composable
private fun GapBanner(
    gap: ResupplyGap,
    progressMeters: Double?,
    useImperial: Boolean,
) {
    val severe = gap.lengthMeters >= GAP_SEVERE_M
    val accent = if (severe) Color(0xFFE53935) else EtaCloseCallAmber
    // Mid-ride status against the rider's position: inside the gap now, still ahead, or passed.
    val status = progressMeters?.let { p ->
        when {
            p in gap.startMeters..gap.endMeters -> "You're in it"
            gap.startMeters > p -> "Ahead"
            else -> "Passed"
        }
    }
    val passed = status == "Passed"
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    // Mirror [PoiRow]'s skeleton exactly — same start/end padding, a 40dp leading disc, the same
    // 12dp gap to a weight-1 text column — so the banner reads as a sibling row, not a foreign band.
    // A faint accent tint behind it (and the coloured disc) is the only thing that sets it apart.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(accent.copy(alpha = if (passed) 0.04f else 0.10f))
            .alpha(if (passed) 0.5f else 1f)
            .padding(start = 8.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Accent disc in the category-icon slot (40dp), carrying the warning glyph — aligns the
        // banner's left rail with the POI rows' category discs above and below it.
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.size(12.dp))
        // One line: the gap length in the accent colour + "no resupply". The km span is dropped —
        // the stock-up POI is the row directly above and the next-supply POI the row directly below,
        // so the span is already implied by the banner's position between them.
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
            Text(
                formatDistance(gap.lengthMeters, useImperial),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
            )
            Spacer(Modifier.size(6.dp))
            Text(
                "no resupply",
                style = MaterialTheme.typography.bodyMedium,
                color = dim,
                maxLines = 1,
            )
        }
        // Trailing status (the star/chevron slot): a mid-ride pill, emphasising "You're in it".
        if (status != null) {
            val inGap = status == "You're in it"
            Text(
                status,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (inGap) FontWeight.Bold else FontWeight.Medium,
                color = if (inGap) Color.White else dim,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (inGap) accent else MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun Header(
    buildState: BuildState,
    showStatusLine: Boolean,
    showIcon: Boolean,
    liveOn: Boolean,
    hasFix: Boolean,
    overRoute: Boolean,
    onToggleLive: (Boolean) -> Unit,
    showFavoritesFilter: Boolean,
    favoritesOnly: Boolean,
    onToggleFavoritesFilter: () -> Unit,
    hasResupplyGap: Boolean,
    onShowGaps: () -> Unit,
    updateAvailable: Boolean,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Wordmark: the full squircle icon (dark tile behind the R) + "RESUPPLY" as themed
        // text. The squircle is used (not the transparent mark) so the cream R keeps its
        // dark backing and stays readable on both the light and dark Karoo themes — the
        // same reason the placeholder uses it. Image (not Icon) so it keeps its own
        // route/dot colours instead of being flattened to a single tint. The text uses
        // onSurface so it flips with the theme.
        //
        // The icon is absent until a build lands places; then it glides in from the left
        // (slide + fade) while "RESUPPLY" stays anchored — so the mark reads as arriving,
        // not as the whole wordmark shifting. expandHorizontally lets the text slide over
        // to make room instead of jumping. Slower, eased motion keeps it modern, not cute.
        AnimatedVisibility(
            visible = showIcon,
            enter = fadeIn(animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing)) +
                slideInHorizontally(
                    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
                    initialOffsetX = { -it },
                ) +
                expandHorizontally(
                    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Start,
                ),
            exit = fadeOut(animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing)) +
                shrinkHorizontally(
                    animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Start,
                ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = resupplyLogo(),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.size(8.dp))
            }
        }
        // The wordmark sizes to its content (no flex weight), so "RESUPPLY" is never truncated — at
        // the compact label size it fits the narrow (256dp) Karoo screen alongside the action icons.
        // maxLines=1 keeps it on the baseline; the flexible spacer below absorbs the slack and pushes
        // the icon cluster to the right edge.
        Text(
            "RESUPPLY",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Spacer(Modifier.size(8.dp))
        // The flexible middle region: transient build feedback only. It lives INSIDE the weight(1f)
        // box so it occupies slack without widening the row and pushing the gear off-screen.
        Box(modifier = Modifier.weight(1f)) {
            // Transient build feedback only (the spinner).
            if (showStatusLine && buildState is BuildState.Building) BuildStatusLine(buildState)
        }
        // The header action cluster: DANGER (!) — STAR — GEAR. Three equal 36dp touch slots, each
        // holding the SAME 26dp glyph — the slot hugs the glyph (just ~5dp of padding each side) so the
        // icons sit close together with tight, even spacing, not marooned in oversized boxes. The whole
        // cluster is pulled off the right bezel by the Row's 16dp end padding so the gear (the edge-most,
        // hardest-to-hit target) sits comfortably inside the screen, reachable with gloved hands.
        //
        // Every slot is ALWAYS present — an inactive warning / hidden favorites filter renders an empty
        // 36dp spacer rather than collapsing — so toggling favorites (which flips the gap warning on/
        // off) never changes the cluster width and the header never bounces.
        // Live toggle chip: shows the live state and flips it in place, without a Settings trip.
        // Present route-less (on or off) and over a route while live is on. It takes over the
        // (!) + star slots, which are route-only and so always empty in those cases. It must NOT
        // sit in the weight(1f) box above: once the header logo slides in, "RESUPPLY" + the fixed
        // cluster leave that box ~0dp wide on the 256dp Karoo, squeezing the chip out entirely.
        if ((liveOn || !overRoute) && !hasResupplyGap && !showFavoritesFilter) {
            LiveChip(on = liveOn, tracking = hasFix, onToggle = onToggleLive)
        } else {
            if (hasResupplyGap) {
                AppHeaderAction(
                    icon = Icons.Filled.Warning,
                    contentDescription = "Show resupply gaps",
                    tint = Color(0xFFE53935),
                    onClick = onShowGaps,
                )
            } else {
                Spacer(Modifier.size(36.dp))
            }
            if (showFavoritesFilter) {
                AppHeaderAction(
                    icon = if (favoritesOnly) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (favoritesOnly) "Show all places" else "Show favorites only",
                    tint = if (favoritesOnly) FavoriteYellow else MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onToggleFavoritesFilter,
                )
            } else {
                Spacer(Modifier.size(36.dp))
            }
        }
        // The gear carries a small accent sparkle when an app update is waiting — a playful hint, not
        // a tap target: the gear still opens Settings, where the update section + shortcut live. The
        // same sparkle vocabulary (and bounce-in) as the Settings top-bar update affordance.
        Box {
            AppHeaderAction(
                icon = Icons.Filled.Settings,
                contentDescription = "Settings",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = onOpenSettings,
            )
            if (updateAvailable) {
                val sparkle = remember { Animatable(0f) }
                LaunchedEffect(Unit) {
                    sparkle.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessLow,
                        ),
                    )
                }
                // The accent sparkle, floated just off the gear's top-right corner (a small outward
                // offset so it doesn't touch the gear) — no background.
                Icon(
                    Icons.Filled.AutoAwesome,
                    contentDescription = "Update available",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 3.dp, y = (-3).dp)
                        .size(13.dp)
                        .graphicsLayer { scaleX = sparkle.value; scaleY = sparkle.value },
                )
            }
        }
    }
}

/**
 * The resupply-gap popover: a list of every gap on the route, worst-first, each as a mini-route card
 * showing how far the no-resupply stretch runs, where it sits (km markers under the bar), and the
 * resupply bounding it — "stock up at X → next supply at Y" (or "from the start" / "to the finish" at
 * the route ends). Mid-ride, a gap the rider is inside or approaching is flagged. All distances in
 * the rider's units.
 *
 * A custom [Dialog] (not an AlertDialog) so the dismiss lives as a compact X in the slim header row
 * instead of eating a full bottom button row — the whole surface is given to the gaps.
 */
@Composable
private fun ResupplyGapDialog(
    gaps: List<ResupplyGap>,
    routeLengthMeters: Double,
    progressMeters: Double?,
    useImperial: Boolean,
    onDismiss: () -> Unit,
) {
    val gapRed = Color(0xFFE53935)
    val sorted = remember(gaps) { gaps.sortedByDescending { it.lengthMeters } }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 16.dp)) {
                // Slim header: a small warning glyph + count, with the X close pulled to the far
                // right — no hero circle, no centered title block, no bottom button row.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = gapRed,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        if (sorted.size == 1) "1 resupply gap" else "${sorted.size} resupply gaps",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Close",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.size(4.dp))
                Column(
                    modifier = Modifier
                        .heightIn(max = 340.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(end = 8.dp),   // balance the header's tighter end padding for the X
                ) {
                    sorted.forEachIndexed { i, gap ->
                        if (i > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                        GapRow(gap, routeLengthMeters, progressMeters, useImperial, gapRed)
                    }
                }
            }
        }
    }
}

/**
 * One gap in the popover, as a mini-route card echoing the overview's timeline language: a hero
 * length + mid-ride status on top, a thin full-route bar with the no-resupply stretch drawn as a red
 * segment at its true along-route position (end dots mark the bounding resupply, a rider tick shows
 * where you are mid-ride), and the two bounding places anchored under their respective ends —
 * "stock up here" under the left dot, "next supply" under the right. So a glance reads where on the
 * route the gap sits and what bookends it, not just a stack of numbers.
 */
@Composable
private fun GapRow(
    gap: ResupplyGap,
    routeLengthMeters: Double,
    progressMeters: Double?,
    useImperial: Boolean,
    gapRed: Color,
) {
    // Mid-ride status against the rider's position: inside the gap now, still ahead, or passed.
    val status = progressMeters?.let { p ->
        when {
            p in gap.startMeters..gap.endMeters -> "In this gap now"
            gap.startMeters > p -> "Ahead"
            else -> "Passed"
        }
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    Column(modifier = Modifier.fillMaxWidth()) {
        // Hero line: the gap length in red + "no resupply", with the mid-ride status as a soft pill
        // pushed to the far right so it reads as a state badge, not body copy.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                formatDistance(gap.lengthMeters, useImperial),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = gapRed,
            )
            Spacer(Modifier.size(6.dp))
            Text(
                "no resupply",
                style = MaterialTheme.typography.bodyMedium,
                color = dim,
                modifier = Modifier.weight(1f),
            )
            if (status != null) {
                val inGap = status == "In this gap now"
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (inGap) FontWeight.Bold else FontWeight.Medium,
                    color = if (inGap) Color.White else dim,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (inGap) gapRed else MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.size(8.dp))
        // The mini route bar: the whole route as a thin line, the gap as a red segment at its true
        // fraction, end dots at the bounding resupply, and a rider tick when mid-ride.
        GapRouteBar(
            gap = gap,
            routeLengthMeters = routeLengthMeters,
            progressMeters = progressMeters,
            gapRed = gapRed,
            trackColor = trackColor,
            modifier = Modifier.fillMaxWidth().height(14.dp),
        )
        Spacer(Modifier.size(6.dp))
        // The two bounding places, anchored under their ends of the bar (left = stock up, right =
        // next supply) so the labels read as the dots they sit beneath. Each carries the along-route
        // km of that end, so the card answers "where does the gap start / end" — the thing the old
        // layout was missing.
        Row(modifier = Modifier.fillMaxWidth()) {
            GapBound(
                caption = "Stock up",
                atMeters = gap.startMeters,
                poi = gap.startPoi,
                fallback = "Start line",
                alignEnd = false,
                useImperial = useImperial,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.size(12.dp))
            GapBound(
                caption = "Next supply",
                atMeters = gap.endMeters,
                poi = gap.endPoi,
                fallback = "Finish line",
                alignEnd = true,
                useImperial = useImperial,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The gap's mini-route bar: a thin full-route track with the no-resupply stretch painted as a red
 * segment between [ResupplyGap.startMeters]/[endMeters] (positioned by their fraction of the route),
 * capped by a dot at each bounding resupply, and a rider tick at [progressMeters] when mid-ride — so
 * the card shows WHERE on the route the gap sits at a glance, in the same visual language as the
 * overview timeline.
 */
@Composable
private fun GapRouteBar(
    gap: ResupplyGap,
    routeLengthMeters: Double,
    progressMeters: Double?,
    gapRed: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    val riderColor = Color(0xFFE53935)
    androidx.compose.foundation.Canvas(modifier = modifier) {
        val midY = size.height / 2f
        val cap = 3.dp.toPx()                 // inset so end dots/tick aren't clipped at the edges
        val axisL = cap
        val axisR = size.width - cap
        fun xAt(m: Double) = axisL + ((m / routeLengthMeters).coerceIn(0.0, 1.0).toFloat()) * (axisR - axisL)

        // The full route as a faint track.
        drawLine(trackColor, Offset(axisL, midY), Offset(axisR, midY), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)

        // The gap stretch as a bold red segment.
        val sx = xAt(gap.startMeters)
        val ex = xAt(gap.endMeters)
        drawLine(gapRed, Offset(sx, midY), Offset(ex, midY), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)

        // End dots mark the bounding resupply (filled red ring so they read as "the place").
        val dotR = 3.5.dp.toPx()
        drawCircle(gapRed, radius = dotR, center = Offset(sx, midY))
        drawCircle(gapRed, radius = dotR, center = Offset(ex, midY))

        // Rider tick: a short vertical mark at the current position, so "where am I vs this gap"
        // reads off the bar. Only when mid-ride and within the route.
        progressMeters?.takeIf { it in 0.0..routeLengthMeters }?.let { p ->
            val rx = xAt(p)
            drawLine(
                riderColor,
                Offset(rx, midY - size.height / 2f),
                Offset(rx, midY + size.height / 2f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * One end of the gap bar: a small grey caption ("Stock up" / "Next supply"), the along-route km of
 * that end as the bold anchor ([atMeters] — the "where" the old layout lacked), then the bounding
 * place's name + category. Aligned to its end of the bar ([alignEnd] right-aligns the next-supply
 * end). [fallback] stands in when the bound is a route end (no resupply there), where the km is still
 * the real 0 / finish position.
 */
@Composable
private fun GapBound(
    caption: String,
    atMeters: Double,
    poi: Poi?,
    fallback: String,
    alignEnd: Boolean,
    useImperial: Boolean,
    modifier: Modifier = Modifier,
) {
    val cat = poi?.let { Category.ofType(it.type) }
    val name = poi?.name?.takeIf { it.isNotBlank() } ?: cat?.label ?: fallback
    val sub = if (poi != null && cat != null && !poi.name.isNullOrBlank()) cat.label else null
    val align = if (alignEnd) Alignment.End else Alignment.Start
    val textAlign = if (alignEnd) TextAlign.End else TextAlign.Start
    Column(modifier = modifier, horizontalAlignment = align) {
        Text(
            caption,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = textAlign,
        )
        // The along-route position of this end — the "where" anchor, bolded so the card answers
        // where the gap starts and ends at a glance.
        Text(
            formatDistance(atMeters, useImperial),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = textAlign,
            maxLines = 1,
        )
        Text(
            name,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (sub != null) {
            Text(
                sub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The shared favorites star toggle: an outlined star that crossfades to a filled yellow star
 * when [filled], with a small scale bump on change so the tap reads without being cute. Used by
 * the header filter and the per-row favorite control so both animate identically.
 */
@Composable
private fun StarToggle(
    filled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tint by androidx.compose.animation.animateColorAsState(
        targetValue = if (filled) FavoriteYellow else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "starTint",
    )
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (filled) 1.15f else 1f,
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "starScale",
    )
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            imageVector = if (filled) Icons.Filled.Star else Icons.Outlined.StarBorder,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer(scaleX = scale, scaleY = scale),
        )
    }
}

/**
 * A slow-breathing green dot — the shared "live" motif. Used in the header [LiveChip] and the
 * enable-live invitation, so both read as the same feature. Confined to the dot so motion
 * stays subtle on a bike computer glanced at speed.
 */
@Composable
private fun PulsingDot(size: Dp, color: Color = openGreen) {
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "livePulse")
    val alpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
        ),
        label = "livePulseAlpha",
    )
    Box(
        modifier = Modifier
            .size(size)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color),
    )
}

/**
 * The header "Live" toggle chip. Always present route-less (so the control the rider just tapped
 * never vanishes) and while live runs over a route (where tapping returns to the roadbook). Plain
 * dot + label, no background, in one footprint so flipping it never moves anything:
 *  - off: hollow grey ring, grey label;
 *  - on, no fix yet: solid grey dot — live, waiting on GPS;
 *  - on, tracking: pulsing green dot, green label.
 * Fills the 72dp (!)+star slot pair (route-only, so empty whenever the chip shows), all of it a
 * glove-sized tap target. No ripple: the state flip itself is the feedback, and a ripple across the
 * whole 72dp slot read as a stray grey bar beside the label.
 */
@Composable
private fun LiveChip(on: Boolean, tracking: Boolean, onToggle: (Boolean) -> Unit) {
    val active = on && tracking
    val color = if (active) openGreen else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(width = 72.dp, height = 36.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = if (on) "Stop live search" else "Start live search",
                onClick = { onToggle(!on) },
            ),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(end = 4.dp),
        ) {
            when {
                active -> PulsingDot(size = 8.dp)
                on -> Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                else -> Box(Modifier.size(8.dp).border(1.5.dp, color, CircleShape))
            }
            Spacer(Modifier.size(5.dp))
            Text(
                "Live",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = color,
                maxLines = 1,
            )
        }
    }
}

/**
 * The header's primary line, only used for transient build feedback: the current build
 * phase, with a spinner. The steady-state place count lives in the timeline strip below, so
 * idle/success leave this line blank — the logo and action icons carry the header on their
 * own. Errors are NOT shown here: the header is too narrow to render a message legibly (it'd
 * ellipsize to an unreadable "No…"), and build errors already surface as a system
 * notification, while the no-places/no-fix cases land on the overview's own prompt state.
 */
@Composable
private fun BuildStatusLine(state: BuildState) {
    when (state) {
        is BuildState.Building -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(8.dp))
            Text(
                state.phase,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        is BuildState.Error, is BuildState.Success, is BuildState.Idle -> Unit
    }
}

@Composable
private fun PoiRow(
    poi: Poi,
    hours: OpeningHours.Hours?,
    hasRoute: Boolean,
    // Meters still to ride to reach this POI; null when unknown or already passed.
    aheadMeters: Double?,
    // Meters behind the rider once passed (≥0); null when still ahead / no position.
    behindMeters: Double?,
    // The POI's absolute route mark (metres along the route), shown in the distance slot as a
    // fallback when there's no live progress (no GPS / not started). Null when ahead/behind applies.
    alongMeters: Double?,
    // Estimated arrival clock time for a POI ahead on a route; null when not applicable (nearby,
    // passed, or no live speed). Drives the "open on arrival" ETA line.
    arrival: java.util.Calendar?,
    // Total climb (metres, ≥0) to reach this POI: from the rider with live progress, else the total
    // from the route start (the caller resolves which). Null when nearby / no profile → chip omitted.
    ascentMeters: Double?,
    // Nearby only: direction to the POI relative to the rider's heading (degrees, 0 = straight on).
    // Null → the trailing readout shows a plain pin.
    bearingDeg: Float?,
    onClick: () -> Unit,
    // Route mode: show the trailing star to favorite from the list. Live mode: false → the
    // direction + distance readout instead (favorites are route-only).
    favoritable: Boolean,
    isFavorite: Boolean,
    onToggleFavorite: (Boolean) -> Unit,
    // Render distances in miles/feet instead of km/m (resolved units mode).
    useImperial: Boolean,
) {
    val style = styleForType(poi.type)
    val passed = behindMeters != null
    // Passed POIs recede further so the ahead ones stand out, but stay tappable (scroll
    // up to backtrack to a water stop you rode past).
    val rowAlpha = if (passed) 0.35f else 1f
    // Layout, route mode: a stacked two-line row.
    //   top:  <icon+ETA>  <name · type (weight 1)>  <fav star, centred on the top row>
    //   below: <meta strip>  — its own full-width line, so distance/climb/detour can never be
    //          clipped by the star or icon columns.
    // Nearby: one line — <icon> <name · subheading> <arrow over distance>.
    // Top padding on the whole block + a small gap before the meta line; no per-column dead space
    // because the top row is center-aligned and only as tall as the icon / name+type.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .alpha(rowAlpha)
            .padding(start = 8.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Left rail: just the category icon (its badge dot already carries open/closed).
            StatusIcon(style = style, hours = hours)
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    poi.name ?: "Unnamed",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Subheading: ETA clock (tinted by open-on-arrival status) + "opens …" when shut.
                // Replaces the old category label — which was usually redundant with the name
                // ("Toilet · Toilet") — and folds the ETA in from the icon rail so the whole status
                // reads on one glanceable line.
                PoiSubheading(poi = poi, hours = hours, arrival = arrival, nearby = !hasRoute)
            }
            // Route mode: a star to favorite from the list. Nearby: the direction + distance readout
            // (the row itself is the tap target, so no chevron).
            if (favoritable) {
                StarToggle(
                    filled = isFavorite,
                    contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
                    onClick = { onToggleFavorite(!isFavorite) },
                    modifier = Modifier.size(TRAILING_WIDTH),
                )
            } else if (!hasRoute && aheadMeters != null) {
                Spacer(Modifier.size(8.dp))
                NearbyReach(meters = aheadMeters, bearingDeg = bearingDeg, useImperial = useImperial)
            }
        }
        // Route mode only: the full-width reach-stats strip on its own line below — distance, climb,
        // detour as icon+value chips spanning the row, so the detour chip is never clipped. Nearby has
        // only a distance, which lives in the trailing readout above, so the row stays one line.
        if (hasRoute) {
            // A little breathing room before the meta line so the row doesn't read as one dense block.
            Spacer(Modifier.size(5.dp))
            RouteStatsStrip(
                aheadMeters = aheadMeters,
                behindMeters = behindMeters,
                alongMeters = alongMeters,
                ascentMeters = ascentMeters,
                detourMeters = poi.detourMeters,
                useImperial = useImperial,
            )
        }
    }
}

/**
 * Nearby row's trailing readout: an arrow pointing at the POI relative to the rider's heading, over
 * the straight-line distance. The pin stands in while there's no heading (see HeadingHold), so the
 * slot never changes shape.
 */
@Composable
private fun NearbyReach(meters: Double, bearingDeg: Float?, useImperial: Boolean) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier.widthIn(min = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            if (bearingDeg != null) Icons.Filled.Navigation else Icons.Filled.Place,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(24.dp).rotate(bearingDeg ?: 0f),
        )
        Text(
            formatKm(meters, useImperial),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
        )
    }
}

/**
 * The category icon disc with the open/closed status as a small badge dot in the
 * bottom-right corner (green=open, red=closed, grey=seasonal). Nothing is drawn for
 * unknown/no hours, so we never imply a status we don't have. The dot has a white ring
 * so it stays legible against any icon color.
 */
@Composable
private fun StatusIcon(style: CategoryStyle, hours: OpeningHours.Hours?) {
    val status = remember(hours) { hours?.status() }
    // Grey only for a GENUINELY seasonal schedule — a base week we parsed but with month-scoped
    // rules dropped, so the firm open/closed could be off-season. An unparseable spec (rawFallback)
    // or a place with no hours on record reports UNKNOWN below and draws nothing, per the rule that
    // we never imply a status we don't have.
    val seasonal = hours?.seasonal == true
    val badge: Color? = when {
        seasonal -> seasonalGrey
        status?.state == OpeningHours.OpenState.OPEN -> openGreen
        status?.state == OpeningHours.OpenState.CLOSED -> closedRed
        else -> null
    }
    Box(modifier = Modifier.size(40.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(style.color),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                style.icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp * style.iconScale),
            )
        }
        badge?.let {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(it),
            )
        }
    }
}

/**
 * Compact reach-stats strip for a list row — the list-sized echo of the detail view's
 * trip-computer panel. One short line of icon+value chips: distance (primary, the hero), climb,
 * detour. Measured FROM THE RIDER with live progress ("4.2km", "↑86m"); falls back to absolute
 * numbers without a fix (the POI's route mark "km42", total climb "Σ…"). Each chip appears only
 * when it has a value, so a flat/detour-free POI just shows distance. Deliberately small (labelSmall)
 * so the row stays compact — the detail panel carries the big readout.
 */
@Composable
private fun RouteStatsStrip(
    aheadMeters: Double?,
    behindMeters: Double?,
    alongMeters: Double?,
    ascentMeters: Double?,
    detourMeters: Int,
    useImperial: Boolean,
) {
    // Fill the full row width and spread the chips across it (SpaceBetween) instead of clustering
    // them on the left with dead space to the right. Distance sits flush left, detour flush right,
    // climb balanced between — a tidy trip-computer readout that uses the whole line.
    //
    // Colour is reserved for ELECTIVE cost — a decision the rider can act on. Only the detour
    // qualifies: it's extra distance paid *only if* you choose this POI, so its dim → amber → red
    // ramp (reusing the ETA palette) flags "is this worth going off-route for?". Distance and climb
    // stay neutral dim: they're descriptive, not decisions — the climb to an on-route POI happens
    // whether or not you stop there, so colouring it would flag effort you've already committed to.
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        // Distance chip — the HERO: the live "to go" is the anchor stat, so it gets the primary
        // accent (bold) to lead the row. Behind (↓) and the no-progress route-mark fallback aren't
        // the live to-go, so they stay dim — the accent is specifically "distance remaining".
        when {
            aheadMeters != null ->
                StatChip(Icons.Filled.Place, formatKm(aheadMeters, useImperial), MaterialTheme.colorScheme.primary)
            behindMeters != null ->
                StatChip(Icons.Filled.Place, "↓${formatKm(behindMeters, useImperial)}", dim)
            alongMeters != null ->
                // No-progress fallback: the POI's absolute route position, formatted like any
                // distance. The Place icon carries the "static position" meaning.
                StatChip(Icons.Filled.Place, formatKm(alongMeters, useImperial), dim)
        }
        // Climb chip — neutral dim: descriptive terrain, not an elective cost (you climb it to
        // reach an on-route POI whether or not you stop), so no effort colour.
        if (ascentMeters != null) {
            StatChip(Icons.Filled.Terrain, "↑${formatAscentCompact(ascentMeters, useImperial)}", dim)
        }
        // Detour chip — dim under ~300 m (basically on-route), amber to ~1 km, red beyond (a real
        // diversion off the line).
        if (detourMeters > 0) {
            StatChip(
                Icons.AutoMirrored.Filled.AltRoute,
                "+${formatDistance(detourMeters, useImperial)}",
                effortColor(detourMeters.toDouble(), amberAt = DETOUR_AMBER_M, redAt = DETOUR_RED_M, dim = dim),
            )
        }
    }
}

// Detour effort thresholds (metres): below amber it's basically on-route, red is a real diversion.
private const val DETOUR_AMBER_M = 300.0
private const val DETOUR_RED_M = 1000.0

/** Dim below [amberAt], amber up to [redAt], red beyond — the shared green/amber/red effort ramp. */
@Composable
private fun effortColor(value: Double, amberAt: Double, redAt: Double, dim: Color): Color = when {
    value >= redAt -> closedRed
    value >= amberAt -> EtaCloseCallAmber
    else -> dim
}

/** One icon+value chip in [RouteStatsStrip], tinted by its [color] (effort ramp or neutral dim). */
@Composable
private fun StatChip(icon: androidx.compose.ui.graphics.vector.ImageVector, value: String, color: Color) {
    // Coloured chips (above the dim baseline) read as a signal, so weight them; dim stays normal.
    val emphasised = color != MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
        Spacer(Modifier.size(2.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (emphasised) FontWeight.Bold else FontWeight.Normal,
            color = color,
            maxLines = 1,
        )
    }
}

/**
 * The POI's one-line subheading, under the name. Two mutually-exclusive forms, same row height:
 *
 *   • With an arrival estimate: a clock-tinted ETA ("14:35") carrying the open-on-arrival verdict in
 *     COLOR (green open / amber tight / red closed / grey unknown), with a dim "· opens 14:00" /
 *     "· closes 18:00" trailer when there's a reopen/close edge worth naming. No category label —
 *     it'd be redundant with the icon, and the ETA is the more useful signal.
 *   • Nearby (no estimate — route only): the live verdict, "Open · closes 19:00" / "Closed · opens 14:00"
 *     — the place is right around you, so now is what counts.
 *   • Otherwise without an estimate (a route planned at home before the ride, or no hours on
 *     record): the category label instead, so the line isn't naked — someone planning a route
 *     wants to see what each stop is.
 */
@Composable
private fun PoiSubheading(poi: Poi, hours: OpeningHours.Hours?, arrival: java.util.Calendar?, nearby: Boolean) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    // Fixed height so the row is identical whichever subheading shows. 20dp ≈ the clock icon +
    // bodyMedium line.
    Row(
        modifier = Modifier.height(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Nearby (never has an ETA): the place is right around you, so what matters is whether it's
        // open NOW — "Open · closes 19:00" / "Closed · opens 14:00". The category is already carried
        // by the icon. Falls through to the category label when the hours give no verdict.
        val now = if (nearby) remember(hours) { hours?.status() } else null
        if (now != null && now.state != OpeningHours.OpenState.UNKNOWN) {
            val open = now.state == OpeningHours.OpenState.OPEN
            Text(
                when {
                    hours?.is247 == true -> "Open 24/7"
                    open -> "Open"
                    else -> "Closed"
                },
                style = MaterialTheme.typography.bodyMedium,
                // Seasonal hours stay grey, matching the icon badge: the base week may be off-season.
                color = when {
                    hours?.seasonal == true -> seasonalGrey
                    open -> openGreen
                    else -> closedRed
                },
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            val trailer = remember(hours) { hours?.nowEdgeLabel() }
            if (trailer != null) {
                Text(
                    "  ·  $trailer",
                    style = MaterialTheme.typography.bodySmall,
                    color = dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            return@Row
        }
        if (arrival == null) {
            // No ETA → the category label, as a planning aid (and so the line isn't blank).
            Text(
                labelForPoi(poi),
                style = MaterialTheme.typography.bodyMedium,
                color = dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            return@Row
        }
        val status = remember(hours, arrival.timeInMillis) {
            hours?.arrivalStatus(arrival) ?: OpeningHours.ArrivalStatus.UNKNOWN
        }
        val etaColor = when (status) {
            OpeningHours.ArrivalStatus.OPEN -> openGreen
            OpeningHours.ArrivalStatus.CLOSE_CALL -> EtaCloseCallAmber
            OpeningHours.ArrivalStatus.CLOSED -> closedRed
            OpeningHours.ArrivalStatus.UNKNOWN -> dim
        }
        Icon(
            Icons.Filled.Schedule,
            contentDescription = null,
            tint = etaColor,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.size(4.dp))
        Text(
            formatEtaClock(arrival),
            style = MaterialTheme.typography.bodyMedium,
            color = etaColor,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        // Trail a dim edge detail, judged against the ARRIVAL time, so the ETA isn't a bare verdict:
        //   CLOSED     → "· opens 14:00" (when it reopens *after* you get there)
        //   CLOSE_CALL → "· closes 18:00" / "· opens 14:00" (the edge you're cutting fine)
        val trailer = remember(hours, arrival.timeInMillis) { hours?.arrivalEdgeLabel(arrival) }
        if (trailer != null) {
            Text(
                "  ·  $trailer",
                style = MaterialTheme.typography.bodySmall,
                color = dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Shown when a roadbook is built but every category is toggled off, so the filtered list is
 * empty. Distinct from [EmptyState]: the POIs exist in memory, so a rebuild would be pointless —
 * the fix is to re-enable a category. Points the rider straight at Settings instead of offering a
 * build. Keeps the same 72.dp mark slot + centered layout as the other empty faces so switching
 * to/from it doesn't jump.
 */
@Composable
private fun NoCategoriesState(onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = resupplyLogo(),
            contentDescription = null,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "No categories selected",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(20.dp))
        // Same dark pill as the build CTAs, but with a gear — it opens Settings (where the
        // category chips are) rather than triggering a build; nothing to rebuild, only re-enable.
        DarkPillButton(onClick = onOpenSettings, icon = Icons.Filled.Settings) {
            Text("Choose categories", style = MaterialTheme.typography.titleSmall, color = ButtonCream)
        }
    }
}

/**
 * Shown when the favorites filter is on but nothing is starred yet. Mirrors [NoCategoriesState]:
 * same 72dp mark slot + centered layout so switching to/from it doesn't jump. The CTA turns the
 * filter back off (there's nothing to rebuild — the POIs are in memory, just filtered to an empty
 * favorites set), so one tap returns to the full list where the rider can star places.
 */
@Composable
private fun NoFavoritesState(onShowAll: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Same Resupply mark + 72dp slot as the other placeholder faces (not a big star — three
        // stars on one screen read as broken). The favorites cue is the copy and the row/header
        // stars, not a hero star here.
        Image(
            painter = resupplyLogo(),
            contentDescription = null,
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "No favorites yet",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Tap the star on a place to build your shortlist",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        DarkPillButton(onClick = onShowAll, icon = Icons.Filled.Place) {
            Text("Show all places", style = MaterialTheme.typography.titleSmall, color = ButtonCream)
        }
    }
}

/**
 * The no-places body. Two faces, chosen by whether a route is loaded — but both keep the
 * mark in the exact same slot/size so switching between them (and the build animation)
 * never jumps:
 *  - a route is loaded → [RouteReadyState]: the route's name + distance and a single
 *    "Find places" action (which animates the mark in place while building).
 *  - nothing loaded → [NearbyReadyState]: a "find places near you" prompt with a "Find
 *    places nearby" action — a build with no route falls back to POIs around the rider.
 * While a build is running we always show the route-ready face (the mark is mid-animation),
 * regardless of the latest route signal, so the animation isn't yanked away.
 */
@Composable
private fun EmptyState(
    routeState: RouteState,
    buildState: BuildState,
    // Whether a GPS fix is available. With no route, the nearby face waits on this: until a fix
    // lands it shows "Waiting for GPS signal" with the Find button disabled.
    hasFix: Boolean,
    // Live search off → the nearby face shows the invitation instead of "No places nearby".
    paused: Boolean,
    // Live search on → use the nearby (live) face regardless of any loaded route, so a no-fix live
    // session shows "Waiting for GPS signal" rather than the route hero's "Find places".
    liveOn: Boolean,
    // Whether any region data is installed. With no data, the route face disables Find and shows a
    // hint pointing the rider to Settings → Data.
    hasData: Boolean,
    // Render distances in miles/feet instead of km/m (resolved units mode).
    useImperial: Boolean,
    onBuild: () -> Unit,
    onEnableLive: () -> Unit,
    onOpenRegions: () -> Unit,
) {
    // Live search takes the nearby face even with a route loaded: the rider chose live search, so
    // its states (waiting-on-GPS, searching, none-nearby) are the consistent ones — not the route
    // hero's "Find places".
    val loaded = if (liveOn) null else routeState as? RouteState.Loaded
    // Otherwise pick the face by whether a ROUTE is loaded, not by whether a build is running: a
    // nearby build (no route) must stay on the nearby face and morph in place, or the button would
    // vanish and be replaced by the route-oriented "Tracing your route…" copy — an abrupt swap
    // between two different layouts. Each face animates its own mark while building.
    if (loaded != null) {
        RouteReadyState(loaded, buildState, hasData, useImperial, onBuild, onOpenRegions)
    } else {
        NearbyReadyState(buildState, hasFix, paused, onEnableLive)
    }
}

/**
 * Route loaded, nothing built yet: the route's name as the hero, its distance below, and the
 * [FindPlacesButton] dark-pill CTA — same style as the nearby face. While building, the mark
 * animates in place (route traced, waypoints lighting up), the title swaps to the live build
 * phase, the distance line stays put, and the button is hidden. [route] may be null only
 * transiently while a build runs before the signal has settled.
 *
 * [hasData] gates the Find button: with nothing installed the button is disabled and a subdued
 * hint points the rider to Settings → Data rather than letting them kick off a search that
 * returns nothing. After a search that returned no results ([BuildState.Error] after a real
 * attempt) a similar hint suggests the route may be outside an installed region.
 */
@Composable
private fun RouteReadyState(route: RouteState.Loaded?, buildState: BuildState, hasData: Boolean, useImperial: Boolean, onBuild: () -> Unit, onOpenRegions: () -> Unit) {
    val building = buildState is BuildState.Building
    // A route search ran and returned nothing because the corridor is outside an installed region.
    // Only true for that specific error — not for connectivity failures or GPS timeouts.
    val searchedEmpty = !building && (buildState as? BuildState.Error)?.regionMissing == true
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Same slot, same size — only the renderer changes when a build starts, so the
        // static squircle appears to spring to life rather than being replaced.
        if (building) {
            ResupplyLoadingLogo(size = 72.dp)
        } else {
            Image(
                painter = resupplyLogo(),
                contentDescription = null,
                modifier = Modifier.size(72.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            if (building) {
                (buildState as BuildState.Building).phase
            } else {
                route?.name?.takeIf { it.isNotBlank() } ?: "Your route"
            },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        // Distance line stays put while building — only the title above swaps to the phase, so
        // the block barely changes between idle and building (matching the nearby face's calm).
        Text(
            routeSubtitle(route, useImperial),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // Feedback below the subtitle, then the primary action.
        when {
            !hasData && !building -> {
                // No data installed: short label + direct Download button. Skip Find entirely —
                // a search would return nothing.
                Spacer(Modifier.height(12.dp))
                Text(
                    "No region data yet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                DownloadNowButton(onClick = onOpenRegions)
            }
            searchedEmpty -> {
                // Search ran, found nothing — hint that a region may be missing, but keep Find.
                Spacer(Modifier.height(8.dp))
                Text(
                    "Nothing found. Try downloading the region for this route",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                FindPlacesButton(onClick = onBuild)
            }
            // While building the button is hidden, not dimmed: the animated mark + phase title
            // carry the state, and an inert button is just clutter.
            !building -> {
                Spacer(Modifier.height(16.dp))
                FindPlacesButton(onClick = onBuild)
            }
        }
    }
}

/** The route's distance line, with a "· reversed" note when riding it backwards. */
private fun routeSubtitle(route: RouteState.Loaded?, useImperial: Boolean): String {
    val km = route?.distanceMeters?.takeIf { it > 0.0 }?.let { formatKm(it, useImperial) }
    return when {
        km != null && route.reversed -> "$km · reversed"
        km != null -> km
        else -> "Ready to search"
    }
}

/**
 * No route loaded: the live-mode face, which reflects the current state so the rider always knows
 * where they stand:
 *  - no GPS fix yet ([hasFix] false) → a "Waiting for GPS signal" face (the pulsing mark carries
 *    the "working" motion), Find button disabled until a fix lands. No error, no timeout — the
 *    moment the live location flow emits, the button enables and they can search.
 *  - [BuildState.Building] → the mark animates and the title carries the phase; button hidden.
 *  - [paused] (live search off, has fix) → the "find live resupply" invitation; the button resumes.
 *  - otherwise (live, has fix, nothing visible yet) → "Searching nearby…": live is on and the
 *    refresher is working, but the first set hasn't landed (it populates on the next GPS/refresh
 *    tick, a few seconds after engaging). An empty set in live mode is "still searching", NOT a
 *    "nothing here" verdict — the refresher keeps the last non-empty set, so a populated session
 *    won't flip back to empty except transiently. Mirrors the data field's [LiveSearchingField], so
 *    overview and field never disagree. The animated mark carries the motion. (Issue: toggling live
 *    over a route showed a misleading "Nothing within range here" during this initial gap.)
 * All faces keep the mark in the same 72.dp slot so switching between them (and the build
 * animation) never jumps. The CTA (live-off face only) turns live search on and previews the
 * header's "live" chip.
 */
@Composable
private fun NearbyReadyState(buildState: BuildState, hasFix: Boolean, paused: Boolean, onEnableLive: () -> Unit) {
    val building = buildState is BuildState.Building
    // No fix yet while live is ON: we're waiting on GPS. Never shown when live is off ([paused]) —
    // the rider chose not to search, so there's nothing to wait for; they get the invitation instead.
    val waitingForGps = !paused && !hasFix && !building
    // Live, has a fix, not building, but nothing to show yet → the refresher is actively searching
    // and the first set hasn't landed. Treat as "searching", never "nothing found" (see KDoc).
    val searching = hasFix && !paused && !building
    // The mark + copy are centred on their own; the CTA hangs below them rather than joining the
    // centred group, so they sit in the same spot whether or not the CTA shows (an invisible CTA
    // would otherwise pull them up off-centre while waiting for GPS).
    CenteredWithFooter(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        footer = {
            // The CTA: a near-black pill echoing the logo tile, with the pulsing green "live" motif
            // inline so it previews the header chip it lights up. The easy way in for a rider who
            // doesn't know the chip yet. Only meaningful while live is off; once on, the header chip
            // is the control, so the CTA fades out and goes inert.
            val ctaAlpha by animateFloatAsState(if (paused) 1f else 0f, tween(durationMillis = 200), label = "ctaAlpha")
            Box(Modifier.padding(top = 20.dp).alpha(ctaAlpha)) {
                FindLiveResupplyButton(onClick = onEnableLive, enabled = paused)
            }
        },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Same slot/size as the idle mark — only the renderer changes when working (building, waiting
            // on a fix, or searching nearby), so the static squircle springs to life in place.
            if (building || waitingForGps || searching) {
                ResupplyLoadingLogo(size = 72.dp)
            } else {
                Image(
                    painter = resupplyLogo(),
                    contentDescription = null,
                    modifier = Modifier.size(72.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            // Fixed layout: every slot (title, 3-line subtitle, CTA) keeps its size across states and
            // the copy crossfades, so toggling live never re-centres the column — only the words fade
            // and the mark starts/stops animating. The pulsing mark carries the motion.
            // Title: waiting on GPS (live on, no fix), the live build phase, "Searching nearby…" while
            // live but the first set hasn't landed, else live is off.
            Crossfade(
                targetState = when {
                    waitingForGps -> "Waiting for GPS signal…"
                    buildState is BuildState.Building -> buildState.phase
                    searching -> "Searching nearby…"
                    else -> "Resupply around you"
                },
                animationSpec = tween(durationMillis = 200),
                label = "nearbyTitle",
            ) { title ->
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(6.dp))
            // Subtitle, always present: what's happening and that no action is needed (live on), or why
            // the screen is empty and what the CTA does (live off — always route-less here).
            Crossfade(
                targetState = when {
                    waitingForGps -> "Live search starts once we have a GPS signal."
                    building -> ""
                    searching -> "Looking for resupply around you as you ride."
                    else -> "No route loaded. Live search finds places near you as you ride."
                },
                animationSpec = tween(durationMillis = 200),
                label = "nearbySubtitle",
            ) { subtitle ->
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    minLines = 3,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * Centres [content] vertically and places [footer] directly below it, without the footer counting
 * toward the centring. Both shift up together only if the footer would otherwise overflow the bottom.
 * Children are centred horizontally.
 */
@Composable
private fun CenteredWithFooter(
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Layout(
        content = {
            Box { content() }
            Box { footer() }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val main = measurables[0].measure(loose)
        val foot = measurables[1].measure(loose)
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val centredTop = (height - main.height) / 2
        val top = minOf(centredTop, height - main.height - foot.height).coerceAtLeast(0)
        layout(width, height) {
            main.placeRelative((width - main.width) / 2, top)
            foot.placeRelative((width - foot.width) / 2, top + main.height)
        }
    }
}

// The logo tile is a near-black deep teal-green; reusing it ties the CTA to the mark above.
private val ButtonTop = Color(0xFF16221F)
private val ButtonBottom = Color(0xFF0B1412)
private val ButtonCream = Color(0xFFF2EDE3)   // the logo's "R" cream — button label + icon
private val LiveGreen = Color(0xFF66BB6A)      // brighter than OpenGreen so it pops on near-black

/**
 * The shared hero CTA shell for the empty states: a dark, pill-shaped button matching the logo
 * tile, with a subtle top-to-bottom gradient for depth and a cream location pin. Never shown
 * dimmed: callers hide it (or fade it out, keeping its slot) when a tap would do nothing. Callers supply the label via
 * [label] so the wording fits the mode — "Find places" along a route, the live variant nearby.
 */
@Composable
private fun DarkPillButton(
    onClick: () -> Unit,
    // False only while the caller has faded the button out but keeps its slot (never a dimmed state).
    enabled: Boolean = true,
    // The leading glyph — a location pin for the build CTAs, a gear for the "choose categories"
    // action (which opens Settings, not a build).
    icon: ImageVector = Icons.Filled.Place,
    label: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.verticalGradient(listOf(ButtonTop, ButtonBottom)))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 13.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = ButtonCream,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.size(9.dp))
        label()
    }
}

/**
 * The no-route CTA: [DarkPillButton] reading "Find live resupply", where "live" keeps its pulsing
 * green dot + bold-green [PulsingDot] motif, so pressing it visibly continues into the header chip.
 */
@Composable
private fun FindLiveResupplyButton(onClick: () -> Unit, enabled: Boolean = true) {
    DarkPillButton(onClick = onClick, enabled = enabled) {
        Text("Find ", style = MaterialTheme.typography.titleSmall, color = ButtonCream)
        PulsingDot(size = 8.dp, color = LiveGreen)
        Spacer(Modifier.size(5.dp))
        Text(
            "live",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = LiveGreen,
        )
        Text(" resupply", style = MaterialTheme.typography.titleSmall, color = ButtonCream)
    }
}

/** The route CTA: the same dark pill, plain "Find places" — a one-shot search along the route. */
@Composable
private fun FindPlacesButton(onClick: () -> Unit) {
    DarkPillButton(onClick = onClick) {
        Text("Find places", style = MaterialTheme.typography.titleSmall, color = ButtonCream)
    }
}

/** No-data CTA: same dark pill, takes the rider straight to the Regions download screen. */
@Composable
private fun DownloadNowButton(onClick: () -> Unit) {
    DarkPillButton(onClick = onClick, icon = Icons.Filled.Download) {
        Text("Download now", style = MaterialTheme.typography.titleSmall, color = ButtonCream)
    }
}
