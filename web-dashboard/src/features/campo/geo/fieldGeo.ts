import {
  booleanPointInPolygon,
  distance as turfDistance,
  lineString,
  point as turfPoint,
  pointToLineDistance,
  polygonToLine,
} from "@turf/turf";
import type { FieldPackageRecord, FieldTrackPointRecord } from "../types";

export const TRACK_COLOR_ON_ROUTE = "#00875A";
export const TRACK_COLOR_OFF_ROUTE = "#DE350B";
export const MAX_TRACK_ACCURACY_M = 25;
export const MAX_ANCHOR_ACCURACY_M = 150;
export const STATIONARY_SPEED_MPS = 0.4;

const NULL_ISLAND_EPS = 1e-5;
const SPIKE_MIN_DISTANCE_M = 120;
const SPIKE_MAX_SPEED_MPS = 45;
const SEGMENT_GAP_MS = 60_000;

export interface RawGpsFix {
  lat: number;
  lon: number;
  accuracyM: number;
  altitudeM: number | null;
  speedMps: number | null;
  timestampMs: number;
}

export interface RecordedTrackAnchor {
  lat: number;
  lon: number;
  timestampMs: number;
}

export interface TrackFilterDecision {
  validForSightingAnchor: boolean;
  shouldRecordVertex: boolean;
  forceNewSegment: boolean;
  reason?: string;
}

export function isNullIsland(lat: number, lon: number): boolean {
  return Math.abs(lat) < NULL_ISLAND_EPS && Math.abs(lon) < NULL_ISLAND_EPS;
}

export function isValidCoordinate(lat: number, lon: number): boolean {
  return Number.isFinite(lat) && Number.isFinite(lon) && lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
}

export function haversineDistanceMeters(
  lat1: number,
  lon1: number,
  lat2: number,
  lon2: number,
): number {
  return turfDistance(turfPoint([lon1, lat1]), turfPoint([lon2, lat2]), { units: "meters" });
}

/**
 * Filtro cinemático anti-deriva estática para web telemetry:
 * - Descarta (0,0) y coordenadas no finitas por completo.
 * - Descarta accuracy > 25 m del trazo de línea (preserva última ancla válida).
 * - Si velocidad < 0.4 m/s, exige desplazamiento > max(minDistance, accuracy * 1.2).
 * - En movimiento normal, exige >= max(minDistance, accuracy * 0.85).
 */
export function evaluateTrackFixFilter(
  fix: RawGpsFix,
  minDistanceMeters: number,
  lastRecordedVertex: RecordedTrackAnchor | null,
  lastHeartbeatMs: number | null,
): TrackFilterDecision {
  if (!isValidCoordinate(fix.lat, fix.lon) || isNullIsland(fix.lat, fix.lon)) {
    return {
      validForSightingAnchor: false,
      shouldRecordVertex: false,
      forceNewSegment: false,
      reason: "NULL_ISLAND_OR_INVALID",
    };
  }

  if (!Number.isFinite(fix.accuracyM) || fix.accuracyM <= 0 || fix.accuracyM > MAX_ANCHOR_ACCURACY_M) {
    return {
      validForSightingAnchor: false,
      shouldRecordVertex: false,
      forceNewSegment: false,
      reason: "EXTREME_INACCURACY",
    };
  }

  if (fix.accuracyM > MAX_TRACK_ACCURACY_M) {
    return {
      validForSightingAnchor: false,
      shouldRecordVertex: false,
      forceNewSegment: false,
      reason: "ACCURACY_OVER_25M",
    };
  }

  if (!lastRecordedVertex) {
    return {
      validForSightingAnchor: true,
      shouldRecordVertex: true,
      forceNewSegment: true,
    };
  }

  const distM = haversineDistanceMeters(
    lastRecordedVertex.lat,
    lastRecordedVertex.lon,
    fix.lat,
    fix.lon,
  );
  const dtSec = Math.max((fix.timestampMs - lastRecordedVertex.timestampMs) / 1000, 0.5);
  if (distM > SPIKE_MIN_DISTANCE_M && distM / dtSec > SPIKE_MAX_SPEED_MPS) {
    return {
      validForSightingAnchor: false,
      shouldRecordVertex: false,
      forceNewSegment: false,
      reason: "TELEPORTATION_SPIKE",
    };
  }

  const gapDetected =
    lastHeartbeatMs !== null ? fix.timestampMs - lastHeartbeatMs > SEGMENT_GAP_MS : false;

  const isStationary =
    fix.speedMps !== null && Number.isFinite(fix.speedMps) && fix.speedMps >= 0 && fix.speedMps < STATIONARY_SPEED_MPS;

  const safeMin = Math.max(0, Number.isFinite(minDistanceMeters) ? minDistanceMeters : 4);
  const thresholdM = isStationary
    ? Math.max(safeMin, fix.accuracyM * 1.2)
    : Math.max(safeMin, fix.accuracyM * 0.85);

  const passesDisplacement = isStationary ? distM > thresholdM : distM >= thresholdM;

  return {
    validForSightingAnchor: true,
    shouldRecordVertex: passesDisplacement,
    forceNewSegment: gapDetected,
    reason: passesDisplacement ? undefined : isStationary ? "STATIC_DRIFT" : "SUB_THRESHOLD",
  };
}

