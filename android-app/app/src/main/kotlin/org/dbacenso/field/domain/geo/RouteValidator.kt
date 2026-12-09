package org.dbacenso.field.domain.geo

import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.CoordinateFilter
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.PrecisionModel
import kotlin.math.cos

data class LatLon(val lat: Double, val lon: Double)
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double)

/**
 * Valida puntos GPS en tiempo real contra un polígono/ruta asignada usando JTS.
 * Proyecta a plano métrico equirectangular local centrado en el sector para aplicar
 * buffers exactos en metros y evaluar `isWithinDistance(point, location.accuracy)`.
 */
class RouteValidator(
    geoJsonGeometry: String,
    val routeBufferMeters: Float,
) {
    private val wgsGeometry: Geometry = GeoJsonGeometryParser.parse(geoJsonGeometry)
    private val metricFactory = GeometryFactory(PrecisionModel(), 0)
    private val refLat: Double
    private val refLon: Double
    private val metersPerDegLon: Double
    private val bufferedMetricGeometry: Geometry

    init {
        val centroid = wgsGeometry.centroid
        refLat = centroid.y
        refLon = centroid.x
        metersPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(refLat)).coerceAtLeast(0.01)

        val projected = projectToLocalMeters(wgsGeometry)
        val effectiveBuffer = routeBufferMeters.toDouble().coerceAtLeast(0.0)
        bufferedMetricGeometry = if (effectiveBuffer > 0.0) {
            projected.buffer(effectiveBuffer)
        } else {
            projected
        }
    }

    fun isOnRoute(lat: Double, lon: Double, accuracyMeters: Float): Boolean {
        val xMeters = (lon - refLon) * metersPerDegLon
        val yMeters = (lat - refLat) * METERS_PER_DEG_LAT
        val point = metricFactory.createPoint(Coordinate(xMeters, yMeters))
        val toleranceMeters = accuracyMeters.toDouble().coerceAtLeast(0.0)
        return bufferedMetricGeometry.isWithinDistance(point, toleranceMeters)
    }

    fun centroidLatLon(): LatLon = LatLon(lat = refLat, lon = refLon)

    fun boundsLatLon(): GeoBounds {
        val env: Envelope = wgsGeometry.envelopeInternal
        return GeoBounds(
            south = env.minY,
            west = env.minX,
            north = env.maxY,
            east = env.maxX,
        )
    }

    private fun projectToLocalMeters(source: Geometry): Geometry {
        val copy = source.copy()
        copy.apply(CoordinateFilter { coord ->
            coord.x = (coord.x - refLon) * metersPerDegLon
            coord.y = (coord.y - refLat) * METERS_PER_DEG_LAT
        })
        copy.geometryChanged()
        return copy
    }

    companion object {
        private const val METERS_PER_DEG_LAT = 111_320.0
    }
}
