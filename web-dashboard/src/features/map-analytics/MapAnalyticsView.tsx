import { useEffect, useMemo, useRef, useState } from "react";
import maplibregl, { type GeoJSONSource, type Map as MapLibreMap } from "maplibre-gl";
import {
  ChevronDown,
  ChevronUp,
  Download,
  FileSpreadsheet,
  Layers,
  RefreshCw,
  SlidersHorizontal,
} from "lucide-react";
import { gisApi } from "../../api/client";
import type { DashboardMapData, MapFilters } from "../../types/gis";
import {
  ALTAMIRA_CENTER,
  ALTAMIRA_MAX_BOUNDS,
  type BaseMapMode,
  buildAltamiraBaseStyle,
  ensurePmTilesProtocol,
} from "./altamiraMapStyle";

interface MapAnalyticsViewProps {
  data: DashboardMapData | null;
  loading: boolean;
  error: string | null;
  filters: MapFilters;
  onFiltersChange: (next: MapFilters) => void;
  onRefresh: () => void;
}

function escapeHtml(value: unknown): string {
  const s = String(value ?? "");
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

const emptyFc: GeoJSON.FeatureCollection = { type: "FeatureCollection", features: [] };

export function MapAnalyticsView({
  data,
  loading,
  error,
  filters,
  onFiltersChange,
  onRefresh,
}: MapAnalyticsViewProps) {
  const mapHostRef = useRef<HTMLDivElement | null>(null);
  const mapRef = useRef<MapLibreMap | null>(null);
  const latestDataRef = useRef<DashboardMapData | null>(data);
  latestDataRef.current = data;

  const [exporting, setExporting] = useState<string | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const [baseMode, setBaseMode] = useState<BaseMapMode>("local_pmtiles");
  const [controlsOpen, setControlsOpen] = useState(true);
  const [trayOpen, setTrayOpen] = useState(false);

  const [showHeatmap, setShowHeatmap] = useState(true);
  const [showPoints, setShowPoints] = useState(true);
  const [showTracks, setShowTracks] = useState(true);
  const [showSectors, setShowSectors] = useState(true);

  const layersRef = useRef({ showHeatmap, showPoints, showTracks, showSectors });
  layersRef.current = { showHeatmap, showPoints, showTracks, showSectors };

  const packCount = useMemo(() => {
    const features = data?.observations_geojson.features ?? [];
    return features.filter((f) => Number(f.properties?.animal_count ?? 1) >= 2).length;
  }, [data]);

  const syncOverlayDataAndVisibility = (map: MapLibreMap, currentData: DashboardMapData | null) => {
    const sectorsSrc = map.getSource("src-sectors") as GeoJSONSource | undefined;
    const tracksSrc = map.getSource("src-tracks") as GeoJSONSource | undefined;
    const obsSrc = map.getSource("src-observations") as GeoJSONSource | undefined;

    sectorsSrc?.setData(currentData?.sectors_geojson ?? emptyFc);
    tracksSrc?.setData(currentData?.tracks_geojson ?? emptyFc);
    obsSrc?.setData(currentData?.observations_geojson ?? emptyFc);

    const vis = (flag: boolean) => (flag ? "visible" : "none");
    if (map.getLayer("sectors-fill")) map.setLayoutProperty("sectors-fill", "visibility", vis(layersRef.current.showSectors));
    if (map.getLayer("sectors-outline")) map.setLayoutProperty("sectors-outline", "visibility", vis(layersRef.current.showSectors));
    if (map.getLayer("sectors-labels")) map.setLayoutProperty("sectors-labels", "visibility", vis(layersRef.current.showSectors));
    if (map.getLayer("tracks-line")) map.setLayoutProperty("tracks-line", "visibility", vis(layersRef.current.showTracks));
    if (map.getLayer("obs-heatmap")) map.setLayoutProperty("obs-heatmap", "visibility", vis(layersRef.current.showHeatmap));
    if (map.getLayer("obs-points")) map.setLayoutProperty("obs-points", "visibility", vis(layersRef.current.showPoints));
  };

  const attachOverlayLayers = (map: MapLibreMap) => {
    if (!map.getSource("src-sectors")) {
      map.addSource("src-sectors", { type: "geojson", data: latestDataRef.current?.sectors_geojson ?? emptyFc });
      map.addLayer({
        id: "sectors-fill",
        type: "fill",
        source: "src-sectors",
        paint: {
          "fill-color": [
            "match",
            ["get", "zone_type"],
            "rural",
            "#d4a017",
            "periurban",
            "#00704a",
            "#00757a",
          ],
          "fill-opacity": 0.15,
        },
      });
      map.addLayer({
        id: "sectors-outline",
        type: "line",
        source: "src-sectors",
        paint: {
          "line-color": [
            "match",
            ["get", "zone_type"],
            "rural",
            "#d4a017",
            "periurban",
            "#00704a",
            "#00757a",
          ],
          "line-width": 2.4,
        },
      });
      map.addLayer({
        id: "sectors-labels",
        type: "symbol",
        source: "src-sectors",
        minzoom: 12.2,
        layout: {
          "text-field": ["get", "name"],
          "text-font": ["Noto Sans Bold"],
          "text-size": ["interpolate", ["linear"], ["zoom"], 12.2, 10, 15.5, 13],
          "text-max-width": 12,
        },
        paint: {
          "text-color": "#6d1a2e",
          "text-halo-color": "#ffffff",
          "text-halo-width": 1.6,
        },
      });
    }

    if (!map.getSource("src-tracks")) {
      map.addSource("src-tracks", { type: "geojson", data: latestDataRef.current?.tracks_geojson ?? emptyFc });
      map.addLayer({
        id: "tracks-line",
        type: "line",
        source: "src-tracks",
        paint: {
          "line-color": [
            "case",
            [">=", ["coalesce", ["get", "on_route_ratio"], 1], 0.85],
            "#00704a",
            "#d92d20",
          ],
          "line-width": 4,
          "line-opacity": 0.9,
        },
        layout: {
          "line-cap": "round",
          "line-join": "round",
        },
      });
    }

    if (!map.getSource("src-observations")) {
      map.addSource("src-observations", { type: "geojson", data: latestDataRef.current?.observations_geojson ?? emptyFc });
      map.addLayer({
        id: "obs-heatmap",
        type: "heatmap",
        source: "src-observations",
        paint: {
          "heatmap-weight": ["interpolate", ["linear"], ["coalesce", ["get", "animal_count"], 1], 1, 0.5, 5, 1.0],
          "heatmap-intensity": ["interpolate", ["linear"], ["zoom"], 10, 0.8, 16, 2.2],
          "heatmap-color": [
            "interpolate",
            ["linear"],
            ["heatmap-density"],
            0,
            "rgba(212,160,23,0)",
            0.25,
            "rgba(212,160,23,0.60)",
            0.55,
            "rgba(179,40,45,0.78)",
            0.85,
            "rgba(155,17,30,0.92)",
            1,
            "rgba(109,26,46,0.98)",
          ],
          "heatmap-radius": ["interpolate", ["linear"], ["zoom"], 10, 16, 15, 32],
          "heatmap-opacity": 0.82,
        },
      });
      map.addLayer({
        id: "obs-points",
        type: "circle",
        source: "src-observations",
        paint: {
          "circle-radius": ["interpolate", ["linear"], ["zoom"], 10, 5.5, 15, 8.5],
          "circle-color": [
            "match",
            ["get", "species"],
            "cat",
            "#00757a",
            "#00704a",
          ],
          "circle-stroke-color": "#ffffff",
          "circle-stroke-width": 2,
        },
      });
    }

    syncOverlayDataAndVisibility(map, latestDataRef.current);
  };

  useEffect(() => {
    const container = mapHostRef.current;
    if (!container) return;

    ensurePmTilesProtocol();
    const map = new maplibregl.Map({
      container,
      style: buildAltamiraBaseStyle(baseMode),
      center: ALTAMIRA_CENTER,
      zoom: 12.6,
      minZoom: 9.5,
      maxZoom: 19,
      maxBounds: ALTAMIRA_MAX_BOUNDS,
    });
    map.addControl(new maplibregl.NavigationControl(), "top-right");

    const onStyleLoad = () => {
      attachOverlayLayers(map);
    };
    map.on("style.load", onStyleLoad);

    map.on("click", "obs-points", (e) => {
      const feat = e.features?.[0];
      if (!feat || feat.geometry.type !== "Point") return;
      const props = feat.properties ?? {};
      const coords = feat.geometry.coordinates as [number, number];
      const spLabel = props.species === "cat" ? "Gato" : "Perro";
      const badges = [
        props.has_collar ? "Collar" : null,
        props.sterilized ? "Esterilizado / TNR" : null,
        props.has_lesion ? "Lesión visible" : null,
      ]
        .filter(Boolean)
        .join(" · ");

      const html = `
        <div style="font-family:Inter,sans-serif;font-size:12px;line-height:1.45;min-width:195px">
          <strong>${escapeHtml(spLabel)} (${escapeHtml(props.animal_count)} ind.)</strong><br/>
          <span><b>Colonia:</b> ${escapeHtml(props.sector_name)}</span><br/>
          <span><b>Brigadista:</b> ${escapeHtml(props.brigadista_name || "N/D")}</span><br/>
          ${badges ? `<span><b>Condición:</b> ${escapeHtml(badges)}</span><br/>` : ""}
          ${props.notes ? `<span><b>Notas:</b> ${escapeHtml(props.notes)}</span>` : ""}
        </div>
      `;
      new maplibregl.Popup({ offset: 12 }).setLngLat(coords).setHTML(html).addTo(map);
    });

    map.on("click", "tracks-line", (e) => {
      const feat = e.features?.[0];
      if (!feat) return;
      const props = feat.properties ?? {};
      const ratioPct = Math.round(Number(props.on_route_ratio ?? 1) * 100);
      const html = `
        <div style="font-family:Inter,sans-serif;font-size:12px;line-height:1.45">
          <strong>Ruta de Brigadista</strong><br/>
          <span><b>Colonia:</b> ${escapeHtml(props.sector_name)}</span><br/>
          <span><b>Brigadista:</b> ${escapeHtml(props.brigadista_name || "N/D")}</span><br/>
          <span><b>Distancia:</b> ${escapeHtml(props.track_distance_m)} m · <b>En ruta:</b> ${ratioPct}%</span>
        </div>
      `;
      new maplibregl.Popup({ offset: 8 }).setLngLat(e.lngLat).setHTML(html).addTo(map);
    });

    map.on("mouseenter", "obs-points", () => {
      map.getCanvas().style.cursor = "pointer";
    });
    map.on("mouseleave", "obs-points", () => {
      map.getCanvas().style.cursor = "";
    });

    map.on("click", "sectors-fill", (e) => {
      const topLayers = ["obs-points", "tracks-line"].filter((id) => Boolean(map.getLayer(id)));
      if (topLayers.length > 0 && map.queryRenderedFeatures(e.point, { layers: topLayers }).length > 0) {
        return;
      }
      const feat = e.features?.[0];
      if (!feat) return;
      const props = feat.properties ?? {};
      const html = `
        <div style="font-family:Inter,sans-serif;font-size:12px;line-height:1.45;min-width:210px">
          <strong>${escapeHtml(props.name)}</strong><br/>
          <span><b>Código:</b> ${escapeHtml(props.code)} · <b>Zona:</b> ${escapeHtml(props.zone_type)}</span><br/>
          ${props.locality ? `<span><b>Localidad:</b> ${escapeHtml(props.locality)}</span><br/>` : ""}
          <span><b>Área:</b> ${escapeHtml(props.area_km2)} km² · <b>Avistados:</b> ${escapeHtml(props.total_animals)} (${escapeHtml(props.animals_per_km2)} / km²)</span>
        </div>
      `;
      new maplibregl.Popup({ offset: 8 }).setLngLat(e.lngLat).setHTML(html).addTo(map);
    });
    map.on("mouseenter", "sectors-fill", () => {
      map.getCanvas().style.cursor = "pointer";
    });
    map.on("mouseleave", "sectors-fill", () => {
      map.getCanvas().style.cursor = "";
    });

    mapRef.current = map;
    return () => {
      map.off("style.load", onStyleLoad);
      map.remove();
      mapRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const map = mapRef.current;
    if (!map) return;
    map.setStyle(buildAltamiraBaseStyle(baseMode));
  }, [baseMode]);

  useEffect(() => {
    const map = mapRef.current;
    if (!map || !map.isStyleLoaded()) return;
    syncOverlayDataAndVisibility(map, data);
  }, [data, showHeatmap, showPoints, showTracks, showSectors]);

  const ov = data?.overview;

  return (
    <div className="command-viewport">
      <div ref={mapHostRef} className="command-map-canvas" />

      {/* Barra Superior Flotante de KPIs Operativos */}
      <div className="hud-kpi-bar">
        <div className="hud-kpi-card">
          <div className="kpi-label">Total Avistados</div>
          <div className="kpi-value">{ov?.total_animals ?? 0}</div>
          <div className="kpi-sub">
            {ov?.total_dogs ?? 0} perros · {ov?.total_cats ?? 0} gatos
          </div>
        </div>
        <div className="hud-kpi-card">
          <div className="kpi-label">Densidad Territorial</div>
          <div className="kpi-value">{ov?.animals_per_km2 ?? 0}</div>
          <div className="kpi-sub">
            animales / km² · {ov?.total_km_surveyed ?? 0} km GPS
          </div>
        </div>
        <div className="hud-kpi-card">
          <div className="kpi-label">Collar / Esterilizados</div>
          <div className="kpi-value">
            {ov?.collar_rate_pct ?? 0}% <span style={{ fontSize: "0.9rem", color: "var(--muted)" }}>/</span>{" "}
            {ov?.sterilized_rate_pct ?? 0}%
          </div>
          <div className="kpi-sub">
            {ov?.collar_count ?? 0} collar · {ov?.sterilized_count ?? 0} TNR
          </div>
        </div>
        <div className="hud-kpi-card critical">
          <div className="kpi-label" style={{ color: "var(--red)" }}>Focos Críticos</div>
          <div className="kpi-value" style={{ color: "var(--red)" }}>
            {(ov?.lesion_count ?? 0) + packCount}
          </div>
          <div className="kpi-sub">
            {ov?.lesion_count ?? 0} heridos · {packCount} en jauría
          </div>
        </div>
      </div>

      {/* Panel Flotante Izquierdo Colapsable (Capas, Filtros y Exportación) */}
      <div className="hud-drawer-wrap">
        <button
          type="button"
          className="hud-pill-btn"
          onClick={() => setControlsOpen((prev) => !prev)}
        >
          <SlidersHorizontal size={15} />
          Capas y Filtros
          {controlsOpen ? <ChevronUp size={15} /> : <ChevronDown size={15} />}
        </button>

        {controlsOpen && (
          <aside className="hud-drawer">
            {(error || exportError) && (
              <div className="error-banner">{error || exportError}</div>
            )}

            <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
              <button className="btn btn-sm" onClick={onRefresh} disabled={loading}>
                <RefreshCw size={14} /> {loading ? "Cargando..." : "Actualizar"}
              </button>
              <button
                type="button"
                className="btn btn-sm"
                disabled={exporting !== null}
                onClick={() => {
                  setExportError(null);
                  setExporting("geojson");
                  void gisApi
                    .downloadAuthorizedFile(
                      gisApi.geoJsonExportPath(filters),
                      "dbacenso_altamira_avistamientos.geojson",
                    )
                    .catch((err) => setExportError(err instanceof Error ? err.message : "Error GeoJSON"))
                    .finally(() => setExporting(null));
                }}
              >
                <Download size={14} /> {exporting === "geojson" ? "..." : "GeoJSON"}
              </button>
              <button
                type="button"
                className="btn btn-sm btn-primary"
                disabled={exporting !== null}
                onClick={() => {
                  setExportError(null);
                  setExporting("excel");
                  void gisApi
                    .downloadAuthorizedFile(
                      gisApi.excelExportPath(filters),
                      "dbacenso_altamira_reporte.xlsx",
                    )
                    .catch((err) => setExportError(err instanceof Error ? err.message : "Error Excel"))
                    .finally(() => setExporting(null));
                }}
              >
                <FileSpreadsheet size={14} /> {exporting === "excel" ? "..." : "Excel"}
              </button>
            </div>

            <div className="field">
              <label>Mapa base</label>
              <select value={baseMode} onChange={(e) => setBaseMode(e.target.value as BaseMapMode)}>
                <option value="local_pmtiles">Altamira Offline (.pmtiles local)</option>
                <option value="openfreemap">OpenFreeMap Vector (con calles)</option>
              </select>
            </div>

            <div className="layer-list">
              <div style={{ fontSize: "0.74rem", fontWeight: 700, color: "var(--muted)", display: "flex", alignItems: "center", gap: 5 }}>
                <Layers size={13} /> CAPAS EN VIVO
              </div>
              <label className="layer-toggle">
                <span>Mapa de Calor (Heatmap)</span>
                <input type="checkbox" checked={showHeatmap} onChange={(e) => setShowHeatmap(e.target.checked)} />
              </label>
              <label className="layer-toggle">
                <span>Puntos por Especie</span>
                <input type="checkbox" checked={showPoints} onChange={(e) => setShowPoints(e.target.checked)} />
              </label>
              <label className="layer-toggle">
                <span>Polígonos de Colonias</span>
                <input type="checkbox" checked={showSectors} onChange={(e) => setShowSectors(e.target.checked)} />
              </label>
              <label className="layer-toggle">
                <span>Rutas de Brigadistas</span>
                <input type="checkbox" checked={showTracks} onChange={(e) => setShowTracks(e.target.checked)} />
              </label>
            </div>

            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 8 }}>
              <div className="field" style={{ minWidth: 0 }}>
                <label>Especie</label>
                <select
                  value={filters.species}
                  onChange={(e) => onFiltersChange({ ...filters, species: e.target.value as MapFilters["species"] })}
                >
                  <option value="all">Todas</option>
                  <option value="dog">Perros</option>
                  <option value="cat">Gatos</option>
                </select>
              </div>
              <div className="field" style={{ minWidth: 0 }}>
                <label>Condición</label>
                <select
                  value={filters.indicator}
                  onChange={(e) => onFiltersChange({ ...filters, indicator: e.target.value as MapFilters["indicator"] })}
                >
                  <option value="">Todas</option>
                  <option value="collar">Collar</option>
                  <option value="sterilized">Esterilizado</option>
                  <option value="lesion">Heridos</option>
                </select>
              </div>
            </div>

            <div className="field">
              <label>Colonia / Sector</label>
              <select
                value={filters.sector_id}
                onChange={(e) => onFiltersChange({ ...filters, sector_id: e.target.value })}
              >
                <option value="">Todos ({data?.sectors.length ?? 0})</option>
                {(data?.sectors ?? []).map((s) => (
                  <option key={s.id} value={s.id}>
                    {s.code} · {s.name}
                  </option>
                ))}
              </select>
            </div>

            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 8 }}>
              <div className="field" style={{ minWidth: 0 }}>
                <label>Desde</label>
                <input
                  type="date"
                  value={filters.date_from}
                  onChange={(e) => onFiltersChange({ ...filters, date_from: e.target.value })}
                />
              </div>
              <div className="field" style={{ minWidth: 0 }}>
                <label>Hasta</label>
                <input
                  type="date"
                  value={filters.date_to}
                  onChange={(e) => onFiltersChange({ ...filters, date_to: e.target.value })}
                />
              </div>
            </div>

            <div style={{ fontSize: "0.75rem", color: "var(--muted)", lineHeight: 1.55 }}>
              <span className="legend-dot" style={{ background: "#00704a" }} /> Perro / En ruta{" · "}
              <span className="legend-dot" style={{ background: "#00757a" }} /> Gato{" · "}
              <span className="legend-dot" style={{ background: "#d92d20" }} /> Desvío ruta
            </div>
          </aside>
        )}
      </div>

      {/* Bandeja Inferior Colapsable de Cobertura por Colonia */}
      <div className="hud-bottom-tray">
        <button
          type="button"
          className="hud-pill-btn"
          onClick={() => setTrayOpen((prev) => !prev)}
        >
          {trayOpen ? <ChevronDown size={15} /> : <ChevronUp size={15} />}
          Cobertura por Colonia ({data?.sectors.length ?? 0})
        </button>

        {trayOpen && (
          <div className="hud-tray-panel table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Código</th>
                  <th>Colonia / Ruta</th>
                  <th>Zona</th>
                  <th>Área km²</th>
                  <th>Km GPS</th>
                  <th>Perros</th>
                  <th>Gatos</th>
                  <th>Anim / km²</th>
                  <th>Collar %</th>
                  <th>TNR %</th>
                </tr>
              </thead>
              <tbody>
                {(data?.sectors ?? []).map((sec) => (
                  <tr key={sec.id}>
                    <td><strong>{sec.code}</strong></td>
                    <td>{sec.name}</td>
                    <td><span className={`badge badge-${sec.zone_type}`}>{sec.zone_type}</span></td>
                    <td>{sec.area_km2.toFixed(3)}</td>
                    <td>{sec.total_km_surveyed.toFixed(2)}</td>
                    <td>{sec.total_dogs}</td>
                    <td>{sec.total_cats}</td>
                    <td><strong>{sec.animals_per_km2}</strong></td>
                    <td>{sec.collar_rate_pct}%</td>
                    <td>{sec.sterilized_rate_pct}%</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}
