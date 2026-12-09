package org.dbacenso.field.domain.geo

import kotlin.math.abs

/**
 * Filtro puro de calidad GPS para descartar lecturas corruptas:
 * Null Island (0.0, 0.0), coordenadas inválidas, precisión extrema (>150 m)
 * y picos de teletransportación (>162 km/h con salto >120 m).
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
    private const val SPIKE_MIN_DISTANCE_M = 120.0
    private const val SPIKE_MAX_SPEED_MPS = 45.0
    private const val SEGMENT_GAP_MS = 60_000L

    fun evaluate(
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        timestampMs: Long,
        previous: AcceptedFix?,
    ): FixDecision {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            return FixDecision(accepted = false, reason = "INVALID_COORDS")
        }
        if (abs(lat) < NULL_ISLAND_EPS && abs(lon) < NULL_ISLAND_EPS) {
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
}
