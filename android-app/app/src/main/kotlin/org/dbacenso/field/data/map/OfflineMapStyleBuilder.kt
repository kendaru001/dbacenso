package org.dbacenso.field.data.map

import android.graphics.Color
import org.dbacenso.field.domain.geo.GeoJsonGeometryParser
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.io.File

/**
 * Construye estilos JSON compatibles con MapLibre Native v11 para fuentes offline
 * `.pmtiles` (`pmtiles://file://...`), `.mbtiles` (vía servidor loopback) o estilo base mínimo sin red,
 * y separa las capas de polígonos de sectores de su capa independiente de etiquetas centroides.
 */
object OfflineMapStyleBuilder {

    const val SRC_SECTOR = "src_sector"
    const val SRC_SECTOR_LABELS = "src_sector_labels"
    const val LAYER_SECTOR_FILL = "layer_sector_fill"
    const val LAYER_SECTOR_LINE = "layer_sector_line"
    const val LAYER_SECTOR_LABELS = "layer_sector_labels"
    private const val PROP_SECTOR_NAME = "sector_name"

    data class SectorOverlayInput(
        val id: String,
        val name: String,
        val geoJsonGeometry: String,
    )

    data class SectorInteriorLabelPoint(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
    )

    /**
     * Calcula el punto interior garantizado por JTS (`jtsGeometry.interiorPoint`) para
     * posicionar una única etiqueta dentro de cada polígono/ruta (incluso en colonias cóncavas).
     */
    fun computeSectorInteriorLabelPoint(
        id: String,
        sectorName: String,
        geoJsonGeometry: String,
    ): SectorInteriorLabelPoint? {
        val cleanName = sectorName.trim()
        if (cleanName.isEmpty()) return null
        val jtsGeometry = runCatching { GeoJsonGeometryParser.parse(geoJsonGeometry) }.getOrNull()
            ?: return null
        if (jtsGeometry.isEmpty) return null

        val interior = jtsGeometry.interiorPoint
        if (interior.isEmpty || !interior.x.isFinite() || !interior.y.isFinite()) {
            return null
        }
        return SectorInteriorLabelPoint(
            id = id,
            name = cleanName,
            lat = interior.y,
            lon = interior.x,
        )
    }

