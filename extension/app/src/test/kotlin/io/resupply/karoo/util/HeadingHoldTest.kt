package io.resupply.karoo.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadingHoldTest {
    private val origin = LatLng(48.0, 11.0)
    // ~11 m and ~55 m north of origin.
    private val near = LatLng(48.0001, 11.0)
    private val far = LatLng(48.0005, 11.0)

    @Test fun `no heading until one is reported`() {
        assertNull(HeadingHold().update(origin, null))
    }

    @Test fun `holds the last heading through gaps while stationary`() {
        val hold = HeadingHold()
        assertEquals(90.0, hold.update(origin, 90.0)!!, 0.0)
        assertEquals(90.0, hold.update(origin, null)!!, 0.0)
        assertEquals(90.0, hold.update(near, null)!!, 0.0)
    }

    @Test fun `drops the heading once moved past the drift limit without a fresh one`() {
        val hold = HeadingHold()
        hold.update(origin, 90.0)
        assertNull(hold.update(far, null))
        assertNull(hold.update(origin, null))
    }

    @Test fun `a fresh heading replaces the held one and re-anchors`() {
        val hold = HeadingHold()
        hold.update(origin, 90.0)
        assertEquals(180.0, hold.update(far, 180.0)!!, 0.0)
        assertEquals(180.0, hold.update(far, null)!!, 0.0)
    }
}
