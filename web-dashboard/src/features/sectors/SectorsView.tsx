import { useEffect, useMemo, useRef, useState } from "react";
import maplibregl, { type GeoJSONSource, type Map as MapLibreMap } from "maplibre-gl";
import { ClipboardCheck, Download, FileSpreadsheet, MapPinPlus, Pencil, Search, SlidersHorizontal, Sparkles, Trash2, Undo2, Upload, X } from "lucide-react";
import { gisApi } from "../../api/client";
import type {
  ActiveSurveyTemplate,
  ColoniaReferenceItem,
  GeoJsonGeometry,
  InegiImportScope,
  SectorAnalytics,
  ZoneType,
} from "../../types/gis";
import {
  ALTAMIRA_CENTER,
  ALTAMIRA_MAX_BOUNDS,
  buildAltamiraBaseStyle,
  ensurePmTilesProtocol,
} from "../map-analytics/altamiraMapStyle";

interface SectorsViewProps {
  sectors: SectorAnalytics[];
  onChanged: () => void;
}

type DrawGeomMode = "Polygon" | "LineString";

function sanitizeSectorCode(raw: string): string {
  return raw
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/\s+/g, "-")
    .replace(/[^A-Za-z0-9_-]/g, "")
    .replace(/-{2,}/g, "-")
    .toUpperCase();
}

function closeRing(ring: number[][]): number[][] {
  const cleaned = ring.map((pt) => [Number(pt[0]), Number(pt[1])]);
  if (cleaned.length > 0) {
    const first = cleaned[0];
    const last = cleaned[cleaned.length - 1];
    if (first[0] !== last[0] || first[1] !== last[1]) {
      cleaned.push([first[0], first[1]]);
    }
  }
  return cleaned;
}

function normalizeImportedGeometry(geom: GeoJsonGeometry): GeoJsonGeometry {
  if (geom.type === "Polygon") {
    const rings = (geom.coordinates as number[][][]).map(closeRing);
    return { type: "Polygon", coordinates: rings };
  }
  if (geom.type === "MultiPolygon") {
    const polys = (geom.coordinates as number[][][][]).map((poly) => poly.map(closeRing));
    return { type: "MultiPolygon", coordinates: polys };
  }
  const linePts = (geom.coordinates as number[][]).map((pt) => [Number(pt[0]), Number(pt[1])]);
  return { type: "LineString", coordinates: linePts };
}

function extractCoordsAndBounds(geom: GeoJsonGeometry): {
  mode: DrawGeomMode;
  vertices: [number, number][];
  imported: GeoJsonGeometry | null;
  bounds: [[number, number], [number, number]] | null;
} {
  const allPts: [number, number][] = [];
  if (geom.type === "Polygon") {
    const rings = geom.coordinates as number[][][];
    const outer = (rings[0] ?? []).map((p) => [Number(p[0]), Number(p[1])] as [number, number]);
    allPts.push(...outer);
    const trimmed =
      outer.length >= 2 &&
      outer[0][0] === outer[outer.length - 1][0] &&
      outer[0][1] === outer[outer.length - 1][1]
        ? outer.slice(0, -1)
        : outer;
    return {
      mode: "Polygon",
      vertices: trimmed,
      imported: null,
      bounds: computeBounds(allPts),
    };
  }
  if (geom.type === "LineString") {
    const pts = (geom.coordinates as number[][]).map((p) => [Number(p[0]), Number(p[1])] as [number, number]);
    allPts.push(...pts);
    return {
      mode: "LineString",
      vertices: pts,
      imported: null,
      bounds: computeBounds(allPts),
    };
  }
  const polys = geom.coordinates as number[][][][];
  for (const poly of polys) {
    for (const ring of poly) {
      for (const p of ring) {
        allPts.push([Number(p[0]), Number(p[1])]);
      }
    }
  }
  return {
    mode: "Polygon",
    vertices: [],
    imported: geom,
    bounds: computeBounds(allPts),
  };
}

function computeBounds(pts: [number, number][]): [[number, number], [number, number]] | null {
  if (pts.length === 0) return null;
  let minLon = pts[0][0];
  let maxLon = pts[0][0];
  let minLat = pts[0][1];
  let maxLat = pts[0][1];
  for (const [lon, lat] of pts) {
    if (lon < minLon) minLon = lon;
    if (lon > maxLon) maxLon = lon;
    if (lat < minLat) minLat = lat;
    if (lat > maxLat) maxLat = lat;
  }
  return [
    [minLon, minLat],
    [maxLon, maxLat],
  ];
}