    /** Construye una FeatureCollection de puntos únicos por sector para alimentar [SRC_SECTOR_LABELS]. */
    fun buildSectorLabelFeatureCollection(sectors: List<SectorOverlayInput>): FeatureCollection {
        val seenIds = HashSet<String>(sectors.size)
        val features = ArrayList<Feature>(sectors.size)
        for (sector in sectors) {
            if (!seenIds.add(sector.id)) continue
            val point = computeSectorInteriorLabelPoint(sector.id, sector.name, sector.geoJsonGeometry)
                ?: continue
            val feature = Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat))
            feature.addStringProperty(PROP_SECTOR_NAME, point.name)
            features += feature
        }
        return FeatureCollection.fromFeatures(features)
    }

    /** Inicializa de forma separada la capa de polígonos del sector ([SRC_SECTOR]). */
    fun addSectorPolygonLayers(style: Style) {
        if (style.getSource(SRC_SECTOR) == null) {
            style.addSource(GeoJsonSource(SRC_SECTOR))
            style.addLayer(
                FillLayer(LAYER_SECTOR_FILL, SRC_SECTOR).withProperties(
                    PropertyFactory.fillColor(Color.argb(38, 0, 117, 122)),
                ),
            )
            style.addLayer(
                LineLayer(LAYER_SECTOR_LINE, SRC_SECTOR).withProperties(
                    PropertyFactory.lineColor(Color.rgb(0, 117, 122)),
                    PropertyFactory.lineWidth(3f),
                ),
            )
        }
    }

    /**
     * Inicializa el [GeoJsonSource] independiente [SRC_SECTOR_LABELS] y su [SymbolLayer]
     * con `textAllowOverlap(false)` y halo blanco de `2.0f` para evitar etiquetas duplicadas en tiles.
     */
    fun addSectorLabelLayer(style: Style) {
        if (style.getSource(SRC_SECTOR_LABELS) == null) {
            style.addSource(GeoJsonSource(SRC_SECTOR_LABELS))
            style.addLayer(
                SymbolLayer(LAYER_SECTOR_LABELS, SRC_SECTOR_LABELS).withProperties(
                    PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_POINT),
                    PropertyFactory.textField(Expression.get(PROP_SECTOR_NAME)),
                    PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
                    PropertyFactory.textSize(13f),
                    PropertyFactory.textMaxWidth(12f),
                    PropertyFactory.textColor(Color.rgb(109, 26, 46)),
                    PropertyFactory.textHaloColor(Color.WHITE),
                    PropertyFactory.textHaloWidth(2.0f),
                    PropertyFactory.textAllowOverlap(false),
                    PropertyFactory.textIgnorePlacement(false),
                ),
            )
        }
    }

    /** Actualiza tanto el contorno del polígono como su punto interior de etiqueta por separado. */
    fun updateSectorSources(
        style: Style,
        sectorId: String?,
        sectorName: String?,
        sectorGeoJson: String?,
    ) {
        if (sectorGeoJson != null) {
            style.getSourceAs<GeoJsonSource>(SRC_SECTOR)?.setGeoJson(sectorGeoJson)
        } else {
            style.getSourceAs<GeoJsonSource>(SRC_SECTOR)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        }

        val labelCollection = if (!sectorId.isNullOrBlank() && !sectorName.isNullOrBlank() && !sectorGeoJson.isNullOrBlank()) {
            buildSectorLabelFeatureCollection(
                listOf(
                    SectorOverlayInput(
                        id = sectorId,
                        name = sectorName,
                        geoJsonGeometry = sectorGeoJson,
                    ),
                ),
            )
        } else {
            FeatureCollection.fromFeatures(emptyList())
        }
        style.getSourceAs<GeoJsonSource>(SRC_SECTOR_LABELS)?.setGeoJson(labelCollection)
    }

    fun buildStyleJson(
        bundleFormat: String?,
        localFilePath: String?,
        mbTilesServer: MbTilesHttpServer? = null,
        minZoom: Int = 10,
        maxZoom: Int = 18,
    ): String {
        val file = localFilePath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
        if (file == null) {
            return blankOfflineStyleJson()
        }

        return when (bundleFormat?.lowercase()) {
            "pmtiles" -> pmtilesStyleJson(file, minZoom, maxZoom)
            "mbtiles" -> if (mbTilesServer != null) {
                mbtilesStyleJson(mbTilesServer, minZoom, maxZoom)
            } else {
                blankOfflineStyleJson()
            }
            else -> blankOfflineStyleJson()
        }
    }

    private fun pmtilesStyleJson(file: File, minZoom: Int, maxZoom: Int): String {
        val uri = "pmtiles://file://${file.absolutePath}"
        return """
        {
          "version": 8,
          "name": "dbacenso-offline-pmtiles-altamira",
          "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
          "sources": {
            "offline_base": {
              "type": "vector",
              "url": "$uri",
              "minzoom": $minZoom,
              "maxzoom": $maxZoom,
              "attribution": "© OpenStreetMap contributors"
            }
          },
          "layers": [
            {
              "id": "background",
              "type": "background",
              "paint": { "background-color": "#EAF1EE" }
            },
            {
              "id": "earth-fill",
              "type": "fill",
              "source": "offline_base",
              "source-layer": "earth",
              "paint": { "fill-color": "#F2F4F0" }
            },
            {
              "id": "landcover-fill",
              "type": "fill",
              "source": "offline_base",
              "source-layer": "landcover",
              "paint": { "fill-color": "#E2ECE0", "fill-opacity": 0.65 }
            },
            {
              "id": "landuse-fill",
              "type": "fill",
              "source": "offline_base",
              "source-layer": "landuse",
              "paint": {
                "fill-color": [
                  "match",
                  ["get", "kind"],
                  ["park", "forest", "grass", "recreation_ground", "village_green"], "#CCE4C3",
                  ["industrial", "commercial"], "#E8E6E1",
                  ["residential"], "#EAECE8",
                  "#E6ECE4"
                ],
                "fill-opacity": 0.85
              }
            },
            {
              "id": "water-fill",
              "type": "fill",
              "source": "offline_base",
              "source-layer": "water",
              "paint": { "fill-color": "#A7D3EC" }
            },
            {
              "id": "buildings-fill",
              "type": "fill",
              "source": "offline_base",
              "source-layer": "buildings",
              "paint": { "fill-color": "#D7DBD4", "fill-outline-color": "#C6CCC3", "fill-opacity": 0.92 }
            },
            {
              "id": "roads-casing",
              "type": "line",
              "source": "offline_base",
              "source-layer": "roads",
              "paint": {
                "line-color": "#B8C0C4",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.0, 14, 4.2, 18, 12.0]
              }
            },
            {
              "id": "roads-minor",
              "type": "line",
              "source": "offline_base",
              "source-layer": "roads",
              "filter": ["!", ["in", "kind", "highway", "major_road"]],
              "paint": {
                "line-color": "#FFFFFF",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10, 0.5, 14, 2.6, 18, 9.0]
              }
            },
            {
              "id": "roads-major",
              "type": "line",
              "source": "offline_base",
              "source-layer": "roads",
              "filter": ["in", "kind", "highway", "major_road"],
              "paint": {
                "line-color": "#F5D08A",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.2, 14, 4.0, 18, 11.5]
              }
            },
            {
              "id": "boundaries-line",
              "type": "line",
              "source": "offline_base",
              "source-layer": "boundaries",
              "paint": {
                "line-color": "#8D99AE",
                "line-width": 1.2,
                "line-dasharray": [3, 2]
              }
            },
            {
              "id": "road-labels",
              "type": "symbol",
              "source": "offline_base",
              "source-layer": "roads",
              "minzoom": 14,
              "layout": {
                "symbol-placement": "line",
                "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
                "text-font": ["Noto Sans Regular"],
                "text-size": 10.5
              },
              "paint": {
                "text-color": "#334155",
                "text-halo-color": "#FFFFFF",
                "text-halo-width": 1.3
              }
            },
            {
              "id": "place-labels",
              "type": "symbol",
              "source": "offline_base",
              "source-layer": "places",
              "minzoom": 11,
              "layout": {
                "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
                "text-font": ["Noto Sans Bold"],
                "text-size": 12.5
              },
              "paint": {
                "text-color": "#0F172A",
                "text-halo-color": "#FFFFFF",
                "text-halo-width": 1.5
              }
            }
          ]
        }
        """.trimIndent()
    }

    private fun mbtilesStyleJson(server: MbTilesHttpServer, minZoom: Int, maxZoom: Int): String {
        val fmt = server.format.lowercase()
        val tileUrl = "${server.baseUrl}/tiles/{z}/{x}/{y}.$fmt"
        return if (fmt in setOf("png", "jpg", "jpeg", "webp")) {
            """
            {
              "version": 8,
              "name": "dbacenso-offline-mbtiles-raster",
              "sources": {
                "offline_raster": {
                  "type": "raster",
                  "tiles": ["$tileUrl"],
                  "tileSize": 256,
                  "minzoom": $minZoom,
                  "maxzoom": $maxZoom,
                  "attribution": "© OpenStreetMap contributors"
                }
              },
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": { "background-color": "#F3F5F2" }
                },
                {
                  "id": "raster-layer",
                  "type": "raster",
                  "source": "offline_raster"
                }
              ]
            }
            """.trimIndent()
        } else {
            """
            {
              "version": 8,
              "name": "dbacenso-offline-mbtiles-vector",
              "sources": {
                "offline_base": {
                  "type": "vector",
                  "tiles": ["$tileUrl"],
                  "minzoom": $minZoom,
                  "maxzoom": $maxZoom,
                  "attribution": "© OpenStreetMap contributors"
                }
              },
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": { "background-color": "#F3F5F2" }
                },
                {
                  "id": "roads-line",
                  "type": "line",
                  "source": "offline_base",
                  "source-layer": "transportation",
                  "paint": { "line-color": "#C7CDD1", "line-width": 1.6 }
                }
              ]
            }
            """.trimIndent()
        }
    }

    fun blankOfflineStyleJson(): String = """
        {
          "version": 8,
          "name": "dbacenso-openfreemap-altamira",
          "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
          "sources": {
            "openfreemap": {
              "type": "vector",
              "url": "https://tiles.openfreemap.org/planet",
              "attribution": "© OpenStreetMap contributors"
            }
          },
          "layers": [
            {
              "id": "background",
              "type": "background",
              "paint": { "background-color": "#F2F4F0" }
            },
            {
              "id": "landuse-fill",
              "type": "fill",
              "source": "openfreemap",
              "source-layer": "landuse",
              "paint": { "fill-color": "#E6ECE3", "fill-opacity": 0.7 }
            },
            {
              "id": "park-fill",
              "type": "fill",
              "source": "openfreemap",
              "source-layer": "park",
              "paint": { "fill-color": "#D2E8CA", "fill-opacity": 0.8 }
            },
            {
              "id": "water-fill",
              "type": "fill",
              "source": "openfreemap",
              "source-layer": "water",
              "paint": { "fill-color": "#AED6F1" }
            },
            {
              "id": "waterway-line",
              "type": "line",
              "source": "openfreemap",
              "source-layer": "waterway",
              "paint": { "line-color": "#AED6F1", "line-width": 1.5 }
            },
            {
              "id": "building-fill",
              "type": "fill",
              "source": "openfreemap",
              "source-layer": "building",
              "paint": { "fill-color": "#DCDFD9", "fill-opacity": 0.9 }
            },
            {
              "id": "roads-casing",
              "type": "line",
              "source": "openfreemap",
              "source-layer": "transportation",
              "paint": {
                "line-color": "#C2C8CC",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.0, 14, 4.0, 18, 12.0]
              }
            },
            {
              "id": "roads-local",
              "type": "line",
              "source": "openfreemap",
              "source-layer": "transportation",
              "filter": ["!", ["in", "class", "motorway", "trunk", "primary", "secondary"]],
              "paint": {
                "line-color": "#FFFFFF",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10, 0.5, 14, 2.5, 18, 9.0]
              }
            },
            {
              "id": "roads-major",
              "type": "line",
              "source": "openfreemap",
              "source-layer": "transportation",
              "filter": ["in", "class", "motorway", "trunk", "primary", "secondary"],
              "paint": {
                "line-color": "#F7D794",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.2, 14, 3.8, 18, 11.0]
              }
            },
            {
              "id": "road-labels",
              "type": "symbol",
              "source": "openfreemap",
              "source-layer": "transportation_name",
              "minzoom": 14,
              "layout": {
                "symbol-placement": "line",
                "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
                "text-font": ["Noto Sans Regular"],
                "text-size": 11
              },
              "paint": {
                "text-color": "#37474F",
                "text-halo-color": "#FFFFFF",
                "text-halo-width": 1.2
              }
            },
            {
              "id": "place-labels",
              "type": "symbol",
              "source": "openfreemap",
              "source-layer": "place",
              "minzoom": 11,
              "layout": {
                "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
                "text-font": ["Noto Sans Regular"],
                "text-size": 13
              },
              "paint": {
                "text-color": "#1B2631",
                "text-halo-color": "#FFFFFF",
                "text-halo-width": 1.5
              }
            }
          ]
        }
    """.trimIndent()
}
