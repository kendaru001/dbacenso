package org.dbacenso.field.domain.geo

import org.dbacenso.field.domain.model.TrackPoint
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object GeoDistance {

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /** Distancia geodésica entre dos coordenadas WGS84 usando la fórmula de Haversine. */
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)

        val a = sin(dLat / 2.0).pow(2) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2.0).pow(2)
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_METERS * c
    }

    /**
     * Depura vértices de una sesión usando el mismo filtro cinemático anti-deriva que
     * [LocationTrackingService], evitando zigzags por micro-rebotes estáticos o fixes > 25 m.
     */
    fun filterTrackPoints(
        points: List<TrackPoint>,
        minDistanceMeters: Float = 4f,
    ): List<TrackPoint> {
        if (points.isEmpty()) return emptyList()
        val filtered = ArrayList<TrackPoint>(points.size)
        var anchor: TrackPoint? = null
        var pendingNewSegment = false

        for (pt in points) {
            if (pt.isNewSegment) {
                pendingNewSegment = true
                anchor = null
            }
            val speedMps = pt.speedMps
            val recorded = GpsFixFilter.shouldRecordTrackPoint(
                lat = pt.lat,
                lon = pt.lon,
                accuracyMeters = pt.accuracyMeters,
                hasSpeed = speedMps != null && speedMps.isFinite() && speedMps >= 0f,
                speedMps = speedMps ?: 0f,
                minDistanceMeters = minDistanceMeters,
                lastRecordedLat = anchor?.lat,
                lastRecordedLon = anchor?.lon,
            )
            if (!recorded) continue

            val effectivePoint = if (pendingNewSegment && !pt.isNewSegment) {
                pt.copy(isNewSegment = true)
            } else {
                pt
            }
            filtered += effectivePoint
            anchor = effectivePoint
            pendingNewSegment = false
        }
        return filtered
    }

    /** Suma distancias consecutivas del track depurado respetando cortes entre segmentos. */
    fun computeTrackDistanceMeters(
        points: List<TrackPoint>,
        minDistanceMeters: Float = 4f,
    ): Double {
        val cleanPoints = filterTrackPoints(points, minDistanceMeters)
        if (cleanPoints.size < 2) return 0.0
        var total = 0.0
        for (i in 1 until cleanPoints.size) {
            val prev = cleanPoints[i - 1]
            val cur = cleanPoints[i]
            if (cur.isNewSegment) continue
            total += haversineMeters(prev.lat, prev.lon, cur.lat, cur.lon)
        }
        return total
    }

    /** Formatea una distancia en metros o kilómetros con dos decimales. */
    fun formatDistance(meters: Double): String {
        val safe = meters.coerceAtLeast(0.0)
        return if (safe < 1000.0) {
            "${safe.roundToInt()} m"
        } else {
            String.format(Locale.US, "%.2f km", safe / 1000.0)
        }
    }
}
