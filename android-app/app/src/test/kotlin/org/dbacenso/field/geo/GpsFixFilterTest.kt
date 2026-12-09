package org.dbacenso.field.geo

import org.dbacenso.field.domain.geo.GpsFixFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsFixFilterTest {

    @Test
    fun rejectsNullIslandAndInvalidCoordinates() {
        val nullIsland = GpsFixFilter.evaluate(
            lat = 0.0,
            lon = 0.0,
            accuracyMeters = 5f,
            timestampMs = 1_000_000L,
            previous = null,
        )
        assertFalse(nullIsland.accepted)
        assertEquals("NULL_ISLAND", nullIsland.reason)

        val nanFix = GpsFixFilter.evaluate(
            lat = Double.NaN,
            lon = -97.93,
            accuracyMeters = 5f,
            timestampMs = 1_000_000L,
            previous = null,
        )
        assertFalse(nanFix.accepted)
        assertEquals("INVALID_COORDS", nanFix.reason)
    }

    @Test
    fun rejectsPoorAccuracyGreaterThan150Meters() {
        val decision = GpsFixFilter.evaluate(
            lat = 22.3958,
            lon = -97.9369,
            accuracyMeters = 240f,
            timestampMs = 1_000_000L,
            previous = null,
        )
        assertFalse(decision.accepted)
        assertEquals("POOR_ACCURACY", decision.reason)
    }

    @Test
    fun rejectsTeleportationSpikesAndAcceptsWalkingInAltamira() {
        val prev = GpsFixFilter.AcceptedFix(lat = 22.3958, lon = -97.9369, timestampMs = 1_000_000L)

        // ~3 km in 2 seconds -> impossible walking speed
        val spike = GpsFixFilter.evaluate(
            lat = 22.4230,
            lon = -97.9369,
            accuracyMeters = 6f,
            timestampMs = 1_002_000L,
            previous = prev,
        )
        assertFalse(spike.accepted)
        assertEquals("TELEPORTATION_SPIKE", spike.reason)

        // ~11 m in 5 seconds -> normal walk in Altamira
        val walk = GpsFixFilter.evaluate(
            lat = 22.3959,
            lon = -97.9369,
            accuracyMeters = 5f,
            timestampMs = 1_005_000L,
            previous = prev,
        )
        assertTrue(walk.accepted)
        assertFalse(walk.forceNewSegment)
    }
}
