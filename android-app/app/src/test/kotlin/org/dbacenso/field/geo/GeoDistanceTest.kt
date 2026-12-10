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

    @Test
    fun stationary20PointsWithFiveMeterDriftProduceZeroMetersAndSingleVertex() {
        // Colonia Los Presidentes Sector 3 (Altamira): 1 punto inicial + 19 rebotes estáticos ±5 m
        val anchorLat = 22.36520
        val anchorLon = -97.92100
        val degLat5m = 5.0 / 111_320.0
        val degLon5m = 5.0 / (111_320.0 * 0.9248)

        val offsets = listOf(
            0.0 to 0.0,
            degLat5m to 0.0,
            -degLat5m to 0.0,
            0.0 to degLon5m,
            0.0 to -degLon5m,
            degLat5m * 0.7 to degLon5m * 0.7,
            -degLat5m * 0.7 to -degLon5m * 0.7,
            degLat5m * 0.6 to -degLon5m * 0.6,
            -degLat5m * 0.6 to degLon5m * 0.6,
            degLat5m * 0.9 to 0.0,
            -degLat5m * 0.9 to 0.0,
            0.0 to degLon5m * 0.9,
            0.0 to -degLon5m * 0.9,
            degLat5m * 0.5 to degLon5m * 0.5,
            -degLat5m * 0.5 to -degLon5m * 0.5,
            degLat5m * 0.8 to -degLon5m * 0.2,
            -degLat5m * 0.2 to degLon5m * 0.8,
            degLat5m * 0.4 to degLon5m * 0.4,
            -degLat5m * 0.4 to -degLon5m * 0.4,
            0.0 to 0.0,
        )
        assertEquals(20, offsets.size)

        val stationaryTrack = offsets.mapIndexed { idx, (dLat, dLon) ->
            TrackPoint(
                sessionId = "los-presidentes-stop",
                seqNum = idx,
                lat = anchorLat + dLat,
                lon = anchorLon + dLon,
                altitudeMeters = null,
                accuracyMeters = 6f,
                speedMps = 0.2f, // Brigadista detenido capturando avistamiento (< 0.4 m/s)
                onRoute = true,
                isNewSegment = idx == 0,
                recordedAtIso = "2026-12-10T12:00:${idx.toString().padStart(2, '0')}Z",
            )
        }

        val filteredVertices = GeoDistance.filterTrackPoints(stationaryTrack, minDistanceMeters = 4f)
        val computedDistance = GeoDistance.computeTrackDistanceMeters(stationaryTrack, minDistanceMeters = 4f)

        assertEquals(1, filteredVertices.size)
        assertEquals(0.0, computedDistance, 0.0001)
    }
}