export function SectorsView({ sectors, onChanged }: SectorsViewProps) {
  const mapHostRef = useRef<HTMLDivElement | null>(null);
  const mapRef = useRef<MapLibreMap | null>(null);
  const editorRef = useRef<HTMLDivElement | null>(null);

  const [editingSector, setEditingSector] = useState<SectorAnalytics | null>(null);
  const [drawMode, setDrawMode] = useState<DrawGeomMode>("Polygon");
  const [vertices, setVertices] = useState<[number, number][]>([]);
  const [importedGeom, setImportedGeom] = useState<GeoJsonGeometry | null>(null);

  const [code, setCode] = useState("");
  const [name, setName] = useState("");
  const [locality, setLocality] = useState("");
  const [zoneType, setZoneType] = useState<ZoneType>("urban");
  const [routeBufferM, setRouteBufferM] = useState(30);
  const [requireManualPin, setRequireManualPin] = useState(false);

  const [searchQuery, setSearchQuery] = useState("");
  const [zoneFilter, setZoneFilter] = useState<"" | ZoneType>("");
  const [submitting, setSubmitting] = useState(false);
  const [inegiScope, setInegiScope] = useState<InegiImportScope>("all");
  const [onlyPopulated, setOnlyPopulated] = useState(false);
  const [importingInegi, setImportingInegi] = useState(false);
  const [importingBulkGeoJson, setImportingBulkGeoJson] = useState(false);
  const [officialColonias, setOfficialColonias] = useState<ColoniaReferenceItem[]>([]);
  const [activeTemplate, setActiveTemplate] = useState<ActiveSurveyTemplate | null>(null);
  const [opsOpen, setOpsOpen] = useState(false);
  const [bulkZone, setBulkZone] = useState<"" | ZoneType>("urban");
  const [bulkBufferM, setBulkBufferM] = useState(30);
  const [bulkIntervalS, setBulkIntervalS] = useState(3);
  const [bulkDistanceM, setBulkDistanceM] = useState(4);
  const [bulkRequirePin, setBulkRequirePin] = useState(false);
  const [applyingBulkConfig, setApplyingBulkConfig] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    void gisApi
      .listOfficialColonias()
      .then((items) => {
        if (active) setOfficialColonias(items);
      })
      .catch(() => {
        // catálogo de autocompletado opcional
      });
    void gisApi
      .getActiveTemplate()
      .then((tpl) => {
        if (active) setActiveTemplate(tpl);
      })
      .catch(() => {
        // vista previa de plantilla opcional
      });
    return () => {
      active = false;
    };
  }, []);

  const filteredSectors = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return sectors.filter((sec) => {
      if (zoneFilter && sec.zone_type !== zoneFilter) return false;
      if (!q) return true;
      return (
        sec.code.toLowerCase().includes(q) ||
        sec.name.toLowerCase().includes(q) ||
        (sec.locality ?? "").toLowerCase().includes(q)
      );
    });
  }, [sectors, searchQuery, zoneFilter]);

  const maxAnimals = useMemo(
    () => Math.max(1, ...sectors.map((s) => s.total_animals)),
    [sectors],
  );

  const buildPreviewFeatureCollection = (
    pts: [number, number][],
    geomType: DrawGeomMode,
    externalGeom: GeoJsonGeometry | null,
  ): GeoJSON.FeatureCollection => {
    if (externalGeom) {
      return {
        type: "FeatureCollection",
        features: [
          {
            type: "Feature",
            geometry: externalGeom as unknown as GeoJSON.Geometry,
            properties: {},
          },
        ],
      };
    }
    const features: GeoJSON.Feature[] = pts.map((pt) => ({
      type: "Feature",
      geometry: { type: "Point", coordinates: pt },
      properties: {},
    }));
    if (geomType === "LineString" && pts.length >= 2) {
      features.push({
        type: "Feature",
        geometry: { type: "LineString", coordinates: pts },
        properties: {},
      });
    } else if (geomType === "Polygon" && pts.length >= 3) {
      features.push({
        type: "Feature",
        geometry: { type: "Polygon", coordinates: [[...pts, pts[0]]] },
        properties: {},
      });
    } else if (pts.length >= 2) {
      features.push({
        type: "Feature",
        geometry: { type: "LineString", coordinates: pts },
        properties: {},
      });
    }
    return { type: "FeatureCollection", features };
  };

  useEffect(() => {
    const host = mapHostRef.current;
    if (!host) return;
    ensurePmTilesProtocol();
    const map = new maplibregl.Map({
      container: host,
      style: buildAltamiraBaseStyle("local_pmtiles"),
      center: ALTAMIRA_CENTER,
      zoom: 12.8,
      minZoom: 9.5,
      maxZoom: 19,
      maxBounds: ALTAMIRA_MAX_BOUNDS,
    });
    map.addControl(new maplibregl.NavigationControl(), "top-right");

    map.on("style.load", () => {
      map.addSource("existing-sectors", {
        type: "geojson",
        data: {
          type: "FeatureCollection",
          features: sectors.map((s) => ({
            type: "Feature",
            geometry: s.geom as unknown as GeoJSON.Geometry,
            properties: { code: s.code, name: s.name, locality: s.locality ?? "" },
          })),
        },
      });
      map.addLayer({
        id: "existing-sectors-fill",
        type: "fill",
        source: "existing-sectors",
        paint: { "fill-color": "#00757a", "fill-opacity": 0.14 },
      });
      map.addLayer({
        id: "existing-sectors-line",
        type: "line",
        source: "existing-sectors",
        paint: { "line-color": "#00757a", "line-width": 2 },
      });
      map.addLayer({
        id: "existing-sectors-labels",
        type: "symbol",
        source: "existing-sectors",
        minzoom: 12.2,
        layout: {
          "text-field": ["get", "name"],
          "text-font": ["Noto Sans Bold"],
          "text-size": 11,
          "text-max-width": 12,
        },
        paint: {
          "text-color": "#0f172a",
          "text-halo-color": "#ffffff",
          "text-halo-width": 1.5,
        },
      });

      map.addSource("draw-preview", {
        type: "geojson",
        data: buildPreviewFeatureCollection(vertices, drawMode, importedGeom),
      });
      map.addLayer({
        id: "draw-preview-fill",
        type: "fill",
        source: "draw-preview",
        filter: ["==", ["geometry-type"], "Polygon"],
        paint: { "fill-color": "#b3282d", "fill-opacity": 0.28 },
      });
      map.addLayer({
        id: "draw-preview-line",
        type: "line",
        source: "draw-preview",
        paint: { "line-color": "#6d1a2e", "line-width": 3 },
      });
      map.addLayer({
        id: "draw-preview-pts",
        type: "circle",
        source: "draw-preview",
        filter: ["==", ["geometry-type"], "Point"],
        paint: {
          "circle-radius": 6,
          "circle-color": "#d4a017",
          "circle-stroke-color": "#ffffff",
          "circle-stroke-width": 2,
        },
      });
    });

    map.on("click", (e) => {
      const nextPt: [number, number] = [Number(e.lngLat.lng.toFixed(6)), Number(e.lngLat.lat.toFixed(6))];
      setImportedGeom(null);
      setVertices((prev) => {
        const last = prev[prev.length - 1];
        if (last && Math.abs(last[0] - nextPt[0]) < 1e-7 && Math.abs(last[1] - nextPt[1]) < 1e-7) {
          return prev;
        }
        return [...prev, nextPt];
      });
    });

    map.getCanvas().style.cursor = "crosshair";
    mapRef.current = map;
    return () => {
      map.remove();
      mapRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const map = mapRef.current;
    if (!map || !map.isStyleLoaded()) return;
    const existingSrc = map.getSource("existing-sectors") as GeoJSONSource | undefined;
    existingSrc?.setData({
      type: "FeatureCollection",
      features: sectors
        .filter((s) => s.id !== editingSector?.id)
        .map((s) => ({
          type: "Feature",
          geometry: s.geom as unknown as GeoJSON.Geometry,
          properties: { code: s.code, name: s.name, locality: s.locality ?? "" },
        })),
    });
    const drawSrc = map.getSource("draw-preview") as GeoJSONSource | undefined;
    drawSrc?.setData(buildPreviewFeatureCollection(vertices, drawMode, importedGeom));
  }, [sectors, editingSector, vertices, drawMode, importedGeom]);

  const startEditing = (sec: SectorAnalytics) => {
    setError(null);
    setEditingSector(sec);
    setCode(sec.code);
    setName(sec.name);
    setLocality(sec.locality ?? "");
    setZoneType(sec.zone_type);
    setRouteBufferM(sec.route_buffer_m);
    setRequireManualPin(sec.require_manual_pin);

    const parsed = extractCoordsAndBounds(sec.geom);
    setDrawMode(parsed.mode);
    setVertices(parsed.vertices);
    setImportedGeom(parsed.imported);
    setNotice(
      `Editando ${sec.code} · ${sec.name}. Haz clic en el mapa para añadir puntos, pulsa Limpiar para redibujar o ajusta los datos.`,
    );

    if (parsed.bounds && mapRef.current) {
      mapRef.current.fitBounds(parsed.bounds, { padding: 60, maxZoom: 16, duration: 500 });
    }
    editorRef.current?.scrollIntoView({ behavior: "smooth", block: "start" });
  };

  const resetForm = () => {
    setEditingSector(null);
    setCode("");
    setName("");
    setLocality("");
    setZoneType("urban");
    setRouteBufferM(30);
    setRequireManualPin(false);
    setDrawMode("Polygon");
    setVertices([]);
    setImportedGeom(null);
  };

  const handleImportGeoJson = async (file: File | null) => {
    if (!file) return;
    setError(null);
    try {
      const text = await file.text();
      const parsed = JSON.parse(text) as {
        type?: string;
        geometry?: GeoJsonGeometry;
        features?: Array<{ geometry?: GeoJsonGeometry; properties?: Record<string, unknown> }>;
      };
      let geom: GeoJsonGeometry | null = null;
      if (parsed.type === "FeatureCollection" && parsed.features?.length) {
        const first = parsed.features[0];
        geom = first.geometry ?? null;
        if (first.properties?.name && !name) setName(String(first.properties.name));
        if (first.properties?.code && !code) setCode(sanitizeSectorCode(String(first.properties.code)));
      } else if (parsed.type === "Feature" && parsed.geometry) {
        geom = parsed.geometry;
      } else if (parsed.type === "Polygon" || parsed.type === "MultiPolygon" || parsed.type === "LineString") {
        geom = parsed as unknown as GeoJsonGeometry;
      }
      if (!geom || !["Polygon", "MultiPolygon", "LineString"].includes(geom.type)) {
        throw new Error("El archivo debe contener un Polygon, MultiPolygon o LineString válido.");
      }
      const normalizedGeom = normalizeImportedGeometry(geom);
      setVertices([]);
      setImportedGeom(normalizedGeom);
      setNotice(`Geometría ${normalizedGeom.type} cargada desde ${file.name}`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo leer el archivo GeoJSON.");
    }
  };

  const resolveGeometry = (): GeoJsonGeometry | null => {
    if (importedGeom) return importedGeom;
    if (drawMode === "Polygon") {
      if (vertices.length < 3) return null;
      return {
        type: "Polygon",
        coordinates: [[...vertices, vertices[0]]],
      };
    }
    if (vertices.length < 2) return null;
    return {
      type: "LineString",
      coordinates: vertices,
    };
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setNotice(null);

    const cleanCode = sanitizeSectorCode(code).replace(/^[-_]+|[-_]+$/g, "");
    const cleanName = name.trim();
    const safeBuffer = Number.isFinite(routeBufferM) ? Math.min(500, Math.max(0, routeBufferM)) : 30;

    if (!editingSector) {
      if (cleanCode.length < 2 || !/^[A-Za-z0-9_-]{2,64}$/.test(cleanCode)) {
        setError("El código debe tener al menos 2 caracteres válidos (letras, números, '-' o '_', sin espacios).");
        return;
      }
    }
    if (cleanName.length < 2) {
      setError("El nombre de la colonia o ruta debe tener al menos 2 caracteres.");
      return;
    }

    const rawGeom = resolveGeometry();
    if (!rawGeom) {
      setError(
        drawMode === "Polygon"
          ? "Dibuja al menos 3 puntos en el mapa de Altamira o importa un GeoJSON."
          : "Dibuja al menos 2 puntos para trazar la ruta o importa un GeoJSON.",
      );
      return;
    }
    const geom = normalizeImportedGeometry(rawGeom);

    setSubmitting(true);
    try {
      if (editingSector) {
        const updated = await gisApi.updateSector(editingSector.id, {
          name: cleanName,
          zone_type: zoneType,
          locality: locality.trim() || null,
          geom,
          route_buffer_m: safeBuffer,
          gps_min_interval_s: zoneType === "rural" ? 5 : 3,
          gps_min_distance_m: zoneType === "rural" ? 8 : 4,
          require_manual_pin: requireManualPin,
        });
        resetForm();
        setNotice(`Cambios guardados en ${updated.code} · ${updated.name}. Los dispositivos verán la ruta actualizada al refrescar.`);
        onChanged();
      } else {
        const created = await gisApi.createSector({
          code: cleanCode,
          name: cleanName,
          zone_type: zoneType,
          locality: locality.trim() || null,
          geom,
          route_buffer_m: safeBuffer,
          gps_min_interval_s: zoneType === "rural" ? 5 : 3,
          gps_min_distance_m: zoneType === "rural" ? 8 : 4,
          require_manual_pin: requireManualPin,
          max_sighting_distance_m: 120,
          can_repeat: true,
          create_package: true,
        });
        resetForm();
        setNotice(`Colonia/sector ${created.code} guardado y publicado para los brigadistas.`);
        onChanged();
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Error al guardar el sector.");
    } finally {
      setSubmitting(false);
    }
  };

  const handleDelete = async (sector: SectorAnalytics) => {
    setError(null);
    setNotice(null);
    const hasSessions = sector.total_sessions > 0;
    const confirmMsg = hasSessions
      ? `El sector ${sector.code} (${sector.name}) tiene ${sector.total_sessions} recorrido(s) y ${sector.total_animals} avistamiento(s) registrados.\n\n¿Confirmas eliminarlo junto con todos sus datos asociados?`
      : `¿Eliminar el sector ${sector.code} (${sector.name})?`;
    if (!window.confirm(confirmMsg)) {
      return;
    }

    try {
      await gisApi.deleteSector(sector.id, hasSessions);
      if (editingSector?.id === sector.id) {
        resetForm();
      }
      setNotice(`Sector ${sector.code} eliminado.`);
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo eliminar el sector.");
    }
  };

  const handleSectorExport = (format: "geojson" | "excel", sector?: SectorAnalytics) => {
    setError(null);
    const filter = sector ? { sector_id: sector.id } : undefined;
    const prefix = sector ? sector.code.toLowerCase() : "altamira_completo";
    const path = format === "geojson" ? gisApi.geoJsonExportPath(filter) : gisApi.excelExportPath(filter);
    const ext = format === "geojson" ? "geojson" : "xlsx";
    void gisApi
      .downloadAuthorizedFile(path, `dbacenso_${prefix}.${ext}`)
      .catch((err) => setError(err instanceof Error ? err.message : "Error descargando reporte."));
  };

  const handleSectorsCatalogDownload = () => {
    setError(null);
    const suffix = zoneFilter ? `_${zoneFilter}` : "";
    void gisApi
      .downloadAuthorizedFile(
        gisApi.sectorsCatalogGeoJsonPath(zoneFilter),
        `dbacenso_altamira_sectores${suffix}_qgis.geojson`,
      )
      .catch((err) => setError(err instanceof Error ? err.message : "Error descargando polígonos QGIS."));
  };

  const handleBulkConfigApply = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setApplyingBulkConfig(true);
    try {
      const res = await gisApi.bulkUpdateSectorConfig({
        zone_type: bulkZone || null,
        route_buffer_m: Math.min(500, Math.max(0, Number(bulkBufferM) || 0)),
        gps_min_interval_s: Math.min(300, Math.max(1, Number(bulkIntervalS) || 3)),
        gps_min_distance_m: Math.min(500, Math.max(0, Number(bulkDistanceM) || 0)),
        require_manual_pin: bulkRequirePin,
      });
      setNotice(
        `Parámetros GPS aplicados a ${res.updated_sectors} sectores (${res.updated_packages} paquetes actualizados para brigadas).`,
      );
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo aplicar el ajuste masivo por zona.");
    } finally {
      setApplyingBulkConfig(false);
    }
  };

  const handleImportInegi = async () => {
    setError(null);
    setNotice(null);
    setImportingInegi(true);
    try {
      const res = await gisApi.importInegiSectors({
        scope: inegiScope,
        only_populated: onlyPopulated,
        create_packages: true,
        update_existing: true,
      });
      setNotice(
        `INEGI Altamira (28003): ${res.created_count} sectores creados y publicados · ${res.skipped_count} omitidos/existentes · ${res.invalid_count} con error.`,
      );
      if (res.errors.length > 0) {
        setError(`Algunos registros no pudieron importarse: ${res.errors.slice(0, 3).join(" | ")}`);
      }
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudieron cargar los sectores desde INEGI.");
    } finally {
      setImportingInegi(false);
    }
  };

  const handleBulkGeoJsonUpload = async (file: File | null) => {
    if (!file) return;
    setError(null);
    setNotice(null);
    setImportingBulkGeoJson(true);
    try {
      const text = await file.text();
      const parsed = JSON.parse(text) as unknown;
      const res = await gisApi.importBulkGeoJson({
        feature_collection: parsed,
        default_zone_type: "urban",
        code_prefix: "COL",
        route_buffer_m: 30,
        create_packages: true,
      });
      setNotice(
        `GeoJSON masivo (${file.name}): ${res.created_count} sectores creados · ${res.skipped_count} duplicados · ${res.invalid_count} inválidos.`,
      );
      if (res.errors.length > 0) {
        setError(`Advertencias de importación: ${res.errors.slice(0, 3).join(" | ")}`);
      }
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo importar el FeatureCollection GeoJSON.");
    } finally {
      setImportingBulkGeoJson(false);
    }
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
      {error && <div className="error-banner">{error}</div>}
      {notice && <div className="info-banner">{notice}</div>}

      <div className="panel">
        <div className="panel-header">
          <div>
            <h2 className="panel-title">
              <Sparkles size={17} /> Carga Automática de Sectores · Altamira (INEGI 28003)
            </h2>
            <p style={{ margin: "4px 0 0", fontSize: "0.82rem", color: "var(--muted)" }}>
              Genera automáticamente la malla oficial de AGEBs urbanas (Altamira, Miramar, Cuauhtémoc) y zonas rurales con ejidos desde WSCATGEO INEGI, o sube un GeoJSON con múltiples colonias.
            </p>
          </div>
          <label className="btn" style={{ cursor: importingBulkGeoJson ? "wait" : "pointer" }}>
            <Upload size={15} /> {importingBulkGeoJson ? "Importando GeoJSON..." : "Importar GeoJSON Masivo (Varias Colonias)"}
            <input
              type="file"
              accept=".geojson,.json"
              disabled={importingBulkGeoJson}
              style={{ display: "none" }}
              onChange={(e) => {
                const file = e.target.files?.[0] ?? null;
                e.target.value = "";
                void handleBulkGeoJsonUpload(file);
              }}
            />
          </label>
        </div>

        <div className="toolbar" style={{ marginTop: 10 }}>
          <div className="field" style={{ minWidth: 280, flex: 1 }}>
            <label>Cobertura oficial INEGI a importar</label>
            <select
              value={inegiScope}
              onChange={(e) => setInegiScope(e.target.value as InegiImportScope)}
              disabled={importingInegi}
            >
              <option value="all">Todo Altamira (177 Urbanas + 17 Rurales)</option>
              <option value="urban">Solo AGEBs Urbanas (Altamira / Miramar / Cuauhtémoc)</option>
              <option value="rural">Solo AGEBs Rurales (Ejidos)</option>
            </select>
          </div>

          <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: "0.84rem", fontWeight: 700 }}>
            <input
              type="checkbox"
              checked={onlyPopulated}
              onChange={(e) => setOnlyPopulated(e.target.checked)}
              disabled={importingInegi}
            />
            Omitir zonas deshabitadas (0 hab.)
          </label>

          <button
            type="button"
            className="btn btn-primary"
            disabled={importingInegi}
            onClick={() => void handleImportInegi()}
          >
            <Sparkles size={15} /> {importingInegi ? "Cargando catálogo INEGI..." : "Cargar Sectores Oficiales INEGI"}
          </button>
        </div>
      </div>

      <div className="panel">
        <div className="panel-header">
          <div>
            <h2 className="panel-title">
              <SlidersHorizontal size={17} /> Ajuste Operativo por Zona y Plantilla Activa de Encuesta
            </h2>
            <p style={{ margin: "4px 0 0", fontSize: "0.82rem", color: "var(--muted)" }}>
              Calibra tolerancias GPS/ruta por zona y verifica la plantilla congelada ({activeTemplate ? `${activeTemplate.slug} v${activeTemplate.version}` : "dba_urbano_rural"}).
            </p>
          </div>
          <button type="button" className="btn btn-sm" onClick={() => setOpsOpen((prev) => !prev)}>
            {opsOpen ? "Ocultar panel" : "Abrir ajuste y plantilla"}
          </button>
        </div>

        {opsOpen && (
          <div className="split-grid" style={{ marginTop: 12 }}>
            <form
              onSubmit={(e) => void handleBulkConfigApply(e)}
              style={{
                display: "flex",
                flexDirection: "column",
                gap: 10,
                padding: 12,
                borderRadius: 10,
                border: "1px solid var(--border)",
                background: "rgba(255,255,255,0.65)",
              }}
            >
              <strong style={{ fontSize: "0.9rem" }}>Calibración Masiva GPS por Zona</strong>
              <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 10 }}>
                <div className="field">
                  <label>Zona objetivo</label>
                  <select
                    value={bulkZone}
                    onChange={(e) => {
                      const nextZone = e.target.value as "" | ZoneType;
                      setBulkZone(nextZone);
                      if (nextZone === "rural") {
                        setBulkBufferM(45);
                        setBulkIntervalS(5);
                        setBulkDistanceM(8);
                        setBulkRequirePin(true);
                      } else if (nextZone === "urban" || nextZone === "periurban") {
                        setBulkBufferM(30);
                        setBulkIntervalS(3);
                        setBulkDistanceM(4);
                        setBulkRequirePin(false);
                      }
                    }}
                  >
                    <option value="urban">Urbano (Colonias)</option>
                    <option value="periurban">Periurbano</option>
                    <option value="rural">Rural (Ejidos)</option>
                    <option value="">Todas las zonas</option>
                  </select>
                </div>
                <div className="field">
                  <label>Buffer polígono GPS (m)</label>
                  <input
                    type="number"
                    min={0}
                    max={500}
                    value={bulkBufferM}
                    onChange={(e) => setBulkBufferM(Number(e.target.value))}
                  />
                </div>
                <div className="field">
                  <label>Frecuencia GPS (s)</label>
                  <input
                    type="number"
                    min={1}
                    max={300}
                    value={bulkIntervalS}
                    onChange={(e) => setBulkIntervalS(Number(e.target.value))}
                  />
                </div>
                <div className="field">
                  <label>Distancia mínima GPS (m)</label>
                  <input
                    type="number"
                    min={0}
                    max={500}
                    step={0.5}
                    value={bulkDistanceM}
                    onChange={(e) => setBulkDistanceM(Number(e.target.value))}
                  />
                </div>
              </div>
              <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: "0.84rem", fontWeight: 700 }}>
                <input
                  type="checkbox"
                  checked={bulkRequirePin}
                  onChange={(e) => setBulkRequirePin(e.target.checked)}
                />
                Exigir ajuste manual de pin en mapa para esta zona
              </label>
              <button type="submit" className="btn btn-primary" disabled={applyingBulkConfig}>
                <SlidersHorizontal size={15} /> {applyingBulkConfig ? "Aplicando..." : "Aplicar a Zona Seleccionada"}
              </button>
            </form>

            <div
              style={{
                display: "flex",
                flexDirection: "column",
                gap: 8,
                padding: 12,
                borderRadius: 10,
                border: "1px solid var(--border)",
                background: "rgba(255,255,255,0.65)",
              }}
            >
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
                <strong style={{ display: "inline-flex", alignItems: "center", gap: 6, fontSize: "0.9rem" }}>
                  <ClipboardCheck size={16} /> {activeTemplate ? activeTemplate.title : "Plantilla de Encuesta"}
                </strong>
                {activeTemplate && (
                  <span className="badge badge-urban">
                    {activeTemplate.slug} · v{activeTemplate.version}
                  </span>
                )}
              </div>
              {activeTemplate ? (
                <>
                  <div style={{ fontSize: "0.75rem", color: "var(--muted)" }}>
                    SHA-256: <code>{activeTemplate.schema_sha256.slice(0, 16)}…</code> · {activeTemplate.question_count} preguntas
                  </div>
                  <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 220, overflowY: "auto" }}>
                    {activeTemplate.questions.map((q) => (
                      <div
                        key={q.id}
                        style={{
                          fontSize: "0.8rem",
                          padding: "6px 8px",
                          borderRadius: 8,
                          border: "1px solid var(--border)",
                          background: "#ffffff",
                        }}
                      >
                        <div style={{ display: "flex", justifyContent: "space-between", gap: 6 }}>
                          <strong>
                            {q.order}. {q.title}
                          </strong>
                          <span style={{ fontSize: "0.72rem", color: "var(--muted)" }}>
                            {q.auto_advance ? "1-Toque" : "Multi"}
                            {q.visible_if ? ` · if (${q.visible_if})` : ""}
                          </span>
                        </div>
                        {q.options && q.options.length > 0 && (
                          <div style={{ fontSize: "0.74rem", color: "var(--muted)", marginTop: 2 }}>
                            {q.options.map((o) => o.label).join(" · ")}
                          </div>
                        )}
                      </div>
                    ))}
                  </div>
                </>
              ) : (
                <div style={{ fontSize: "0.82rem", color: "var(--muted)" }}>
                  Cargando esquema de encuesta activo...
                </div>
              )}
            </div>
          </div>
        )}
      </div>

      <div className="panel">
        <div className="panel-header">
          <h2 className="panel-title">Cobertura y Exportación Directa por Colonia ({filteredSectors.length})</h2>
          <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            <button type="button" className="btn" onClick={handleSectorsCatalogDownload}>
              <Download size={15} /> Polígonos QGIS (.geojson)
            </button>
            <button type="button" className="btn" onClick={() => handleSectorExport("geojson")}>
              <Download size={15} /> Avistamientos GeoJSON
            </button>
            <button type="button" className="btn btn-primary" onClick={() => handleSectorExport("excel")}>
              <FileSpreadsheet size={15} /> Excel Completo (.xlsx)
            </button>
          </div>
        </div>

        <div className="toolbar" style={{ marginBottom: 12 }}>
          <div className="field" style={{ flex: 1, minWidth: 220 }}>
            <label>Buscar colonia, código o localidad</label>
            <div style={{ position: "relative" }}>
              <Search
                size={15}
                style={{ position: "absolute", left: 10, top: 10, color: "var(--muted)" }}
              />
              <input
                style={{ width: "100%", paddingLeft: 32 }}
                placeholder="Ej. URB-01, Centro, Santa Elena..."
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
              />
            </div>
          </div>

          <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
            {(
              [
                { id: "", label: "Todas" },
                { id: "urban", label: "Urbano" },
                { id: "periurban", label: "Periurbano" },
                { id: "rural", label: "Rural" },
              ] as const
            ).map((opt) => (
              <button
                key={opt.id || "all"}
                type="button"
                className={`btn ${zoneFilter === opt.id ? "btn-primary" : ""}`}
                onClick={() => setZoneFilter(opt.id)}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        <div className="table-wrap" style={{ maxHeight: 460, overflowY: "auto" }}>
          <table>
            <thead>
              <tr>
                <th>Código</th>
                <th>Colonia / Ruta</th>
                <th>Zona</th>
                <th>Cobertura (Censo)</th>
                <th>Anim / km²</th>
                <th>Km GPS</th>
                <th>Exportar 1 Clic</th>
                <th>Gestión</th>
              </tr>
            </thead>
            <tbody>
              {filteredSectors.map((sec) => {
                const ratioPct = Math.round((sec.total_animals / maxAnimals) * 100);
                return (
                  <tr key={sec.id}>
                    <td><strong>{sec.code}</strong></td>
                    <td>
                      <div><strong>{sec.name}</strong></div>
                      {sec.locality && <div style={{ fontSize: "0.75rem", color: "var(--muted)" }}>{sec.locality}</div>}
                    </td>
                    <td><span className={`badge badge-${sec.zone_type}`}>{sec.zone_type}</span></td>
                    <td>
                      <span className="coverage-bar-track">
                        <span className="coverage-bar-fill" style={{ width: `${ratioPct}%` }} />
                      </span>
                      <strong>{sec.total_animals}</strong> ({sec.total_dogs}P / {sec.total_cats}G)
                    </td>
                    <td><strong>{sec.animals_per_km2}</strong></td>
                    <td>{sec.total_km_surveyed.toFixed(2)} km</td>
                    <td>
                      <div style={{ display: "flex", gap: 6 }}>
                        <button
                          type="button"
                          className="btn btn-sm"
                          onClick={() => handleSectorExport("geojson", sec)}
                        >
                          <Download size={13} /> GeoJSON
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-primary"
                          onClick={() => handleSectorExport("excel", sec)}
                        >
                          <FileSpreadsheet size={13} /> Excel
                        </button>
                      </div>
                    </td>
                    <td>
                      <div style={{ display: "flex", gap: 6 }}>
                        <button
                          type="button"
                          className="btn btn-sm"
                          onClick={() => startEditing(sec)}
                        >
                          <Pencil size={13} /> Editar
                        </button>
                        <button
                          type="button"
                          className="btn btn-sm btn-danger"
                          title={
                            sec.total_sessions > 0
                              ? "Eliminar sector (incluye recorridos)"
                              : "Eliminar sector"
                          }
                          onClick={() => void handleDelete(sec)}
                        >
                          <Trash2 size={13} />
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>

      <div ref={editorRef} className="split-grid">
        <div className="panel">
          <div className="panel-header">
            <h2 className="panel-title">
              {editingSector
                ? `Editando Geometría · ${editingSector.code}`
                : "Dibujar Nueva Colonia o Subir GeoJSON (Altamira)"}
            </h2>
            <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
              <button
                type="button"
                className="btn btn-sm"
                onClick={() => setVertices((prev) => prev.slice(0, -1))}
                disabled={vertices.length === 0}
              >
                <Undo2 size={14} /> Deshacer
              </button>
              <button
                type="button"
                className="btn btn-sm"
                onClick={() => {
                  setVertices([]);
                  setImportedGeom(null);
                }}
              >
                Limpiar
              </button>
              <label className="btn btn-sm" style={{ cursor: "pointer" }}>
                <Upload size={14} /> Subir GeoJSON
                <input
                  type="file"
                  accept=".geojson,.json"
                  style={{ display: "none" }}
                  onChange={(e) => void handleImportGeoJson(e.target.files?.[0] ?? null)}
                />
              </label>
            </div>
          </div>

          <p style={{ margin: "0 0 10px", fontSize: "0.82rem", color: "var(--muted)" }}>
            Haz clic sobre el mapa de Altamira para agregar vértices ({vertices.length} puntos marcados
            {importedGeom ? ` · GeoJSON cargado (${importedGeom.type})` : ""}).
          </p>

          <div className="map-container">
            <div ref={mapHostRef} className="map-canvas" />
          </div>
        </div>

        <form className="panel" onSubmit={(e) => void handleSubmit(e)} style={{ display: "flex", flexDirection: "column", gap: 12 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <h3 className="panel-title">
              {editingSector ? <Pencil size={17} /> : <MapPinPlus size={18} />}
              {editingSector ? `Editar ${editingSector.code}` : "Alta de Sector / Colonia"}
            </h3>
            {editingSector && (
              <button type="button" className="btn btn-sm" onClick={resetForm}>
                <X size={14} /> Cancelar
              </button>
            )}
          </div>

          <div className="field">
            <label>Geometría a dibujar</label>
            <select
              value={drawMode}
              onChange={(e) => {
                setDrawMode(e.target.value as DrawGeomMode);
                setImportedGeom(null);
              }}
            >
              <option value="Polygon">Polígono de Colonia (Urbano / Periurbano)</option>
              <option value="LineString">Ruta / Camino (Zona Rural)</option>
            </select>
          </div>

          <div className="field">
            <label>Código único</label>
            <input
              required
              minLength={2}
              maxLength={64}
              disabled={editingSector !== null}
              placeholder="Ej. URB-12"
              value={code}
              onChange={(e) => setCode(sanitizeSectorCode(e.target.value))}
            />
            <small style={{ fontSize: "0.75rem", color: "var(--muted)" }}>
              Solo letras, números, &quot;-&quot; o &quot;_&quot; sin espacios (ej. URB-12).
            </small>
          </div>

          <div className="field">
            <label>Nombre de la colonia o ruta</label>
            <input
              required
              list="altamira-colonias-ref"
              placeholder="Ej. Colonia Tampiquito - Altamira"
              value={name}
              onChange={(e) => setName(e.target.value)}
            />
            <datalist id="altamira-colonias-ref">
              {officialColonias.map((col, idx) => (
                <option key={`${col.cve_loc}-${col.name}-${idx}`} value={`${col.tipo} ${col.name}`}>
                  {col.locality}
                </option>
              ))}
            </datalist>
          </div>

          <div className="field">
            <label>Localidad</label>
            <input
              placeholder="Ej. Altamira Centro / Ejido..."
              value={locality}
              onChange={(e) => setLocality(e.target.value)}
            />
          </div>

          <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 10 }}>
            <div className="field">
              <label>Tipo de zona</label>
              <select value={zoneType} onChange={(e) => setZoneType(e.target.value as ZoneType)}>
                <option value="urban">Urbano</option>
                <option value="periurban">Periurbano</option>
                <option value="rural">Rural</option>
              </select>
            </div>
            <div className="field">
              <label>Buffer ruta GPS (m)</label>
              <input
                type="number"
                min={0}
                max={500}
                value={routeBufferM}
                onChange={(e) => setRouteBufferM(Number(e.target.value))}
              />
            </div>
          </div>

          <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: "0.84rem", fontWeight: 700 }}>
            <input
              type="checkbox"
              checked={requireManualPin}
              onChange={(e) => setRequireManualPin(e.target.checked)}
            />
            Exigir pin manual a distancia en la app móvil
          </label>

          <button type="submit" className="btn btn-primary" disabled={submitting} style={{ marginTop: 6, height: 42 }}>
            {submitting
              ? "Guardando..."
              : editingSector
                ? "Guardar Cambios del Sector"
                : "Guardar Sector y Publicar Paquete"}
          </button>
        </form>
      </div>
    </div>
  );
}
