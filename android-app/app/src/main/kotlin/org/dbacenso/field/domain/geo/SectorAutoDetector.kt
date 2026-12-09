package org.dbacenso.field.domain.geo

import org.dbacenso.field.domain.model.PackageAvailability
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.ZoneType
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.CoordinateFilter
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import kotlin.math.cos

data class DetectedSectorMatch(
    val surveyPackage: SurveyPackage,
    val isInside: Boolean,
    val strictlyInside: Boolean,
    val distanceMeters: Double,
)

/**
 * Emparejador espacial 100% offline con JTS para identificar en qué colonia/AGEB
 * de Altamira se encuentra el brigadista y adaptar el recorrido al cruzar de zona.
 */
class SectorAutoDetector(packages: List<SurveyPackage>) {

    private data class IndexedSector(
        val surveyPackage: SurveyPackage,
        val envelope: Envelope,
        val refLat: Double,
        val refLon: Double,
        val metersPerDegLon: Double,
        val metricGeometry: Geometry,
        val areaSqMeters: Double,
    ) {
        val isUrbanOrPeri: Boolean
            get() = surveyPackage.sector.zoneType != ZoneType.RURAL
    }

    private val metricFactory = GeometryFactory(PrecisionModel(), 0)
    private val indexed: List<IndexedSector>

    init {
        indexed = packages
            .filter { it.availability == PackageAvailability.AVAILABLE }
            .mapNotNull { pkg ->
                runCatching {
                    val wgs = GeoJsonGeometryParser.parse(pkg.sector.geoJsonGeometry)
                    if (wgs.isEmpty) return@mapNotNull null
                    val centroid = wgs.centroid
                    val refLat = centroid.y
                    val refLon = centroid.x
                    val metersPerDegLon =
                        METERS_PER_DEG_LAT * cos(Math.toRadians(refLat)).coerceAtLeast(0.01)
                    val copy = wgs.copy()
                    copy.apply(CoordinateFilter { coord ->
                        coord.x = (coord.x - refLon) * metersPerDegLon
                        coord.y = (coord.y - refLat) * METERS_PER_DEG_LAT
                    })
                    copy.geometryChanged()
                    IndexedSector(
                        surveyPackage = pkg,
                        envelope = wgs.envelopeInternal,
                        refLat = refLat,
                        refLon = refLon,
                        metersPerDegLon = metersPerDegLon,
                        metricGeometry = copy,
                        areaSqMeters = copy.area,
                    )
                }.getOrNull()
            }
    }

    fun detectBest(
        lat: Double,
        lon: Double,
        accuracyMeters: Float = 0f,
        maxSearchMeters: Double = 2_500.0,
    ): DetectedSectorMatch? {
        if (indexed.isEmpty()) return null
        val acc = accuracyMeters.coerceAtLeast(0f).toDouble()
        val maxMarginDeg = ((maxSearchMeters + acc + 600.0) / 95_000.0).coerceAtLeast(0.02)

        data class RankedCandidate(
            val entry: IndexedSector,
            val strictlyInside: Boolean,
            val isInside: Boolean,
            val distanceMeters: Double,
        )

        val candidates = ArrayList<RankedCandidate>(8)
        for (entry in indexed) {
            val env = entry.envelope
            if (lon < env.minX - maxMarginDeg || lon > env.maxX + maxMarginDeg ||
                lat < env.minY - maxMarginDeg || lat > env.maxY + maxMarginDeg
            ) {
                continue
            }

            val rawDist = distanceToMeters(entry, lat, lon)
            val strictlyInside = rawDist == 0.0
            val tolerance = entry.surveyPackage.sector.routeBufferMeters.coerceAtLeast(0f).toDouble() + acc
            val isInside = strictlyInside || rawDist <= tolerance

            if (isInside || rawDist <= maxSearchMeters) {
                candidates += RankedCandidate(
                    entry = entry,
                    strictlyInside = strictlyInside,
                    isInside = isInside,
                    distanceMeters = rawDist,
                )
            }
        }

        val best = candidates.minWithOrNull(
            compareByDescending<RankedCandidate> { it.strictlyInside }
                .thenByDescending { it.isInside }
                .thenByDescending { it.isInside && it.entry.isUrbanOrPeri }
                .thenBy { if (it.strictlyInside) it.entry.areaSqMeters else it.distanceMeters }
                .thenBy { it.distanceMeters }
        ) ?: return null

        return DetectedSectorMatch(
            surveyPackage = best.entry.surveyPackage,
            isInside = best.isInside,
            strictlyInside = best.strictlyInside,
            distanceMeters = best.distanceMeters,
        )
    }

    fun detectStrictContaining(
        lat: Double,
        lon: Double,
        excludePackageId: String? = null,
    ): DetectedSectorMatch? {
        if (indexed.isEmpty()) return null
        var bestEntry: IndexedSector? = null
        for (entry in indexed) {
            if (entry.surveyPackage.id == excludePackageId) continue
            val env = entry.envelope
            if (lon < env.minX || lon > env.maxX || lat < env.minY || lat > env.maxY) {
                continue
            }
            val rawDist = distanceToMeters(entry, lat, lon)
            if (rawDist == 0.0) {
                if (bestEntry == null || isHigherPriority(entry, bestEntry)) {
                    bestEntry = entry
                }
            }
        }
        return bestEntry?.let {
            DetectedSectorMatch(
                surveyPackage = it.surveyPackage,
                isInside = true,
                strictlyInside = true,
                distanceMeters = 0.0,
            )
        }
    }

    private fun isHigherPriority(candidate: IndexedSector, current: IndexedSector): Boolean {
        if (candidate.isUrbanOrPeri != current.isUrbanOrPeri) {
            return candidate.isUrbanOrPeri
        }
        return candidate.areaSqMeters < current.areaSqMeters
    }

    private fun distanceToMeters(entry: IndexedSector, lat: Double, lon: Double): Double {
        val xMeters = (lon - entry.refLon) * entry.metersPerDegLon
        val yMeters = (lat - entry.refLat) * METERS_PER_DEG_LAT
        val point = metricFactory.createPoint(Coordinate(xMeters, yMeters))
        return entry.metricGeometry.distance(point)
    }

    companion object {
        private const val METERS_PER_DEG_LAT = 111_320.0
    }
}