function pointToSingleOrMultiLineDistanceM(
  pt: GeoJSON.Feature<GeoJSON.Point>,
  geom: GeoJSON.LineString | GeoJSON.MultiLineString,
): number {
  if (geom.type === "LineString") {
    return pointToLineDistance(
      pt,
      { type: "Feature", geometry: geom, properties: {} },
      { units: "meters" },
    );
  }
  let minM = Infinity;
  for (const coords of geom.coordinates) {
    const dist = pointToLineDistance(pt, lineString(coords), { units: "meters" });
    if (dist < minM) minM = dist;
  }
  return minM;
}

function minDistanceToLineOrCollection(
  pt: GeoJSON.Feature<GeoJSON.Point>,
  geom: GeoJSON.Geometry,
): number {
  if (geom.type === "LineString" || geom.type === "MultiLineString") {
    return pointToSingleOrMultiLineDistanceM(pt, geom);
  }
  if (geom.type === "Polygon" || geom.type === "MultiPolygon") {
    const boundary = polygonToLine({ type: "Feature", geometry: geom, properties: {} });
    if (boundary.type === "FeatureCollection") {
      let minM = Infinity;
      for (const f of boundary.features) {
        const d = pointToSingleOrMultiLineDistanceM(pt, f.geometry);
        if (d < minM) minM = d;
      }
      return minM;
    }
    return pointToSingleOrMultiLineDistanceM(pt, boundary.geometry);
  }
  return Infinity;
}

export function evaluateSectorRouteWithTurf(
  sectorGeom: GeoJSON.Geometry,
  lat: number,
  lon: number,
  accuracyM: number,
  bufferMeters: number,
): { onRoute: boolean; distanceOutsideMeters: number } {
  const pt = turfPoint([lon, lat]);
  const tolerance = Math.max(0, bufferMeters) + Math.min(Math.max(accuracyM, 0), 25);

  if (sectorGeom.type === "Polygon" || sectorGeom.type === "MultiPolygon") {
    const polyFeat: GeoJSON.Feature<GeoJSON.Polygon | GeoJSON.MultiPolygon> = {
      type: "Feature",
      geometry: sectorGeom,
      properties: {},
    };
    if (booleanPointInPolygon(pt, polyFeat)) {
      return { onRoute: true, distanceOutsideMeters: 0 };
    }
    const boundaryDist = minDistanceToLineOrCollection(pt, sectorGeom);
    return {
      onRoute: boundaryDist <= tolerance,
      distanceOutsideMeters: Number.isFinite(boundaryDist) ? boundaryDist : 9999,
    };
  }

  if (sectorGeom.type === "LineString" || sectorGeom.type === "MultiLineString") {
    const lineDist = minDistanceToLineOrCollection(pt, sectorGeom);
    return {
      onRoute: lineDist <= tolerance,
      distanceOutsideMeters: Number.isFinite(lineDist) ? lineDist : 9999,
    };
  }

  return { onRoute: true, distanceOutsideMeters: 0 };
}

export function detectNearestSectorPackage(
  packages: FieldPackageRecord[],
  lat: number,
  lon: number,
): { pkg: FieldPackageRecord; inside: boolean; distanceMeters: number } | null {
  if (packages.length === 0 || !isValidCoordinate(lat, lon)) return null;
  let best: { pkg: FieldPackageRecord; inside: boolean; distanceMeters: number } | null = null;

  for (const pkg of packages) {
    const evalRes = evaluateSectorRouteWithTurf(pkg.sector.geom, lat, lon, 0, 0);
    const inside = evalRes.distanceOutsideMeters === 0;
    const dist = evalRes.distanceOutsideMeters;
    if (
      !best ||
      (inside && !best.inside) ||
      (inside === best.inside && dist < best.distanceMeters)
    ) {
      best = { pkg, inside, distanceMeters: dist };
    }
  }
  return best;
}

export function computeTrackDistanceMeters(points: FieldTrackPointRecord[]): number {
  if (points.length < 2) return 0;
  let total = 0;
  for (let i = 1; i < points.length; i++) {
    const cur = points[i];
    if (cur.isNewSegment) continue;
    const prev = points[i - 1];
    total += haversineDistanceMeters(prev.lat, prev.lon, cur.lat, cur.lon);
  }
  return total;
}

