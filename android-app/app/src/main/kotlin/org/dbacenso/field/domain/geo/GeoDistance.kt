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

    /** Suma distancias consecutivas del track respetando cortes entre segmentos. */
    fun computeTrackDistanceMeters(points: List<TrackPoint>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val cur = points[i]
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
