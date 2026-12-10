package org.dbacenso.field.domain.geo

import kotlin.math.abs

/**
 * Filtro puro de calidad GPS y anti-deriva cinemática para descartar lecturas corruptas:
 * Null Island (0.0, 0.0), coordenadas inválidas, precisión extrema (>150 m para anclaje,
 * >25 m para trazo de ruta), micro-rebotes estacionarios y picos de teletransportación.
 */
object GpsFixFilter {

    data class AcceptedFix(
        val lat: Double,
        val lon: Double,
        val timestampMs: Long,
    )

    data class FixDecision(
        val accepted: Boolean,
        val forceNewSegment: Boolean = false,
        val reason: String? = null,
    )

    private const val NULL_ISLAND_EPS = 1e-5
    private const val MAX_ACCEPTABLE_ACCURACY_M = 150f
    const val MAX_TRACK_ACCURACY_M = 25f
    const val STATIONARY_SPEED_THRESHOLD_MPS = 0.4f
    private const val STATIONARY_DISTANCE_FACTOR = 2.5f
    private const val STATIONARY_ACCURACY_FACTOR = 1.2f
    private const val MOVING_ACCURACY_FACTOR = 0.85f
    private const val SPIKE_MIN_DISTANCE_M = 120.0
    private const val SPIKE_MAX_SPEED_MPS = 45.0
    private const val SEGMENT_GAP_MS = 60_000L

    fun isValidCoordinate(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    fun isNullIsland(lat: Double, lon: Double): Boolean =
        abs(lat) < NULL_ISLAND_EPS && abs(lon) < NULL_ISLAND_EPS

    /**
     * Evalúa si una lectura GPS es segura como ancla de avistamientos (nunca Null Island,
     * coordenadas finitas y precisión <= 150 m, sin saltos de teletransportación).
     */
    fun evaluate(
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        timestampMs: Long,
        previous: AcceptedFix?,
    ): FixDecision {
        if (!isValidCoordinate(lat, lon)) {
            return FixDecision(accepted = false, reason = "INVALID_COORDS")
        }
        if (isNullIsland(lat, lon)) {
            return FixDecision(accepted = false, reason = "NULL_ISLAND")
        }
        if (!accuracyMeters.isFinite() || accuracyMeters <= 0f || accuracyMeters > MAX_ACCEPTABLE_ACCURACY_M) {
            return FixDecision(accepted = false, reason = "POOR_ACCURACY")
        }
        if (previous != null) {
            val dist = GeoDistance.haversineMeters(previous.lat, previous.lon, lat, lon)
            val dtSec = ((timestampMs - previous.timestampMs) / 1000.0).coerceAtLeast(0.5)
            if (dist > SPIKE_MIN_DISTANCE_M && (dist / dtSec) > SPIKE_MAX_SPEED_MPS) {
                return FixDecision(accepted = false, reason = "TELEPORTATION_SPIKE")
            }
            val gap = (timestampMs - previous.timestampMs) > SEGMENT_GAP_MS
            return FixDecision(accepted = true, forceNewSegment = gap)
        }
        return FixDecision(accepted = true, forceNewSegment = false)
    }

    /**
     * Calcula el desplazamiento mínimo exigido antes de grabar un nuevo vértice en el track,
     * endureciendo el umbral cuando el brigadista está detenido (< 0.4 m/s ≈ 1.4 km/h).
     */
    fun requiredTrackDisplacementMeters(
        minDistanceMeters: Float,
        accuracyMeters: Float,
        hasSpeed: Boolean,
        speedMps: Float,
    ): Float {
        val safeMin = minDistanceMeters.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val safeAccuracy = accuracyMeters.takeIf { it.isFinite() && it >= 0f } ?: 0f
        return if (hasSpeed && speedMps.isFinite() && speedMps >= 0f && speedMps < STATIONARY_SPEED_THRESHOLD_MPS) {
            maxOf(safeMin * STATIONARY_DISTANCE_FACTOR, safeAccuracy * STATIONARY_ACCURACY_FACTOR)
        } else {
            maxOf(safeMin, safeAccuracy * MOVING_ACCURACY_FACTOR)
        }
    }

    /**
     * Filtro cinemático anti-deriva para trazo de ruta:
     * - Descarta precisión > 25 m y Null Island (0.0, 0.0)
     * - Si el brigadista está detenido (< 0.4 m/s), exige max(2.5 * minDist, 1.2 * accuracy)
     * - En movimiento normal exige max(minDist, 0.85 * accuracy)
     */
    fun shouldRecordTrackPoint(
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        hasSpeed: Boolean,
        speedMps: Float,
        minDistanceMeters: Float,
        lastRecordedLat: Double?,
        lastRecordedLon: Double?,
        timestampMs: Long? = null,
        lastRecordedTimestampMs: Long? = null,
    ): Boolean {
        if (!isValidCoordinate(lat, lon) || isNullIsland(lat, lon)) {
            return false
        }
        if (!accuracyMeters.isFinite() || accuracyMeters <= 0f || accuracyMeters > MAX_TRACK_ACCURACY_M) {
            return false
        }
        if (lastRecordedLat == null || lastRecordedLon == null) {
            return true
        }
        val distanceMeters = GeoDistance.haversineMeters(lastRecordedLat, lastRecordedLon, lat, lon)
        if (timestampMs != null && lastRecordedTimestampMs != null) {
            val dtSec = ((timestampMs - lastRecordedTimestampMs) / 1000.0).coerceAtLeast(0.5)
            if (distanceMeters > SPIKE_MIN_DISTANCE_M && (distanceMeters / dtSec) > SPIKE_MAX_SPEED_MPS) {
                return false
            }
        }
        val requiredDisplacement = requiredTrackDisplacementMeters(
            minDistanceMeters = minDistanceMeters,
            accuracyMeters = accuracyMeters,
            hasSpeed = hasSpeed,
            speedMps = speedMps,
        )
        return distanceMeters >= requiredDisplacement
    }
}