export function buildColoredTrackFeatureCollection(
  points: FieldTrackPointRecord[],
): GeoJSON.FeatureCollection {
  if (points.length < 2) {
    return { type: "FeatureCollection", features: [] };
  }

  const features: GeoJSON.Feature<GeoJSON.LineString>[] = [];
  let currentCoords: [number, number][] = [[points[0].lon, points[0].lat]];
  let currentOnRoute = points[0].onRoute;

  for (let i = 1; i < points.length; i++) {
    const pt = points[i];
    const coord: [number, number] = [pt.lon, pt.lat];

    if (pt.isNewSegment) {
      if (currentCoords.length >= 2) {
        features.push(lineString(currentCoords, { on_route: currentOnRoute }));
      }
      currentCoords = [coord];
      currentOnRoute = pt.onRoute;
    } else if (pt.onRoute !== currentOnRoute) {
      currentCoords.push(coord);
      if (currentCoords.length >= 2) {
        features.push(lineString(currentCoords, { on_route: currentOnRoute }));
      }
      currentCoords = [coord];
      currentOnRoute = pt.onRoute;
    } else {
      currentCoords.push(coord);
    }
  }

  if (currentCoords.length >= 2) {
    features.push(lineString(currentCoords, { on_route: currentOnRoute }));
  }

  return { type: "FeatureCollection", features };
}

export function formatDistanceLabel(meters: number): string {
  const safe = Math.max(0, meters);
  if (safe < 1000) return `${Math.round(safe)} m`;
  return `${(safe / 1000).toFixed(2)} km`;
}

export function computeSectorBounds(geom: GeoJSON.Geometry): [[number, number], [number, number]] | null {
  const pts: [number, number][] = [];
  const walk = (coords: unknown): void => {
    if (!Array.isArray(coords) || coords.length === 0) return;
    if (typeof coords[0] === "number" && typeof coords[1] === "number") {
      pts.push([coords[0], coords[1]]);
      return;
    }
    for (const child of coords) {
      walk(child);
    }
  };
  if ("coordinates" in geom) {
    walk(geom.coordinates);
  }
  if (pts.length === 0) return null;
  let minLon = Infinity;
  let minLat = Infinity;
  let maxLon = -Infinity;
  let maxLat = -Infinity;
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

export function computeSectorLabelPointFeature(
  sectorId: string,
  sectorName: string,
  geom: GeoJSON.Geometry,
): GeoJSON.FeatureCollection {
  if (geom.type === "Polygon" || geom.type === "MultiPolygon") {
    const outerRing = geom.type === "Polygon" ? geom.coordinates[0] : geom.coordinates[0]?.[0];
    if (outerRing && outerRing.length > 0) {
      let minLon = Infinity;
      let maxLon = -Infinity;
      let minLat = Infinity;
      let maxLat = -Infinity;
      for (const [lon, lat] of outerRing) {
        if (lon < minLon) minLon = lon;
        if (lon > maxLon) maxLon = lon;
        if (lat < minLat) minLat = lat;
        if (lat > maxLat) maxLat = lat;
      }
      const center: [number, number] = [(minLon + maxLon) / 2, (minLat + maxLat) / 2];
      const polyFeat: GeoJSON.Feature<GeoJSON.Polygon | GeoJSON.MultiPolygon> = {
        type: "Feature",
        geometry: geom,
        properties: {},
      };
      if (booleanPointInPolygon(turfPoint(center), polyFeat)) {
        return {
          type: "FeatureCollection",
          features: [
            {
              type: "Feature",
              geometry: { type: "Point", coordinates: center },
              properties: { id: sectorId, name: sectorName },
            },
          ],
        };
      }
      // Scanline bisector fallback cuando el centroide de caja queda fuera de colonias cóncavas
      const midLat = (minLat + maxLat) / 2;
      const rings = geom.type === "Polygon" ? geom.coordinates : geom.coordinates[0];
      const xs: number[] = [];
      for (const ring of rings) {
        for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
          const [xi, yi] = ring[i];
          const [xj, yj] = ring[j];
          if ((yi <= midLat && yj > midLat) || (yj <= midLat && yi > midLat)) {
            xs.push(xi + ((midLat - yi) * (xj - xi)) / (yj - yi));
          }
        }
      }
      xs.sort((a, b) => a - b);
      const interiorPos: [number, number] =
        xs.length >= 2 ? [(xs[0] + xs[1]) / 2, midLat] : [outerRing[0][0], outerRing[0][1]];
      return {
        type: "FeatureCollection",
        features: [
          {
            type: "Feature",
            geometry: { type: "Point", coordinates: interiorPos },
            properties: { id: sectorId, name: sectorName },
          },
        ],
      };
    }
  }
  const bounds = computeSectorBounds(geom);
  if (!bounds) return { type: "FeatureCollection", features: [] };
  const mid: [number, number] = [
    (bounds[0][0] + bounds[1][0]) / 2,
    (bounds[0][1] + bounds[1][1]) / 2,
  ];
  return {
    type: "FeatureCollection",
    features: [
      {
        type: "Feature",
        geometry: { type: "Point", coordinates: mid },
        properties: { id: sectorId, name: sectorName },
      },
    ],
  };
}
