package org.dbacenso.field.geo

import org.dbacenso.field.domain.geo.SectorAutoDetector
import org.dbacenso.field.domain.model.SectorConfig
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.ZoneType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SectorAutoDetectorTest {

    private fun boxPolygon(minLon: Double, minLat: Double, maxLon: Double, maxLat: Double): String =
        """{"type":"Polygon","coordinates":[[[$minLon,$minLat],[$maxLon,$minLat],[$maxLon,$maxLat],[$minLon,$maxLat],[$minLon,$minLat]]]}"""

    private fun fakePackage(
        id: String,
        code: String,
        name: String,
        zoneType: ZoneType,
        geoJson: String,
        bufferMeters: Float = 30f,
    ): SurveyPackage = SurveyPackage(
        id = id,
        name = name,
        packageVersion = 1,
        canRepeat = true,
        availableFromIso = "2026-12-01T00:00:00Z",
        availableUntilIso = null,
        templateId = "tpl-1",
        mapBundleId = null,
        sector = SectorConfig(
            id = "sec-$id",
            code = code,
            name = name,
            zoneType = zoneType,
            locality = "Altamira",
            geoJsonGeometry = geoJson,
            routeBufferMeters = bufferMeters,
        ),
    )

    private val colA = fakePackage(
        id = "pkg-a",
        code = "AGEB-A",
        name = "Colonia Centro",
        zoneType = ZoneType.URBAN,
        geoJson = boxPolygon(-97.940, 22.390, -97.930, 22.400),
    )

    private val colB = fakePackage(
        id = "pkg-b",
        code = "AGEB-B",
        name = "Colonia Tampiquito",
        zoneType = ZoneType.URBAN,
        geoJson = boxPolygon(-97.930, 22.390, -97.920, 22.400),
    )

    private val ruralOverlap = fakePackage(
        id = "pkg-rur",
        code = "RUR-1",
        name = "Rural Ejido Amplio",
        zoneType = ZoneType.RURAL,
        geoJson = boxPolygon(-97.950, 22.380, -97.910, 22.410),
    )

    @Test
    fun pointInsideColoniaADetectsStrictlyInside() {
        val detector = SectorAutoDetector(listOf(colA, colB))
        val match = detector.detectBest(lat = 22.395, lon = -97.935)
        assertNotNull(match)
        assertEquals("pkg-a", match!!.surveyPackage.id)
        assertTrue(match.strictlyInside)
        assertTrue(match.isInside)
        assertEquals(0.0, match.distanceMeters, 0.001)
    }

    @Test
    fun overlappingUrbanAndRuralPrioritizesUrbanColonia() {
        val detector = SectorAutoDetector(listOf(ruralOverlap, colB))
        val match = detector.detectBest(lat = 22.395, lon = -97.925)
        assertNotNull(match)
        assertEquals("pkg-b", match!!.surveyPackage.id)
        assertEquals(ZoneType.URBAN, match.surveyPackage.sector.zoneType)
    }

    @Test
    fun pointOutsideReturnsNearestWithinSearchRadiusOrNullBeyond() {
        val detector = SectorAutoDetector(listOf(colA, colB))
        // ~500m south of colA
        val near = detector.detectBest(lat = 22.3855, lon = -97.935, maxSearchMeters = 1_500.0)
        assertNotNull(near)
        assertEquals("pkg-a", near!!.surveyPackage.id)
        assertFalse(near.strictlyInside)
        assertFalse(near.isInside)
        assertTrue(near.distanceMeters > 400.0 && near.distanceMeters < 600.0)

        val tooFar = detector.detectBest(lat = 22.350, lon = -97.935, maxSearchMeters = 1_500.0)
        assertNull(tooFar)
    }

    @Test
    fun strictContainingExcludesCurrentAndDetectsNewlyEnteredColonia() {
        val detector = SectorAutoDetector(listOf(colA, colB))
        assertNull(detector.detectStrictContaining(lat = 22.395, lon = -97.935, excludePackageId = colA.id))

        val crossed = detector.detectStrictContaining(lat = 22.395, lon = -97.925, excludePackageId = colA.id)
        assertNotNull(crossed)
        assertEquals("pkg-b", crossed!!.surveyPackage.id)
    }
}
