import maplibregl, { type StyleSpecification } from "maplibre-gl";
import { Protocol } from "pmtiles";
import {
  registerOfflinePmTilesArchive,
  resolvePmTilesUrl,
} from "../campo/services/pmtilesOfflineStore";

export const ALTAMIRA_CENTER: [number, number] = [-97.9369, 22.3958];

export const ALTAMIRA_MAX_BOUNDS: [[number, number], [number, number]] = [
  [-98.55, 22.24],
  [-97.70, 23.02],
];

let protocolInstance: Protocol | null = null;

export function ensurePmTilesProtocol(pmtilesPathOrUrl = "/api/v1/maps/altamira_28003.pmtiles"): void {
  if (!protocolInstance) {
    protocolInstance = new Protocol();
    maplibregl.addProtocol("pmtiles", protocolInstance.tile);
  }
  registerOfflinePmTilesArchive(protocolInstance, resolvePmTilesUrl(pmtilesPathOrUrl));
}

export type BaseMapMode = "local_pmtiles" | "openfreemap";

/**
 * Estilo vectorial para MapLibre GL JS:
 * - "local_pmtiles": lee /api/v1/maps/altamira_28003.pmtiles directo del backend (100% offline).
 * - "openfreemap": vectores OpenFreeMap con etiquetas de calles/colonias de Altamira.
 */
