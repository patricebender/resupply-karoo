package io.resupply.karoo.data

import io.resupply.karoo.data.OpeningHours.ArrivalStatus
import io.resupply.karoo.data.OpeningHours.OpenState
import io.resupply.karoo.data.OpeningHours.TimeRange
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The OSM `opening_hours` parser and the schedule-derived cues (live status, arrival edge label).
 * [EtaArrivalTest] already covers arrival-status classification against a Monday clock; this focuses
 * on the parse subset, 24/7, wrap-past-midnight, seasonal handling, and the "opens/closes" edge
 * labels — including the previous-day-wrap boundary the edge/status share.
 */
class OpeningHoursTest {

    private fun osm(spec: String) = OpeningHours.Hours.fromOsm(spec)

    // 2024-01-01 was a Monday — a fixed clock so day-of-week + minute are deterministic.
    private fun at(dow: Int, hour: Int, minute: Int): Calendar =
        Calendar.getInstance().apply {
            // dow: 0=Mon..6=Sun → 2024-01-01 is Monday, so date = 1 + dow.
            set(2024, Calendar.JANUARY, 1 + dow, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }

    private fun mon(h: Int, m: Int) = at(0, h, m)

    // --- parsing: the common subset ---------------------------------------------

    @Test
    fun `simple weekday range parses and is open mid-day`() {
        val h = osm("Mo-Fr 08:00-18:00")
        assertEquals(OpenState.OPEN, h.status(mon(12, 0)).state)
        assertTrue(h.hasHours)
    }

    @Test
    fun `split ranges over lunch close the gap`() {
        // 08:00-12:00, 13:00-18:00 — shut at 12:30.
        val h = osm("Mo-Fr 08:00-12:00,13:00-18:00")
        assertEquals(OpenState.OPEN, h.status(mon(11, 0)).state)
        assertEquals(OpenState.CLOSED, h.status(mon(12, 30)).state)
        assertEquals(OpenState.OPEN, h.status(mon(13, 30)).state)
    }

    @Test
    fun `multi-rule spec with Saturday keeps both rules`() {
        val h = osm("Mo-Fr 08:00-18:00; Sa 09:00-13:00")
        assertEquals(OpenState.OPEN, h.status(mon(17, 0)).state)      // Mon inside
        assertEquals(OpenState.OPEN, h.status(at(5, 10, 0)).state)    // Sat 10:00 inside
        assertEquals(OpenState.CLOSED, h.status(at(5, 14, 0)).state)  // Sat 14:00 shut
        assertEquals(OpenState.CLOSED, h.status(at(6, 10, 0)).state)  // Sun closed
    }

    @Test
    fun `comma-joined days share one range`() {
        val h = osm("Mo,We,Fr 10:00-16:00")
        assertEquals(OpenState.OPEN, h.status(mon(12, 0)).state)      // Mon
        assertEquals(OpenState.CLOSED, h.status(at(1, 12, 0)).state)  // Tue not listed
        assertEquals(OpenState.OPEN, h.status(at(2, 12, 0)).state)    // Wed
    }

    @Test
    fun `24-7 is always open and carries no seasonal flag`() {
        val h = osm("24/7")
        assertEquals(OpenState.OPEN, h.status(mon(3, 0)).state)
        assertTrue(h.hasHours)
        assertFalse(h.seasonal)
    }

    @Test
    fun `holiday tokens alongside real days do not sink the spec`() {
        // "Su,PH off" used to drop the whole spec; now the real weekday rule survives.
        val h = osm("Mo-Sa 08:00-18:00; Su,PH off")
        assertEquals(OpenState.OPEN, h.status(mon(12, 0)).state)
        assertEquals(OpenState.CLOSED, h.status(at(6, 12, 0)).state) // Sunday
    }

    @Test
    fun `open-ended plus suffix inside a range is a plain close time`() {
        // The "+" is tolerated only as the end of a proper start-end range: "08:00-17:00+" closes
        // at 17:00. (A bare "17:00+" with no end has no range to parse → raw fallback, below.)
        val h = osm("Mo-Fr 08:00-17:00+")
        assertEquals(OpenState.OPEN, h.status(mon(12, 0)).state)
        assertEquals(OpenState.CLOSED, h.status(mon(18, 0)).state)
    }

    @Test
    fun `bare open-ended time with no range is an unparseable fallback`() {
        // "17:00+" has no closing time, so there's no range to structure → UNKNOWN, never a guess.
        val h = osm("Mo-Fr 17:00+")
        assertEquals(OpenState.UNKNOWN, h.status(mon(18, 0)).state)
        assertFalse(h.hasHours)
    }

    @Test
    fun `unparseable spec degrades to a raw fallback with no firm claim`() {
        val h = osm("by appointment")
        assertEquals(OpenState.UNKNOWN, h.status(mon(12, 0)).state)
        assertFalse(h.hasHours)
        assertEquals("by appointment", h.rawFallback)
    }

    // --- seasonal (month-scoped) handling ---------------------------------------

    @Test
    fun `base week plus a seasonal variant keeps the base week and flags seasonal`() {
        // A plain base week exists, so the "May-Sep" variant is dropped but seasonal is flagged.
        val h = osm("Mo-Fr 09:00-17:00; May-Sep Mo-Fr 08:00-20:00")
        assertTrue(h.seasonal)
        assertTrue(h.hasHours)
        assertEquals(OpenState.OPEN, h.status(mon(16, 0)).state) // base week governs
    }

    // --- status: next-open label + wrap past midnight ---------------------------

    @Test
    fun `closed status reports the next opening, same day`() {
        val h = osm("Mo-Fr 08:00-18:00")
        val s = h.status(mon(6, 0)) // before open
        assertEquals(OpenState.CLOSED, s.state)
        assertEquals("opens 08:00", s.opensAtLabel(todayIndex = 0))
    }

    @Test
    fun `range wrapping past midnight is open after midnight`() {
        // Bar open Fri 20:00 to Sat 02:00 (wraps). 01:00 Saturday is still open.
        val h = osm("Fr 20:00-02:00")
        assertEquals(OpenState.OPEN, h.status(at(4, 23, 0)).state)   // Fri 23:00 inside
        assertEquals(OpenState.OPEN, h.status(at(5, 1, 0)).state)    // Sat 01:00 still inside (wrap)
        assertEquals(OpenState.CLOSED, h.status(at(5, 3, 0)).state)  // Sat 03:00 shut
    }

    // --- arrival edge label -----------------------------------------------------

    @Test
    fun `arriving comfortably open has no edge label`() {
        val h = osm("Mo-Fr 08:00-18:00")
        assertNull(h.arrivalEdgeLabel(mon(12, 0)))
    }

    @Test
    fun `arriving open but closing soon names the close`() {
        val h = osm("Mo-Fr 08:00-18:00")
        assertEquals("closes 18:00", h.arrivalEdgeLabel(mon(17, 45)))
    }

    @Test
    fun `arriving shut names the next same-day opening`() {
        val h = osm("Mo-Fr 08:00-18:00")
        assertEquals("opens 08:00", h.arrivalEdgeLabel(mon(6, 0)))
    }

    @Test
    fun `arriving shut after close names the following day with weekday`() {
        // Friday 19:00: shut, next opening is Monday 08:00 (Sat/Sun closed) → weekday implies "opens".
        val h = osm("Mo-Fr 08:00-18:00")
        assertEquals("Mon 08:00", h.arrivalEdgeLabel(at(4, 19, 0)))
    }

    @Test
    fun `arriving between split ranges names the afternoon reopen`() {
        val h = osm("Mo-Fr 08:00-12:00,13:00-18:00")
        assertEquals("opens 13:00", h.arrivalEdgeLabel(mon(12, 30)))
    }

    @Test
    fun `no edge label for 24-7 or unparseable hours`() {
        assertNull(osm("24/7").arrivalEdgeLabel(mon(12, 0)))
        assertNull(osm("by appointment").arrivalEdgeLabel(mon(12, 0)))
    }

    // --- previous-day wrap must NOT leak into a later-same-day minute -----------
    //
    // Regression guard for the wrap-around false positive: a prior day's "22:00-02:00" range only
    // covers the NEXT day's post-midnight tail (00:00-02:00), never that day's own late evening.

    @Test
    fun `prior-day wrap does not report open on a shut evening`() {
        // Open only Monday 22:00-02:00 (wraps into Tuesday). Tuesday is otherwise closed.
        val h = osm("Mo 22:00-02:00")
        // Tue 01:00 → inside Monday's wrapped tail → OPEN.
        assertEquals(ArrivalStatus.OPEN, h.arrivalStatus(at(1, 1, 0)))
        // Tue 23:00 → must be CLOSED: Monday's 22:00 start must not match a Tuesday evening minute.
        assertEquals(ArrivalStatus.CLOSED, h.arrivalStatus(at(1, 23, 0)))
        // And the edge must name the next genuine opening (next Monday), not a spurious "closes".
        assertEquals("Mon 22:00", h.arrivalEdgeLabel(at(1, 23, 0)))
    }

    @Test
    fun `same-day wrap is open in its own late evening`() {
        // A range that wraps on the SAME day (daily 22:00-02:00) is open at 23:00 that day.
        val schedule = (0..6).associateWith { listOf(TimeRange(22 * 60, 2 * 60)) }
        val h = OpeningHours.Hours.fromSchedule(schedule)
        assertEquals(ArrivalStatus.OPEN, h.arrivalStatus(mon(23, 0)))
        assertEquals(ArrivalStatus.OPEN, h.arrivalStatus(at(1, 1, 0))) // next-day tail too
    }

    // --- fromSchedule (Google-sourced) ------------------------------------------

    @Test
    fun `empty schedule reads as unknown, never closed`() {
        val h = OpeningHours.Hours.fromSchedule(emptyMap())
        assertEquals(OpenState.UNKNOWN, h.status(mon(12, 0)).state)
        assertFalse(h.hasHours)
    }

    @Test
    fun `full-week midnight-to-midnight schedule collapses to 24-7`() {
        val schedule = (0..6).associateWith { listOf(TimeRange(0, 24 * 60)) }
        val h = OpeningHours.Hours.fromSchedule(schedule)
        assertTrue(h.is247)
        assertEquals(OpenState.OPEN, h.status(mon(3, 0)).state)
    }

    @Test
    fun `nowEdgeLabel names the close time while open`() {
        assertEquals("closes 18:00", osm("Mo-Fr 08:00-18:00").nowEdgeLabel(mon(12, 0)))
    }

    @Test
    fun `nowEdgeLabel names the next opening while closed`() {
        val h = osm("Mo-Fr 08:00-18:00")
        assertEquals("opens 08:00", h.nowEdgeLabel(mon(6, 0)))
        // Friday evening → next opening is Monday.
        assertEquals("Mon 08:00", h.nowEdgeLabel(at(4, 19, 0)))
    }

    @Test
    fun `nowEdgeLabel is null without an edge to name`() {
        assertNull(osm("24/7").nowEdgeLabel(mon(12, 0)))
        assertNull(osm("by appointment").nowEdgeLabel(mon(12, 0)))
    }
}
