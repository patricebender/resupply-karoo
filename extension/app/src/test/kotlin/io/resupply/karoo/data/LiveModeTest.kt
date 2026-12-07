package io.resupply.karoo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveModeTest {

    @Test
    fun `route-less follows the persisted preference, ignoring the force override`() {
        // Route-less: the force override is irrelevant; the rider's sticky preference decides.
        assertTrue(effectiveLive(routeLoaded = false, forceLiveOverRoute = false, liveSearchEnabled = true))
        assertTrue(effectiveLive(routeLoaded = false, forceLiveOverRoute = true, liveSearchEnabled = true))
        assertFalse(effectiveLive(routeLoaded = false, forceLiveOverRoute = false, liveSearchEnabled = false))
        assertFalse(effectiveLive(routeLoaded = false, forceLiveOverRoute = true, liveSearchEnabled = false))
    }

    @Test
    fun `a loaded route takes precedence - route mode even with the preference on`() {
        // The bug being fixed: live ON + a route loaded must NOT keep live over the route.
        assertFalse(effectiveLive(routeLoaded = true, forceLiveOverRoute = false, liveSearchEnabled = true))
        assertFalse(effectiveLive(routeLoaded = true, forceLiveOverRoute = false, liveSearchEnabled = false))
    }

    @Test
    fun `forcing live over a loaded route wins regardless of the persisted preference`() {
        assertTrue(effectiveLive(routeLoaded = true, forceLiveOverRoute = true, liveSearchEnabled = true))
        assertTrue(effectiveLive(routeLoaded = true, forceLiveOverRoute = true, liveSearchEnabled = false))
    }
}