export function buildAltamiraBaseStyle(mode: BaseMapMode): StyleSpecification {
  if (mode === "openfreemap") {
    return {
      version: 8,
      name: "Altamira OpenFreeMap",
      glyphs: "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
      sources: {
        openfreemap: {
          type: "vector",
          url: "https://tiles.openfreemap.org/planet",
          attribution: "© OpenStreetMap contributors",
        },
      },
      layers: [
        { id: "bg", type: "background", paint: { "background-color": "#f1f4f0" } },
        {
          id: "landuse",
          type: "fill",
          source: "openfreemap",
          "source-layer": "landuse",
          paint: { "fill-color": "#e4ebe2", "fill-opacity": 0.7 },
        },
        {
          id: "park",
          type: "fill",
          source: "openfreemap",
          "source-layer": "park",
          paint: { "fill-color": "#d0e6c7", "fill-opacity": 0.8 },
        },
        {
          id: "water",
          type: "fill",
          source: "openfreemap",
          "source-layer": "water",
          paint: { "fill-color": "#a8d3ed" },
        },
        {
          id: "building",
          type: "fill",
          source: "openfreemap",
          "source-layer": "building",
          paint: { "fill-color": "#d8dcd6", "fill-opacity": 0.85 },
        },
        {
          id: "roads-casing",
          type: "line",
          source: "openfreemap",
          "source-layer": "transportation",
          paint: {
            "line-color": "#c0c7cb",
            "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1, 14, 3.5, 18, 10],
          },
        },
        {
          id: "roads-minor",
          type: "line",
          source: "openfreemap",
          "source-layer": "transportation",
          filter: ["!", ["match", ["get", "class"], ["motorway", "trunk", "primary", "secondary"], true, false]],
          paint: {
            "line-color": "#ffffff",
            "line-width": ["interpolate", ["linear"], ["zoom"], 10, 0.5, 14, 2.2, 18, 8],
          },
        },
        {
          id: "roads-major",
          type: "line",
          source: "openfreemap",
          "source-layer": "transportation",
          filter: ["match", ["get", "class"], ["motorway", "trunk", "primary", "secondary"], true, false],
          paint: {
            "line-color": "#f6d38b",
            "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.2, 14, 3.5, 18, 10],
          },
        },
        {
          id: "road-labels",
          type: "symbol",
          source: "openfreemap",
          "source-layer": "transportation_name",
          minzoom: 13.5,
          layout: {
            "symbol-placement": "line",
            "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
            "text-font": ["Noto Sans Regular"],
            "text-size": 11,
          },
          paint: {
            "text-color": "#334155",
            "text-halo-color": "#ffffff",
            "text-halo-width": 1.3,
          },
        },
        {
          id: "place-labels",
          type: "symbol",
          source: "openfreemap",
          "source-layer": "place",
          layout: {
            "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
            "text-font": ["Noto Sans Bold"],
            "text-size": 13,
          },
          paint: {
            "text-color": "#0f172a",
            "text-halo-color": "#ffffff",
            "text-halo-width": 1.5,
          },
        },
      ],
    };
  }

  const apiBase = (import.meta.env.VITE_API_BASE_URL ?? "").trim().replace(/\/$/, "");
  const fallbackOrigin = typeof window !== "undefined" ? window.location.origin : "http://127.0.0.1:8000";
  const mapsOrigin = apiBase || fallbackOrigin;
  return {
    version: 8,
    name: "Altamira PMTiles Local",
    glyphs: "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
    sources: {
      altamira_local: {
        type: "vector",
        url: `pmtiles://${mapsOrigin}/api/v1/maps/altamira_28003.pmtiles`,
        minzoom: 9,
        maxzoom: 15,
        attribution: "© OpenStreetMap contributors",
      },
    },
    layers: [
      { id: "bg", type: "background", paint: { "background-color": "#e9f0ec" } },
      { id: "earth", type: "fill", source: "altamira_local", "source-layer": "earth", paint: { "fill-color": "#f2f4f0" } },
      {
        id: "landcover",
        type: "fill",
        source: "altamira_local",
        "source-layer": "landcover",
        paint: { "fill-color": "#e2ece0", "fill-opacity": 0.65 },
      },
      {
        id: "landuse",
        type: "fill",
        source: "altamira_local",
        "source-layer": "landuse",
        paint: {
          "fill-color": [
            "match",
            ["get", "kind"],
            ["park", "forest", "grass", "recreation_ground", "village_green"],
            "#cce4c3",
            ["industrial", "commercial"],
            "#e8e6e1",
            ["residential"],
            "#eaece8",
            "#e5ebe4",
          ],
          "fill-opacity": 0.85,
        },
      },
      { id: "water", type: "fill", source: "altamira_local", "source-layer": "water", paint: { "fill-color": "#a7d3ec" } },
      {
        id: "buildings",
        type: "fill",
        source: "altamira_local",
        "source-layer": "buildings",
        paint: { "fill-color": "#d6dad3", "fill-outline-color": "#c6ccc3", "fill-opacity": 0.9 },
      },
      {
        id: "roads-casing",
        type: "line",
        source: "altamira_local",
        "source-layer": "roads",
        paint: {
          "line-color": "#b8c0c4",
          "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.0, 14, 4.0, 18, 11.0],
        },
      },
      {
        id: "roads-minor",
        type: "line",
        source: "altamira_local",
        "source-layer": "roads",
        filter: ["!", ["match", ["get", "kind"], ["highway", "major_road"], true, false]],
        paint: {
          "line-color": "#ffffff",
          "line-width": ["interpolate", ["linear"], ["zoom"], 10, 0.5, 14, 2.5, 18, 8.5],
        },
      },
      {
        id: "roads-major",
        type: "line",
        source: "altamira_local",
        "source-layer": "roads",
        filter: ["match", ["get", "kind"], ["highway", "major_road"], true, false],
        paint: {
          "line-color": "#f5d08a",
          "line-width": ["interpolate", ["linear"], ["zoom"], 10, 1.2, 14, 3.8, 18, 11.0],
        },
      },
      {
        id: "boundaries",
        type: "line",
        source: "altamira_local",
        "source-layer": "boundaries",
        paint: { "line-color": "#8d99ae", "line-width": 1.2, "line-dasharray": [3, 2] },
      },
      {
        id: "road-labels",
        type: "symbol",
        source: "altamira_local",
        "source-layer": "roads",
        minzoom: 14,
        layout: {
          "symbol-placement": "line",
          "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
          "text-font": ["Noto Sans Regular"],
          "text-size": 10.5,
        },
        paint: {
          "text-color": "#334155",
          "text-halo-color": "#ffffff",
          "text-halo-width": 1.3,
        },
      },
      {
        id: "place-labels",
        type: "symbol",
        source: "altamira_local",
        "source-layer": "places",
        minzoom: 11,
        layout: {
          "text-field": ["coalesce", ["get", "name:es"], ["get", "name"]],
          "text-font": ["Noto Sans Bold"],
          "text-size": 12.5,
        },
        paint: {
          "text-color": "#0f172a",
          "text-halo-color": "#ffffff",
          "text-halo-width": 1.5,
        },
      },
    ],
  };
}
