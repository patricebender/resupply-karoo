package io.resupply.karoo.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.PinDrop
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import io.resupply.karoo.R
import io.resupply.karoo.data.OpeningHours
import io.resupply.karoo.data.PlacesClient
import io.resupply.karoo.data.Poi
import io.resupply.karoo.data.formatElevation
import io.resupply.karoo.data.formatKm
import kotlinx.coroutines.launch

/**
 * Place detail, laid out as a centered hero (icon + name + type) followed by grouped
 * cards: an at-a-glance card (open/closed + street address + phone), the weekday hours
 * table, a centered website QR, and an on-demand Wikipedia description.
 *
 * The description is loaded via [loadDescription] (routed through the Karoo HTTP bridge,
 * so it works over the paired phone, not just WiFi); everything else is fully offline
 * from the DB tags. Google Places fills in hours on demand when OSM has none.
 */
@Composable
fun PoiDetailScreen(
    poi: Poi,
    hasRoute: Boolean,
    // Estimated arrival time at this POI (distance-ahead + average speed), or null when it's not
    // ahead on a route / no live position. Drives the "open on arrival" ETA callout.
    arrival: java.util.Calendar?,
    // Remaining distance (metres) still to ride to reach this POI, or null when passed / no live
    // position. Drives the "to go" hero stat; distinct from the POI's absolute route mark
    // (poi.distancesAlongRoute). Precomputed in MainActivity (see [aheadMetersFor]).
    aheadMeters: Double?,
    // Total ascent (metres, ≥0) from the rider to this POI along the route. Null when passed / no
    // position / no elevation profile, so the cue is simply omitted. Precomputed in MainActivity
    // (see [ascentForPoi]).
    ascentMeters: Double?,
    // Fallbacks for when there's no live progress (no GPS fix / not started): the POI's absolute
    // route mark (metres along the route) and the climb from the route start. Let the stats card
    // always show a distance + climb anchor; labeled differently so they don't read as "from here".
    alongMeters: Double?,
    ascentFromStartMeters: Double?,
    // Render distances in miles/feet instead of km/m (resolved units mode).
    useImperial: Boolean,
    cachedDescription: String?,
    loadDescription: suspend () -> String?,
    // Google Places fallback for hours when OSM has none. Null when the feature is
    // unavailable (no API key, or category not eligible) → the button is hidden.
    cachedGoogleHours: PlacesClient.Result?,
    loadGoogleHours: (suspend () -> PlacesClient.Result?)?,
    // Favorites are route-mode only: the star is shown only when [canFavorite]. [isFavorite]
    // drives its fill; [onToggleFavorite] persists the change (round-trips to the list/header).
    canFavorite: Boolean,
    isFavorite: Boolean,
    onToggleFavorite: (Boolean) -> Unit,
    // Start navigation to this POI (LaunchPinDrop), the same as tapping its map pin.
    onNavigate: () -> Unit,
    onBack: () -> Unit,
) {
    val style = styleForType(poi.type)
    val context = LocalContext.current
    // Navigating reroutes the ride and backgrounds the app, so gate it behind a confirm.
    var showNavConfirm by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Back arrow gets its own row so the hero below can center cleanly; the favorite star
        // rides at the trailing end of the same row (route mode only), mirroring the overview
        // header so the control reads as the same feature.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppHeaderAction(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back",
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onBack,
            )
            Spacer(Modifier.weight(1f))
            AppHeaderAction(
                icon = Icons.Filled.PinDrop,
                contentDescription = "Navigate to this place",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { showNavConfirm = true },
            )
            if (canFavorite) {
                DetailStarToggle(
                    filled = isFavorite,
                    onClick = { onToggleFavorite(!isFavorite) },
                )
            }
        }

        if (showNavConfirm) {
            val name = poi.name ?: "this place"
            ConfirmDialog(
                icon = Icons.Filled.PinDrop,
                accent = style.color,
                title = "Navigate here?",
                message = if (hasRoute) {
                    "Ride to $name. Your route stays loaded and picks up again once you arrive."
                } else {
                    "Ride to $name."
                },
                confirmLabel = "Navigate",
                onConfirm = {
                    showNavConfirm = false
                    onNavigate()
                },
                onDismiss = { showNavConfirm = false },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Centered hero: colored category disc, name, then the human type label.
            Box(
                modifier = Modifier.size(56.dp).clip(CircleShape).background(style.color),
                contentAlignment = Alignment.Center,
            ) {
                Icon(style.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp * style.iconScale))
            }
            Spacer(Modifier.height(10.dp))
            Text(
                poi.name ?: "Unnamed",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Text(
                labelForPoi(poi),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Hours are resolved once, here, so the status pill and the hours block agree
            // and both reflect a Google lookup once it lands. OSM is primary — but once the
            // rider verifies against Google and Google *has* real hours, that wins (fresher
            // truth). A Google result with no hours never displaces good OSM data.
            val osmHours = remember(poi.tags) {
                poi.tags["opening_hours"]?.let { OpeningHours.Hours.fromOsm(it) }
            }
            var googleHours by remember(poi.id) { mutableStateOf(cachedGoogleHours) }
            val googleHasHours = googleHours?.hours?.hasHours == true
            val hours = if (googleHasHours) googleHours!!.hours else osmHours ?: googleHours?.hours

            // Contact fields are source-agnostic: OSM first, then the Google result once
            // it's fetched — so the page looks the same however the data arrived.
            val osmAddress = remember(poi.tags) { formatAddress(poi.tags) }
            val address = osmAddress ?: googleHours?.address
            val osmPhone = poi.tags["phone"]
            val website = poi.tags["website"] ?: googleHours?.website
            val phone = osmPhone ?: googleHours?.phone

            // Per-card attribution: the Google Maps wordmark rides inside a card only when
            // that card's shown data actually came from Google (Places policy: credit in
            // the same container as the content).
            val contactViaGoogle = (osmAddress == null && googleHours?.address != null) ||
                (osmPhone == null && googleHours?.phone != null)

            // Status pill sits centered on its own line, above the route context pills,
            // so a long "Open 24/7" + "at 12.3 km" + "detour 400 m" never crowds one row.
            val statusPill = remember(hours) { statusPillFor(hours) }
            statusPill?.let {
                Spacer(Modifier.height(10.dp))
                Pill(it.text, themedStatus(it.color), Color.White)
            }
            // "Open on arrival": the ETA at this POI, judged against its hours at that time —
            // green (open), amber (a close call), red (closed), grey (no hours). Shown as a
            // colored pill on its own line, just under the now-relative status, so the rider
            // sees both "open now" and "will it be open when I get there".
            arrival?.let { eta ->
                val etaPill = remember(hours, eta.timeInMillis) { etaPillFor(hours, eta) }
                Spacer(Modifier.height(6.dp))
                Pill(etaPill.text, themedStatus(etaPill.color), Color.White)
            }
            // The "to reach it" stats as a trip-computer readout: distance (hero), climb, detour —
            // icon over bold value over a dim label, side by side in one card. With live progress
            // these are measured FROM THE RIDER ("to go" / "climb"); with no fix or before the ride
            // starts they fall back to absolute, position-independent numbers (the POI's route mark
            // / total climb from the route start) so the card always has its anchors — the LABEL
            // changes to say which it is. Detour is always absolute (no progress needed).
            val stats = buildList {
                // Distance: remaining when we have progress, else the absolute route mark.
                if (aheadMeters != null) {
                    add(RouteStat(Icons.Filled.Place, formatKm(aheadMeters, useImperial), "to go"))
                } else if (hasRoute && alongMeters != null) {
                    add(RouteStat(Icons.Filled.Place, formatRouteMark(alongMeters, useImperial), "on route"))
                }
                // Climb: from-here when we have progress, else total from the route start.
                if (hasRoute && ascentMeters != null) {
                    add(RouteStat(Icons.Filled.Terrain, formatElevation(ascentMeters, useImperial), "climb"))
                } else if (hasRoute && ascentFromStartMeters != null) {
                    add(RouteStat(Icons.Filled.Terrain, formatElevation(ascentFromStartMeters, useImperial), "climb total"))
                }
                if (hasRoute && poi.detourMeters > 0) {
                    add(RouteStat(Icons.AutoMirrored.Filled.AltRoute, formatDistance(poi.detourMeters, useImperial), "detour"))
                }
            }
            if (stats.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                RouteStatsRow(stats)
            }

            Spacer(Modifier.height(16.dp))

            // Drinking water: for water POIs only, an at-a-glance potability card. The
            // subtype/potability come from the pipeline's synthetic tags.
            poi.tags["water_subtype"]?.let { subtype ->
                DrinkingWaterSection(
                    subtype = subtype,
                    potability = poi.tags["drinking_water"] ?: "unknown",
                )
                Spacer(Modifier.height(16.dp))
            }

            // Opening hours: the "opens…"/24-7 line and weekday table, the on-demand
            // Google lookup when OSM has none, or a "verify with Google" action when it does.
            OpeningHoursBlock(
                osmHours = osmHours,
                googleHours = googleHours,
                onGoogleHours = { googleHours = it },
                loadGoogleHours = loadGoogleHours,
                // The shown hours came from Google only when it had real hours (a verify win,
                // or the OSM-less fallback) — not while we're showing OSM with an empty note.
                viaGoogle = googleHasHours,
            )

            // Address + phone.
            if (address != null || phone != null) {
                Spacer(Modifier.height(16.dp))
                SectionLabel("Contact")
                Spacer(Modifier.height(6.dp))
                InfoCard {
                    address?.let { IconTextRow(Icons.Filled.Place, it) }
                    phone?.let {
                        if (address != null) Spacer(Modifier.height(10.dp))
                        IconTextRow(Icons.Filled.Call, it)
                    }
                    if (contactViaGoogle) GoogleMapsCredit()
                }
            }

            // "Open on phone": a scannable QR for the place in Google Maps, with a
            // toggle to the website QR when one exists. Maps is always available (every
            // POI has coordinates), so this block always shows.
            Spacer(Modifier.height(16.dp))
            OpenOnPhoneQr(mapsUrl = mapsUrlFor(poi), website = website, context = context)

            // Description (on-demand, online).
            DescriptionSection(
                hasWikipedia = poi.tags.containsKey("wikipedia") || poi.tags.containsKey("wikidata"),
                osmDescription = poi.tags["description"],
                cachedDescription = cachedDescription,
                loadDescription = loadDescription,
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * The detail view's favorite star: an outlined star that crossfades to filled yellow with a
 * small scale bump, matching the overview's [WaybookScreen] star toggle so favorites read as one
 * control across screens.
 */
@Composable
private fun DetailStarToggle(filled: Boolean, onClick: () -> Unit) {
    val tint by animateColorAsState(
        targetValue = if (filled) FavoriteYellow else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "detailStarTint",
    )
    val scale by animateFloatAsState(
        targetValue = if (filled) 1.15f else 1f,
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "detailStarScale",
    )
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = if (filled) Icons.Filled.Star else Icons.Outlined.StarBorder,
            contentDescription = if (filled) "Remove from favorites" else "Add to favorites",
            tint = tint,
            modifier = Modifier
                .size(26.dp)
                .graphicsLayer(scaleX = scale, scaleY = scale),
        )
    }
}

/**
 * The Drinking water block: a "Drinking water" section label over a card that states
 * potability at a glance — a color-coded pill (green yes / red no / grey unknown) with a
 * matching glyph. Graveyards are a heuristic source (the tap is never mapped), so they're
 * always "unknown" with an honest sub-line. Shown only for water POIs.
 */
@Composable
private fun DrinkingWaterSection(subtype: String, potability: String) {
    data class State(val pill: String, val color: Color, val icon: ImageVector, val note: String?)

    val state = when (potability) {
        "yes" -> State("Drinking water", openGreen, Icons.Filled.WaterDrop, "Safe to refill here.")
        "no" -> State(
            "Not drinking water", closedRed, Icons.Filled.DoNotDisturbOn,
            "Marked as non-potable. Don't drink.",
        )
        else -> State(
            "Potability unknown", seasonalGrey, Icons.AutoMirrored.Filled.HelpOutline,
            if (subtype == "graveyard") {
                "Cemeteries almost always have a tap, but it isn't mapped. Not confirmed."
            } else {
                "Not tagged as potable. Treat before drinking if unsure."
            },
        )
    }

    SectionLabel("Drinking water")
    Spacer(Modifier.height(6.dp))
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                state.icon,
                contentDescription = null,
                tint = state.color,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.size(12.dp))
            Column {
                Pill(state.pill, state.color, Color.White)
                state.note?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The Opening hours block: an "Opening hours" section label over a card holding the
 * details — the weekday table, the "opens …" line for a closed place, a plain line for
 * 24/7 or seasonal, or the on-demand Google lookup. The open/closed headline itself lives
 * in the hero pill row, so this block is detail-only.
 *
 * Three shapes, by what we have:
 *  - **Google has real hours** ([viaGoogle]) — the verify/fallback landed; show Google's
 *    table and credit it. (The parent already prefers this over OSM.)
 *  - **OSM only** — show the OSM table, plus a "Verify with Google" action that can upgrade
 *    it. A verify that comes back empty/failed keeps OSM and notes it; it never downgrades.
 *  - **Neither** — the original fallback: a "Search Internet" button ([GoogleHoursFallback]).
 */
@Composable
private fun OpeningHoursBlock(
    osmHours: OpeningHours.Hours?,
    googleHours: PlacesClient.Result?,
    onGoogleHours: (PlacesClient.Result?) -> Unit,
    loadGoogleHours: (suspend () -> PlacesClient.Result?)?,
    viaGoogle: Boolean,
) {
    // Nothing to show and no way to look it up → skip the block entirely.
    if (osmHours == null && loadGoogleHours == null) return

    SectionLabel("Opening hours")
    Spacer(Modifier.height(6.dp))
    InfoCard {
        when {
            // Google won (verify success, or the OSM-less fallback): show its hours + credit.
            viaGoogle -> {
                HoursDetail(googleHours!!.hours)
                GoogleMapsCredit()
            }
            // OSM has hours: show them, and (when a key is configured) let the rider verify
            // against Google. The verify result is lifted to the parent, which re-renders
            // this block as the Google branch above once Google actually has hours.
            osmHours != null -> {
                HoursDetail(osmHours)
                if (loadGoogleHours != null) {
                    VerifyWithGoogle(
                        alreadyChecked = googleHours != null,
                        loadGoogleHours = loadGoogleHours,
                        onGoogleHours = onGoogleHours,
                    )
                }
            }
            // No OSM, no Google yet: the on-demand search.
            else -> GoogleHoursFallback(loadGoogleHours!!, onGoogleHours)
        }
    }
}

/**
 * The "verify with Google" affordance shown beneath OSM hours: an outlined button that
 * runs the same lookup as [GoogleHoursFallback]. Because the parent prefers a Google
 * result *with hours* over OSM, a successful verify never renders here — the parent
 * re-renders the whole block as the Google branch. So this composable only ever shows:
 *  - the idle button,
 *  - a spinner while checking,
 *  - or, after a verify that resolved no hours / failed, a muted note + retry (OSM stays
 *    above, untouched).
 */
@Composable
private fun VerifyWithGoogle(
    // True when a Google result is already cached for this POI (a prior check, possibly
    // empty) — seeds the "already looked" state so re-opening shows the note, not a fresh button.
    alreadyChecked: Boolean,
    loadGoogleHours: suspend () -> PlacesClient.Result?,
    onGoogleHours: (PlacesClient.Result?) -> Unit,
) {
    var loading by remember { mutableStateOf(false) }
    // Tracks whether a verify attempt has completed this session, so we can show the right
    // "empty"/"failed" note. Seeded from any cached result so re-opening the POI is honest.
    var attempted by remember { mutableStateOf(alreadyChecked) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val verify: () -> Unit = {
        loading = true
        scope.launch {
            val result = loadGoogleHours()
            onGoogleHours(result)
            failed = result == null
            attempted = true
            loading = false
        }
    }

    Spacer(Modifier.height(12.dp))
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(8.dp))
                Text(
                    "Checking Google…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }

        // A completed attempt that didn't upgrade the hours: Google either couldn't find
        // the place (failed) or had no hours of its own (resolved, but empty). Say which —
        // honestly, without touching the OSM table shown above — then offer a retry.
        if (attempted) {
            Text(
                if (failed) "Couldn't find this on Google Maps." else "Google had no hours to confirm this.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
        }
        OutlinedButton(onClick = verify) {
            Icon(
                Icons.Filled.TravelExplore,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(if (attempted) "Check again" else "Verify")
        }
    }
}

/**
 * The Google Maps attribution wordmark, sized per the Places policy (16–19dp) and tinted to
 * the surface for contrast. Rendered inside whichever card shows Google-sourced content.
 */
@Composable
private fun GoogleMapsCredit() {
    Spacer(Modifier.height(10.dp))
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Image(
            painter = painterResource(R.drawable.ic_google_maps_wordmark),
            contentDescription = "Google Maps",
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.height(16.dp),
        )
    }
}

/**
 * The hours detail: weekday table, or the "opens…"/24-7/seasonal line. Source attribution
 * (the Google Maps wordmark) is shown once at the screen level, not here.
 */
@Composable
private fun HoursDetail(hours: OpeningHours.Hours) {
    val today = remember { todayIndex() }
    val status = remember(hours) { hours.status() }

    when {
        hours.is247 -> AlwaysOpenCallout()
        hours.rawFallback != null ->
            Text(hours.rawFallback!!, style = MaterialTheme.typography.bodyMedium)
        // Resolved but no hours on record (e.g. Google had none) → a clean centered
        // "not listed" note, never a false table or a "Closed" claim. Terminal: we've
        // already looked, so no action here.
        hours.unknown || hours.schedule.isEmpty() -> UnknownHoursNote()
        else -> {
            // When closed now, lead with a centered "opens …" callout, then the full week.
            if (status.state == OpeningHours.OpenState.CLOSED) {
                status.opensAtLabel(today)?.let {
                    OpensCallout(it)
                    Spacer(Modifier.height(10.dp))
                }
            }
            HoursTable(schedule = hours.schedule, today = today)
            // We parsed a base week but dropped month-scoped variants — say so, so the
            // table isn't mistaken for the complete year-round picture.
            if (hours.seasonal) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Hours may vary seasonally.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * "Hours not listed" — the honest terminal state when a source resolved the place but
 * carries no usable hours. Centered, muted, no open/closed claim. Reached only after a
 * Google Maps lookup that came back empty, so it says as much.
 */
@Composable
private fun UnknownHoursNote() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Filled.Schedule,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Hours not listed",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            "Place could not be found",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The "opens Mon 08:00" reopen time for a currently-closed place, as a centered soft
 * callout: a clock glyph, a muted "opens" lead-in, and the day/time emphasized. Reads as
 * the one thing a closed rider wants to know, without shouting.
 */
@Composable
private fun OpensCallout(label: String) {
    // Split the leading "opens " so the day+time can be weighted differently.
    val (lead, rest) = label.split(" ", limit = 2).let {
        if (it.size == 2) it[0] to it[1] else "opens" to label
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(closedRed.copy(alpha = 0.10f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Schedule,
            contentDescription = null,
            tint = closedRed,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            "$lead ",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            rest,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * The 24/7 headline: instead of a flat "open every day" line, the rider gets a centered
 * green callout mirroring [OpensCallout] — a big "24/7" set against a soft green panel, a
 * clock glyph, and a supporting line. It's the whole story for an always-open place, so it
 * earns the space; the closed and always-open states now read as a designed pair.
 */
@Composable
private fun AlwaysOpenCallout() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(openGreen.copy(alpha = 0.12f))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.Schedule,
                contentDescription = null,
                tint = openGreen,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                "24/7",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = openGreen,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Open around the clock, every day",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Button → live Google fetch. The result is lifted to the parent via [onGoogleHours] so
 * the status pill updates too; the parent then re-renders this block as [HoursDetail].
 */
@Composable
private fun GoogleHoursFallback(
    loadGoogleHours: suspend () -> PlacesClient.Result?,
    onGoogleHours: (PlacesClient.Result?) -> Unit,
) {
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val fetch: () -> Unit = {
        failed = false
        loading = true
        scope.launch {
            val result = loadGoogleHours()
            onGoogleHours(result)
            failed = result == null
            loading = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            loading -> {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Searching…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Nothing resolved — say so plainly and offer a retry. No source to credit yet.
            failed -> {
                Text(
                    "Place could not be found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = fetch) { Text("Search again") }
            }

            // First view: OSM has no hours; offer a single lookup. The source (Google Maps)
            // is credited once the data lands, not on the button.
            else -> {
                Icon(
                    Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "No opening hours on record",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Button(onClick = fetch) {
                    Icon(
                        Icons.Filled.TravelExplore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.size(8.dp))
                    Text("Search Internet")
                }
            }
        }
    }
}

/** A color-coded status headline for the hero pill row, derived from resolved hours. */
private data class StatusPill(val text: String, val color: Color)

/**
 * The "open on arrival" pill: the ETA clock time plus a verdict against the POI's hours at that
 * time — "ETA 14:35 · open" (green), "· tight" (amber, a close call), "· closed" (red), or a
 * plain "ETA 14:35" (grey) when there are no hours to judge. A ride that arrives on a later day
 * carries the weekday ("ETA Wed 14:35 …") so the clock isn't an ambiguous bare time.
 */
private fun etaPillFor(hours: OpeningHours.Hours?, arrival: java.util.Calendar): StatusPill {
    val clock = io.resupply.karoo.data.formatEtaClockDated(arrival)
    val status = hours?.arrivalStatus(arrival) ?: OpeningHours.ArrivalStatus.UNKNOWN
    return when (status) {
        OpeningHours.ArrivalStatus.OPEN -> StatusPill("ETA $clock · open", OpenGreen)
        OpeningHours.ArrivalStatus.CLOSE_CALL -> StatusPill("ETA $clock · tight", EtaCloseCallAmber)
        OpeningHours.ArrivalStatus.CLOSED -> StatusPill("ETA $clock · closed", ClosedRed)
        OpeningHours.ArrivalStatus.UNKNOWN -> StatusPill("ETA $clock", SeasonalGrey)
    }
}

/** Resolve the open/closed/seasonal/24-7 pill from already-parsed [hours]. */
private fun statusPillFor(hours: OpeningHours.Hours?): StatusPill? {
    if (hours == null) return null
    if (hours.rawFallback != null) return StatusPill("Seasonal", SeasonalGrey)
    if (hours.is247) return StatusPill("Open 24/7", OpenGreen)
    return when (hours.status().state) {
        OpeningHours.OpenState.OPEN -> StatusPill("Open now", OpenGreen)
        OpeningHours.OpenState.CLOSED -> StatusPill("Closed", ClosedRed)
        OpeningHours.OpenState.UNKNOWN -> null
    }
}

/** A weekday × hours table; today's row is emphasized. Closed days show "Closed". */
@Composable
private fun HoursTable(schedule: Map<Int, List<OpeningHours.TimeRange>>, today: Int) {
    Column {
        for (day in 0..6) {
            val ranges = schedule[day].orEmpty()
            val isToday = day == today
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    OpeningHours.DAY_LABELS[day],
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                    color = if (isToday) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                // Each window on its own line, right-aligned: a split day
                // ("08:00–12:00, 13:00–18:00") won't collide with the day label
                // or wrap awkwardly on the narrow screen.
                Column(horizontalAlignment = Alignment.End) {
                    if (ranges.isEmpty()) {
                        Text(
                            "Closed",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        for (r in ranges) {
                            Text(
                                r.format(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A filled, color-coded pill (e.g. the open/closed status headline). */
@Composable
private fun Pill(text: String, background: Color, contentColor: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = contentColor,
        )
    }
}

/** A neutral pill for route context (distance along / detour). */
@Composable
private fun OutlineChip(text: String) =
    Pill(text, MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)

/** One cell of the route-stats readout: an icon, a bold value, a dim label beneath. */
private data class RouteStat(val icon: ImageVector, val value: String, val label: String)

/**
 * The "to reach it" stats as a single trip-computer card: each [RouteStat] a centered
 * icon/value/label column, split by thin vertical dividers. The first stat (distance to go) is the
 * one the rider acts on, so its value is tinted primary; the rest stay neutral. Equal-weight cells
 * so two or three stats share the width evenly and the card reads at a glance.
 */
@Composable
private fun RouteStatsRow(stats: List<RouteStat>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            stats.forEachIndexed { i, stat ->
                RouteStatCell(stat, hero = i == 0, modifier = Modifier.weight(1f))
                if (i < stats.lastIndex) {
                    Box(
                        Modifier
                            .height(32.dp)
                            .width(1.dp)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteStatCell(stat: RouteStat, hero: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            stat.icon,
            contentDescription = null,
            tint = if (hero) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            stat.value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (hero) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            stat.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** The POI's fixed mark on the route, e.g. "km 42" / "mi 26" — its position along the route, not a
 *  remaining distance. Whole units (a route mark doesn't need metre precision). */
private fun formatRouteMark(alongMeters: Double, useImperial: Boolean): String =
    if (useImperial) "mi ${Math.round(alongMeters / METERS_PER_MILE)}"
    else "km ${Math.round(alongMeters / 1000.0)}"

/** A rounded panel grouping related detail rows against a subtle tinted background. */
@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(14.dp)) { content() }
    }
}

/** A leading icon + value row, shared by the address and phone lines. */
@Composable
private fun IconTextRow(icon: ImageVector, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(10.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Assemble a human street address from OSM `addr:*` tags, e.g.
 * "Mannheimer Straße 12, 76133 Karlsruhe". Returns null when there's no street or
 * house number — the row is then hidden (typical for water/toilets).
 */
private fun formatAddress(tags: Map<String, String>): String? {
    val street = tags["addr:street"]
    val houseNumber = tags["addr:housenumber"]
    if (street == null && houseNumber == null) return null

    val line1 = listOfNotNull(street, houseNumber).joinToString(" ")
    val line2 = listOfNotNull(tags["addr:postcode"], tags["addr:city"]).joinToString(" ")
    return listOf(line1, line2).filter { it.isNotBlank() }.joinToString(", ")
}

/**
 * A Google Maps universal URL for the place: the name plus a coordinate anchor, so the pin
 * carries the real POI name. Coordinates-only would pin exactly but label it with a
 * reverse-geocoded address (useless); a name search reads better. Generic names ("Shell")
 * can occasionally surface a few nearby matches — accepted for the readable label.
 *
 * Water and toilet POIs are the exception: their "name" is a generic label ("Fountain",
 * "Water"), so a name search yields a useless list of matches. For those we drop the name
 * and search coordinates only — the pin lands on the exact spot, which is all that's
 * useful there. Unnamed POIs of any type also fall back to bare coordinates.
 *
 * The https form (not a `geo:` URI, which hands off to Apple Maps on iPhone) is a Google
 * Maps universal link: a phone with the app opens it there, one without falls back to
 * Google Maps in the browser.
 */
private fun mapsUrlFor(poi: Poi): String {
    val coords = "${poi.lat},${poi.lng}"
    val genericLabelOnly = poi.type == "REST_STOP" || poi.type == "RESTROOM"
    val query = poi.name?.takeIf { it.isNotBlank() && !genericLabelOnly }
        ?.let { Uri.encode("$it $coords") } ?: coords
    return "https://www.google.com/maps/search/?api=1&query=$query"
}

private enum class PhoneTarget { MAPS, WEBSITE }

/**
 * "Open on phone" block: a scannable QR (far easier than typing a URL off the Karoo),
 * centered in the same card style as the other blocks. Defaults to a Google Maps QR for
 * the place; when the POI has a [website], a compact toggle switches the QR to the site.
 * Tapping the QR still opens the target directly if a browser/Maps is reachable.
 */
@Composable
private fun OpenOnPhoneQr(mapsUrl: String, website: String?, context: android.content.Context) {
    var target by remember(mapsUrl, website) { mutableStateOf(PhoneTarget.MAPS) }
    val onWebsite = target == PhoneTarget.WEBSITE && website != null
    val payload = if (onWebsite) website!! else mapsUrl

    SectionLabel("Open on phone")
    Spacer(Modifier.height(6.dp))
    InfoCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (website != null) {
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = target == PhoneTarget.MAPS,
                        onClick = { target = PhoneTarget.MAPS },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) { Text("Maps") }
                    SegmentedButton(
                        selected = target == PhoneTarget.WEBSITE,
                        onClick = { target = PhoneTarget.WEBSITE },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) { Text("Website") }
                }
                Spacer(Modifier.height(10.dp))
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .padding(10.dp),
            ) {
                Image(
                    painter = rememberQrCodePainter(payload),
                    contentDescription = "QR code for $payload",
                    // Tapping opens the target on the Karoo only for the website — the maps
                    // query URL has no handler here, so leave that QR scan-only.
                    modifier = Modifier
                        .size(140.dp)
                        .then(
                            if (onWebsite) {
                                Modifier.clickable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(payload))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }
                            } else {
                                Modifier
                            },
                        ),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (target == PhoneTarget.WEBSITE) payload else "Scan to open in Google Maps",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DescriptionSection(
    hasWikipedia: Boolean,
    osmDescription: String?,
    cachedDescription: String?,
    loadDescription: suspend () -> String?,
) {
    // Prefer a fetched/cached Wikipedia extract; fall back to the OSM description tag.
    var fetched by remember { mutableStateOf(cachedDescription) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(hasWikipedia, cachedDescription) {
        if (hasWikipedia && fetched == null) {
            loading = true
            fetched = loadDescription()
            loading = false
        }
    }

    val text = fetched ?: osmDescription
    when {
        text != null -> {
            Spacer(Modifier.height(16.dp))
            Column(modifier = Modifier.fillMaxWidth()) {
                SectionLabel("About")
                Spacer(Modifier.height(4.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
        loading -> {
            Spacer(Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Loading description…", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
