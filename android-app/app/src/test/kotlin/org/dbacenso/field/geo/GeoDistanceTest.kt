package org.dbacenso.field.geo

import org.dbacenso.field.domain.geo.GeoDistance
import org.dbacenso.field.domain.model.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class GeoDistanceTest {

    @Test
    fun haversineMeasuresKnownDegreeLatOffsetInAltamira() {
        val meters = GeoDistance.haversineMeters(
            lat1 = 22.3950,
            lon1 = -97.9370,
            lat2 = 22.3960,
            lon2 = -97.9370,
        )
        assertEquals(111.2, meters, 2.0)
    }

    @Test
    fun computeTrackDistanceSkipsJumpsWhenIsNewSegmentIsTrue() {
        val stepMeters = GeoDistance.haversineMeters(22.3950, -97.9370, 22.3960, -97.9370)
        val points = listOf(
            TrackPoint(
                sessionId = "s1",
                seqNum = 0,
                lat = 22.3950,
                lon = -97.9370,
                altitudeMeters = null,
                accuracyMeters = 5f,
                speedMps = null,
                onRoute = true,
                isNewSegment = true,
                recordedAtIso = "2026-12-08T10:00:00Z",
            ),
            TrackPoint(
                sessionId = "s1",
                seqNum = 1,
                lat = 22.3960,
                lon = -97.9370,
                altitudeMeters = null,
                accuracyMeters = 5f,
                speedMps = null,
                onRoute = true,
                isNewSegment = false,
                recordedAtIso = "2026-12-08T10:00:03Z",
            ),
            // Salto tras pausa/reinicio marcado con isNewSegment = true: no debe sumarse
            TrackPoint(
                sessionId = "s1",
                seqNum = 2,
                lat = 22.4100,
                lon = -97.9500,
                altitudeMeters = null,
                accuracyMeters = 5f,
                speedMps = null,
                onRoute = true,
                isNewSegment = true,
                recordedAtIso = "2026-12-08T10:15:00Z",
            ),
            TrackPoint(
                sessionId = "s1",
                seqNum = 3,
                lat = 22.4110,
                lon = -97.9500,
                altitudeMeters = null,
                accuracyMeters = 5f,
                speedMps = null,
                onRoute = true,
                isNewSegment = false,
                recordedAtIso = "2026-12-08T10:15:03Z",
            ),
        )

        val total = GeoDistance.computeTrackDistanceMeters(points)
        assertEquals(stepMeters * 2.0, total, 0.5)
    }

    @Test
    fun formatDistanceFormatsMetersAndKilometersCleanly() {
        assertEquals("0 m", GeoDistance.formatDistance(0.0))
        assertEquals("346 m", GeoDistance.formatDistance(345.6))
        assertEquals("1.25 km", GeoDistance.formatDistance(1250.0))
    }
}
