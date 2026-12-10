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

    @Test
    fun trackFilterRejectsAccuracyOver25AndNullIsland() {
        assertFalse(
            GpsFixFilter.shouldRecordTrackPoint(
                lat = 0.0,
                lon = 0.0,
                accuracyMeters = 4f,
                hasSpeed = true,
                speedMps = 1.2f,
                minDistanceMeters = 4f,
                lastRecordedLat = null,
                lastRecordedLon = null,
            ),
        )
        assertFalse(
            GpsFixFilter.shouldRecordTrackPoint(
                lat = 22.3652,
                lon = -97.9210,
                accuracyMeters = 25.1f,
                hasSpeed = true,
                speedMps = 1.2f,
                minDistanceMeters = 4f,
                lastRecordedLat = null,
                lastRecordedLon = null,
            ),
        )
        assertTrue(
            GpsFixFilter.shouldRecordTrackPoint(
                lat = 22.3652,
                lon = -97.9210,
                accuracyMeters = 25.0f,
                hasSpeed = true,
                speedMps = 1.2f,
                minDistanceMeters = 4f,
                lastRecordedLat = null,
                lastRecordedLon = null,
            ),
        )
    }

    @Test
    fun stationaryKinematicFilterEnforcesLargerThresholdThanMoving() {
        val baseLat = 22.36520
        val baseLon = -97.92100
        // ~6.5 m hacia el norte (suficiente para movimiento normal, insuficiente si detenido < 0.4 m/s)
        val displacedLat = baseLat + (6.5 / 111_320.0)

        assertFalse(
            GpsFixFilter.shouldRecordTrackPoint(
                lat = displacedLat,
                lon = baseLon,
                accuracyMeters = 5f,
                hasSpeed = true,
                speedMps = 0.25f, // detenido < 0.4 m/s -> exige max(4*2.5=10, 5*1.2=6) = 10 m
                minDistanceMeters = 4f,
                lastRecordedLat = baseLat,
                lastRecordedLon = baseLon,
            ),
        )

        assertTrue(
            GpsFixFilter.shouldRecordTrackPoint(
                lat = displacedLat,
                lon = baseLon,
                accuracyMeters = 5f,
                hasSpeed = true,
                speedMps = 1.1f, // caminando -> exige max(4, 5*0.85=4.25) = 4.25 m
                minDistanceMeters = 4f,
                lastRecordedLat = baseLat,
                lastRecordedLon = baseLon,
            ),
        )

        // En movimiento con precisión regular (18 m), exige max(4, 18*0.85=15.3) = 15.3 m
        assertFalse(
            GpsFixFilter.shouldRecordTrackPoint(
                lat = displacedLat,
                lon = baseLon,
                accuracyMeters = 18f,
                hasSpeed = true,
                speedMps = 1.1f,
                minDistanceMeters = 4f,
                lastRecordedLat = baseLat,
                lastRecordedLon = baseLon,
            ),
        )
    }
}
