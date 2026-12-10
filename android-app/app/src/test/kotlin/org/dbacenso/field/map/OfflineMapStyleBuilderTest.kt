package org.dbacenso.field.map

import org.dbacenso.field.data.map.OfflineMapStyleBuilder
import org.dbacenso.field.domain.geo.GeoJsonGeometryParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.locationtech.jts.geom.Coordinate
import org.maplibre.geojson.Point

class OfflineMapStyleBuilderTest {

    @Test
    fun interiorPointStaysStrictlyInsideConcaveColoniaPolygonWithSingleFeature() {
        // Polígono en forma de C / U (su centroide de caja cae afuera en el hueco central)
        val concaveGeoJson = """
            {
              "type": "Polygon",
              "coordinates": [[
                [-97.926, 22.360],
                [-97.916, 22.360],
                [-97.916, 22.362],
                [-97.924, 22.362],
                [-97.924, 22.368],
                [-97.916, 22.368],
                [-97.916, 22.370],
                [-97.926, 22.370],
                [-97.926, 22.360]
              ]]
            }
        """.trimIndent()

        val sectors = listOf(
            OfflineMapStyleBuilder.SectorOverlayInput(
                id = "ageb-1894",
                name = "Colonia Los Presidentes Sector 3",
                geoJsonGeometry = concaveGeoJson,
            ),
            // Duplicado intencional por id: debe emitir solo 1 etiqueta por sector
            OfflineMapStyleBuilder.SectorOverlayInput(
                id = "ageb-1894",
                name = "Colonia Los Presidentes Sector 3",
                geoJsonGeometry = concaveGeoJson,
            ),
        )

        val fc = OfflineMapStyleBuilder.buildSectorLabelFeatureCollection(sectors)
        val features = fc.features().orEmpty()
        assertEquals(1, features.size)

        val pointGeom = features.first().geometry() as? Point
        assertNotNull(pointGeom)
        val jtsPolygon = GeoJsonGeometryParser.parse(concaveGeoJson)
        val jtsPoint = GeoJsonGeometryParser.geometryFactory.createPoint(
            Coordinate(pointGeom!!.longitude(), pointGeom.latitude()),
        )
        assertTrue(
            "El punto interior JTS debe quedar contenido/cubierto dentro del polígono cóncavo",
            jtsPolygon.covers(jtsPoint),
        )
        assertEquals(
            "Colonia Los Presidentes Sector 3",
            features.first().getStringProperty("sector_name"),
        )
    }
}
