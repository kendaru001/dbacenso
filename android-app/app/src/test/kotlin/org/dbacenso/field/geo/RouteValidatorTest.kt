package org.dbacenso.field.geo

import org.dbacenso.field.domain.geo.RouteValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteValidatorTest {

    private val urbanPolygonGeoJson = """
        {
          "type": "Polygon",
          "coordinates": [[
            [-97.9412, 22.3921],
            [-97.9350, 22.3921],
            [-97.9350, 22.3975],
            [-97.9412, 22.3975],
            [-97.9412, 22.3921]
          ]]
        }
    """.trimIndent()

    private val ruralLineStringGeoJson = """
        {
          "type": "LineString",
          "coordinates": [
            [-97.9810, 22.4210],
            [-97.9750, 22.4210]
          ]
        }
    """.trimIndent()

    @Test
    fun urbanPolygonValidatesInsideAndOutsideWithDynamicAccuracy() {
        val validator = RouteValidator(urbanPolygonGeoJson, routeBufferMeters = 20f)

        // Punto interior exacto
        assertTrue(validator.isOnRoute(lat = 22.3948, lon = -97.9381, accuracyMeters = 4f))

        // Punto ~35m fuera del borde sur: fuera con precisión 5m, pero válido si accuracy=20m (buffer 20 + accuracy 20 = 40m)
        val lat35mSouth = 22.3921 - (35.0 / 111_320.0)
        assertFalse(validator.isOnRoute(lat = lat35mSouth, lon = -97.9381, accuracyMeters = 5f))
        assertTrue(validator.isOnRoute(lat = lat35mSouth, lon = -97.9381, accuracyMeters = 20f))

        // Punto lejano (300m fuera)
        val lat300mSouth = 22.3921 - (300.0 / 111_320.0)
        assertFalse(validator.isOnRoute(lat = lat300mSouth, lon = -97.9381, accuracyMeters = 10f))
    }

    @Test
    fun ruralLineStringValidatesRouteBuffer() {
        val validator = RouteValidator(ruralLineStringGeoJson, routeBufferMeters = 30f)

        // A 15m al norte del camino rural -> dentro del buffer de 30m
        val lat15mNorth = 22.4210 + (15.0 / 111_320.0)
        assertTrue(validator.isOnRoute(lat = lat15mNorth, lon = -97.9780, accuracyMeters = 3f))

        // A 120m al norte -> fuera de ruta
        val lat120mNorth = 22.4210 + (120.0 / 111_320.0)
        assertFalse(validator.isOnRoute(lat = lat120mNorth, lon = -97.9780, accuracyMeters = 5f))
    }
}
