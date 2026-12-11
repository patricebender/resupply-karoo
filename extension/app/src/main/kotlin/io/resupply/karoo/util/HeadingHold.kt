package io.resupply.karoo.util

/**
 * Smooths the Karoo's heading, which goes null whenever it can't derive one from motion (stopped,
 * weak fix). A stopped bike still points the way it last rode, so the last heading is held while
 * the rider stays put — exactly when they're likely browsing the nearby list. It's dropped only
 * once they've moved more than [maxDriftMeters] from where it was last reported without a fresh
 * one, since by then it may no longer describe where the bike points.
 */
class HeadingHold(private val maxDriftMeters: Double = 30.0) {
    private var heading: Double? = null
    private var anchor: LatLng? = null

    /** Feed one location event; returns the heading to show (null = none known). */
    fun update(at: LatLng, reported: Double?): Double? {
        if (reported != null) {
            heading = reported
            anchor = at
        } else if (anchor?.let { haversine(it, at) > maxDriftMeters } == true) {
            heading = null
            anchor = null
        }
        return heading
    }
}
