package org.dbacenso.field.domain.geo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LinearRing
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.PrecisionModel

object GeoJsonGeometryParser {
    private val json = Json { ignoreUnknownKeys = true }
    val geometryFactory: GeometryFactory = GeometryFactory(PrecisionModel(), 4326)

    fun parse(geoJsonString: String): Geometry {
        val root = json.parseToJsonElement(geoJsonString).jsonObject
        val type = root["type"]?.jsonPrimitive?.content
            ?: throw IllegalArgumentException("Missing GeoJSON geometry type")

        if (type == "Feature") {
            val geomObj = root["geometry"]?.jsonObject
                ?: throw IllegalArgumentException("GeoJSON Feature missing geometry")
            return parseGeometryObject(geomObj)
        }
        return parseGeometryObject(root)
    }

    private fun parseGeometryObject(obj: JsonObject): Geometry {
        val type = obj["type"]?.jsonPrimitive?.content
            ?: throw IllegalArgumentException("Missing GeoJSON type")
        val coords = obj["coordinates"]?.jsonArray
            ?: throw IllegalArgumentException("Missing GeoJSON coordinates for $type")

        return when (type) {
            "Polygon" -> parsePolygon(coords)
            "MultiPolygon" -> {
                val polygons = coords.map { parsePolygon(it.jsonArray) }.toTypedArray()
                geometryFactory.createMultiPolygon(polygons)
            }
            "LineString" -> geometryFactory.createLineString(parseCoordArray(coords))
            "MultiLineString" -> {
                val lines = coords.map { geometryFactory.createLineString(parseCoordArray(it.jsonArray)) }.toTypedArray()
                geometryFactory.createMultiLineString(lines)
            }
            "Point" -> geometryFactory.createPoint(parseCoord(coords))
            else -> throw IllegalArgumentException("Unsupported GeoJSON geometry type: $type")
        }
    }

    private fun parsePolygon(ringsJson: JsonArray): Polygon {
        require(ringsJson.isNotEmpty()) { "Polygon must have at least an exterior ring" }
        val exterior = toLinearRing(parseCoordArray(ringsJson[0].jsonArray))
        val holes = if (ringsJson.size > 1) {
            (1 until ringsJson.size).map { idx ->
                toLinearRing(parseCoordArray(ringsJson[idx].jsonArray))
            }.toTypedArray()
        } else {
            emptyArray()
        }
        return geometryFactory.createPolygon(exterior, holes)
    }

    private fun toLinearRing(coords: Array<Coordinate>): LinearRing {
        val closed = if (coords.isNotEmpty() && coords.first().equals2D(coords.last())) {
            coords
        } else {
            coords + coords.first()
        }
        return geometryFactory.createLinearRing(closed)
    }

    private fun parseCoordArray(arr: JsonArray): Array<Coordinate> =
        arr.map { parseCoord(it.jsonArray) }.toTypedArray()

    private fun parseCoord(arr: JsonArray): Coordinate {
        require(arr.size >= 2) { "Coordinate must have at least [lon, lat]" }
        val lon = arr[0].jsonPrimitive.double
        val lat = arr[1].jsonPrimitive.double
        return Coordinate(lon, lat)
    }
}
