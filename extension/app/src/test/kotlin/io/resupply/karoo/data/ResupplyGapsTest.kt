package io.resupply.karoo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResupplyGapsTest {

    // "FOOD" → RESTAURANTS, "CONVENIENCE_STORE" → SUPERMARKETS, "REST_STOP" → WATER (see Category).
    private fun poi(
        id: String,
        type: String,
        along: List<Double>,
        tags: Map<String, String> = mapOf("drinking_water" to "yes"),
    ) = Poi(id = id, lat = 0.0, lng = 0.0, type = type, distancesAlongRoute = along, tags = tags)

    private val food = setOf(Category.RESTAURANTS)
    private val water = setOf(Category.WATER)

    // Most tests care about the gap SPANS, not which POI bounds each; compare (start, end) pairs so
    // attaching startPoi/endPoi doesn't churn every assertion. The bounds have their own test.
    private fun List<ResupplyGap>.spans() = map { it.startMeters to it.endMeters }

    @Test
    fun `no POIs at all — no gaps (no data, not one route-long gap)`() {
        // An empty built set means we have no data for this route (e.g. the region isn't installed),
        // not a confirmed dry route — so no warning, no danger indicator.
        val gaps = resupplyGaps(emptyList(), 120_000.0, food, thresholdMeters = 50_000.0)
        assertTrue(gaps.isEmpty())
    }

    @Test
    fun `POIs present but none are resupply — whole route is one gap`() {
        // Data exists (a hotel was found), but nothing refills water/food → a genuine route-long
        // resupply gap that should still warn. Distinguishes "no data" from "no resupply".
        val gaps = resupplyGaps(
            listOf(poi("h", "LODGING", listOf(60_000.0))),
            120_000.0, food, thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(ResupplyGap(0.0, 120_000.0)), gaps)
    }

    @Test
    fun `gap before the first POI is measured — start is not resupply`() {
        // First food at 60 km on a 100 km route → a 60 km gap from the start line.
        val gaps = resupplyGaps(
            listOf(poi("a", "FOOD", listOf(60_000.0))),
            100_000.0, food, thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(0.0 to 60_000.0), gaps.spans())
    }

    @Test
    fun `gap after the last POI is measured — finish is not resupply`() {
        // Last food at 30 km on a 100 km route → a 70 km gap to the finish.
        val gaps = resupplyGaps(
            listOf(poi("a", "FOOD", listOf(30_000.0))),
            100_000.0, food, thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(30_000.0 to 100_000.0), gaps.spans())
    }

    @Test
    fun `a stop below threshold does not split the gap`() {
        // One food at the midpoint of a 100 km route splits it into two 50 km halves; at a 60 km
        // threshold neither half qualifies, so there are no gaps.
        val gaps = resupplyGaps(
            listOf(poi("a", "FOOD", listOf(50_000.0))),
            100_000.0, food, thresholdMeters = 60_000.0,
        )
        assertTrue(gaps.isEmpty())
    }

    @Test
    fun `threshold is inclusive`() {
        // A stop at exactly 50 km on a 100 km route → two spans of exactly 50 km; at a 50 km
        // threshold BOTH qualify (>=).
        val gaps = resupplyGaps(
            listOf(poi("a", "FOOD", listOf(50_000.0))),
            100_000.0, food, thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(0.0 to 50_000.0, 50_000.0 to 100_000.0), gaps.spans())
    }

    @Test
    fun `both crossings of a POI register as stops`() {
        // Out-and-back: one shop touched at 20 km and 180 km on a 200 km route. Both crossings must
        // register: the 0→20 and 180→200 ends are below a 50 km threshold, but the 20→180 middle
        // (160 km, no stop between) is itself a gap. The point of flattening is that the SECOND
        // crossing at 180 caps the gap there instead of letting it run to the finish.
        val gaps = resupplyGaps(
            listOf(poi("shop", "CONVENIENCE_STORE", listOf(20_000.0, 180_000.0))),
            200_000.0, setOf(Category.SUPERMARKETS), thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(20_000.0 to 180_000.0), gaps.spans())
    }

    @Test
    fun `a second crossing can cap a gap short of the finish`() {
        // A shop near the start (10 km) and again near the end (95 km) of a 100 km route: the only
        // gap is the 10→95 middle; the 95→100 tail (5 km) is NOT a gap because the second crossing
        // broke it — without flattening both crossings the tail-to-finish would be mis-measured.
        val gaps = resupplyGaps(
            listOf(poi("shop", "CONVENIENCE_STORE", listOf(10_000.0, 95_000.0))),
            100_000.0, setOf(Category.SUPERMARKETS), thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(10_000.0 to 95_000.0), gaps.spans())
    }

    @Test
    fun `only resupply categories break gaps — a hotel does not`() {
        // A hotel sits mid-route but can't refill water/food, so the 100 km route stays one gap.
        val pois = listOf(poi("h", "LODGING", listOf(50_000.0)))
        val gaps = resupplyGaps(
            pois, 100_000.0, setOf(Category.HOTELS, Category.RESTAURANTS), thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(ResupplyGap(0.0, 100_000.0)), gaps)
    }

    @Test
    fun `effective set is the intersection — food POI ignored when food not enabled`() {
        // A restaurant exists mid-route, but the rider only enabled water → it can't break the gap.
        val pois = listOf(poi("r", "FOOD", listOf(50_000.0)))
        val gaps = resupplyGaps(pois, 100_000.0, water, thresholdMeters = 50_000.0)
        assertEquals(listOf(ResupplyGap(0.0, 100_000.0)), gaps)
    }

    @Test
    fun `no resupply category enabled — detection off, no gaps`() {
        // Bike + hotels only: the intersection with RESUPPLY_CATEGORIES is empty → no warning, not
        // "the whole route is a gap".
        val pois = listOf(poi("r", "FOOD", listOf(50_000.0)))
        val gaps = resupplyGaps(
            pois, 100_000.0, setOf(Category.BIKE, Category.HOTELS), thresholdMeters = 50_000.0,
        )
        assertTrue(gaps.isEmpty())
    }

    @Test
    fun `safe-water filter — an unsafe source does not break a water gap`() {
        // An unnamed fountain of unknown potability (no safe tag) can't be trusted to refill, so
        // with safeWaterOnly it doesn't split the gap.
        val fountain = poi("f", "REST_STOP", listOf(50_000.0), tags = emptyMap())
        val gaps = resupplyGaps(
            listOf(fountain), 100_000.0, water, thresholdMeters = 50_000.0, safeWaterOnly = true,
        )
        assertEquals(listOf(ResupplyGap(0.0, 100_000.0)), gaps)

        // The same fountain DOES break the gap once safe-water is off: the stop at 50 km splits the
        // route into two 50 km halves, both at the (inclusive) 50 km threshold.
        val lenient = resupplyGaps(
            listOf(fountain), 100_000.0, water, thresholdMeters = 50_000.0, safeWaterOnly = false,
        )
        assertEquals(listOf(0.0 to 50_000.0, 50_000.0 to 100_000.0), lenient.spans())
    }

    @Test
    fun `favorites-only — only starred POIs break gaps`() {
        val starred = poi("star", "FOOD", listOf(30_000.0))
        val plain = poi("plain", "FOOD", listOf(70_000.0))
        val gaps = resupplyGaps(
            listOf(starred, plain), 100_000.0, food, thresholdMeters = 50_000.0,
            favoritePoiIds = setOf("star"), favoritesOnly = true,
        )
        // Only the starred stop at 30 km counts → the 30→100 (70 km) stretch is a gap.
        assertEquals(listOf(30_000.0 to 100_000.0), gaps.spans())
    }

    @Test
    fun `no route — no gaps`() {
        assertTrue(resupplyGaps(emptyList(), 0.0, food, thresholdMeters = 50_000.0).isEmpty())
    }

    @Test
    fun `crossings outside the route bounds are ignored`() {
        // A stray along-route value past the route end mustn't register as a stop.
        val gaps = resupplyGaps(
            listOf(poi("a", "FOOD", listOf(150_000.0))),
            100_000.0, food, thresholdMeters = 50_000.0,
        )
        assertEquals(listOf(ResupplyGap(0.0, 100_000.0)), gaps)
    }

    @Test
    fun `gap carries its bounding POIs — null at the route ends`() {
        // Two shops at 20 km and 80 km on a 100 km route; threshold 50 km. The middle (20→80, 60 km)
        // is a gap bounded by both shops; the ends (0→20, 80→100) are below threshold. The one gap's
        // startPoi/endPoi name the shops you stock at before / find after.
        val before = poi("before", "CONVENIENCE_STORE", listOf(20_000.0))
        val after = poi("after", "CONVENIENCE_STORE", listOf(80_000.0))
        val gaps = resupplyGaps(
            listOf(before, after), 100_000.0, setOf(Category.SUPERMARKETS), thresholdMeters = 50_000.0,
        )
        assertEquals(1, gaps.size)
        assertEquals("before", gaps[0].startPoi?.id)
        assertEquals("after", gaps[0].endPoi?.id)

        // A gap that runs to the finish has a null endPoi (the finish is not a resupply point).
        val toFinish = resupplyGaps(
            listOf(before), 100_000.0, setOf(Category.SUPERMARKETS), thresholdMeters = 50_000.0,
        )
        assertEquals("before", toFinish[0].startPoi?.id)
        assertNull(toFinish[0].endPoi)
    }

    @Test
    fun `longestGap picks the biggest span`() {
        val gaps = listOf(ResupplyGap(0.0, 20_000.0), ResupplyGap(40_000.0, 110_000.0))
        assertEquals(ResupplyGap(40_000.0, 110_000.0), longestGap(gaps))
        assertNull(longestGap(emptyList()))
    }
}
