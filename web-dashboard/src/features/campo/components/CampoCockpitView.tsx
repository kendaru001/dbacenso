import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import maplibregl, { type GeoJSONSource, type Map as MapLibreMap } from "maplibre-gl";
import {
  AlertTriangle,
  Crosshair,
  Flag,
  LocateFixed,
  MapPin,
  PawPrint,
  RotateCcw,
  ShieldAlert,
  ShieldCheck,
  UploadCloud,
  Wifi,
  WifiOff,
} from "lucide-react";
import {
  ALTAMIRA_CENTER,
  ALTAMIRA_MAX_BOUNDS,
  buildAltamiraBaseStyle,
  ensurePmTilesProtocol,
} from "../../map-analytics/altamiraMapStyle";
import { fieldDb } from "../db/fieldDb";
import {
  buildColoredTrackFeatureCollection,
  computeSectorBounds,
  computeSectorLabelPointFeature,
  computeTrackDistanceMeters,
  evaluateSectorRouteWithTurf,
  evaluateTrackFixFilter,
  formatDistanceLabel,
  haversineDistanceMeters,
  TRACK_COLOR_OFF_ROUTE,
  TRACK_COLOR_ON_ROUTE,
  type RecordedTrackAnchor,
} from "../geo/fieldGeo";
import { useScreenWakeLock } from "../hooks/useWakeLock";
import { syncPendingSessions } from "../services/syncQueue";
import type {
  AnswerValue,
  FieldObservationRecord,
  FieldPackageRecord,
  FieldSessionRecord,
  FieldTrackPointRecord,
} from "../types";
import { CampoQuickCaptureSheet } from "./CampoQuickCaptureSheet";

interface CampoCockpitViewProps {
  session: FieldSessionRecord;
  pkg: FieldPackageRecord;
  pendingSyncCount: number;
  isOnline: boolean;
  onSessionFinished: () => Promise<void>;
  onRefreshCounts: () => Promise<void>;
}

const emptyFc: GeoJSON.FeatureCollection = { type: "FeatureCollection", features: [] };

function generateUuidV4(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

export function CampoCockpitView({
  session,
  pkg,
  pendingSyncCount,
  isOnline,
  onSessionFinished,
  onRefreshCounts,
}: CampoCockpitViewProps) {
  const mapHostRef = useRef<HTMLDivElement | null>(null);
  const mapRef = useRef<MapLibreMap | null>(null);
  const styleReadyRef = useRef(false);

  const [trackPoints, setTrackPoints] = useState<FieldTrackPointRecord[]>([]);
  const [observations, setObservations] = useState<FieldObservationRecord[]>([]);

  const [anchorPos, setAnchorPos] = useState<{
    lat: number;
    lon: number;
    accuracyM: number;
    onRoute: boolean;
  } | null>(null);
  const [rawAccuracyM, setRawAccuracyM] = useState<number | null>(null);
  const [gpsError, setGpsError] = useState<string | null>(null);

  const [isPlacingPin, setIsPlacingPin] = useState(false);
  const [pinTarget, setPinTarget] = useState<{ lat: number; lon: number } | null>(null);
  const [captureTarget, setCaptureTarget] = useState<{
    lat: number;
    lon: number;
    observerLat: number | null;
    observerLon: number | null;
    accuracyM: number | null;
    pinDistanceMeters: number | null;
  } | null>(null);

  const [undoCandidate, setUndoCandidate] = useState<{ obsId: string; species: string } | null>(null);
  const undoTimerRef = useRef<number | null>(null);

  const [finishing, setFinishing] = useState(false);
  const [completedSummary, setCompletedSummary] = useState<{
    durationLabel: string;
    distanceLabel: string;
    dogs: number;
    cats: number;
    syncMsg: string | null;
  } | null>(null);
  const [syncingSummary, setSyncingSummary] = useState(false);

  const lastRecordedAnchorRef = useRef<RecordedTrackAnchor | null>(null);
  const lastHeartbeatMsRef = useRef<number | null>(null);
  const nextSeqNumRef = useRef(0);
  const anchorPosRef = useRef(anchorPos);
  anchorPosRef.current = anchorPos;

  const isWalkActive = completedSummary === null && session.syncState === "IN_PROGRESS";
  const { wakeLockStatus, retryWakeLock } = useScreenWakeLock(isWalkActive);

  // Cargar vértices y avistamientos existentes en IndexedDB al montar
  useEffect(() => {
    let active = true;
    void Promise.all([
      fieldDb.trackPoints.where("sessionId").equals(session.sessionId).sortBy("seqNum"),
      fieldDb.observations.where("sessionId").equals(session.sessionId).sortBy("recordedAtIso"),
    ]).then(([pts, obsList]) => {
      if (!active) return;
      setTrackPoints(pts);
      setObservations(obsList.filter((o) => !o.isDeleted));
      if (pts.length > 0) {
        const last = pts[pts.length - 1];
        nextSeqNumRef.current = last.seqNum + 1;
        lastRecordedAnchorRef.current = {
          lat: last.lat,
          lon: last.lon,
          timestampMs: Date.parse(last.recordedAtIso) || Date.now(),
        };
        lastHeartbeatMsRef.current = Date.parse(last.recordedAtIso) || Date.now();
        setAnchorPos({
          lat: last.lat,
          lon: last.lon,
          accuracyM: last.accuracyM,
          onRoute: last.onRoute,
        });
      } else {
        nextSeqNumRef.current = 0;
        lastRecordedAnchorRef.current = null;
        lastHeartbeatMsRef.current = null;
      }
    });
    return () => {
      active = false;
    };
  }, [session.sessionId]);

  const counts = useMemo(() => {
    let dogs = 0;
    let cats = 0;
    for (const o of observations) {
      if (o.isDeleted) continue;
      if (o.answers.species === "dog") dogs += o.animalCount;
      else if (o.answers.species === "cat") cats += o.animalCount;
    }
    return { dogs, cats };
  }, [observations]);

  const distanceMeters = useMemo(() => computeTrackDistanceMeters(trackPoints), [trackPoints]);

  const sectorFc = useMemo<GeoJSON.FeatureCollection>(
    () => ({
      type: "FeatureCollection",
      features: [
        {
          type: "Feature",
          geometry: pkg.sector.geom,
          properties: {
            id: pkg.sector.id,
            code: pkg.sector.code,
            name: pkg.sector.name,
          },
        },
      ],
    }),
    [pkg.sector],
  );

  const sectorLabelFc = useMemo(
    () => computeSectorLabelPointFeature(pkg.sector.id, pkg.sector.name, pkg.sector.geom),
    [pkg.sector.id, pkg.sector.name, pkg.sector.geom],
  );

  const tracksFc = useMemo(() => buildColoredTrackFeatureCollection(trackPoints), [trackPoints]);

  const obsFc = useMemo<GeoJSON.FeatureCollection>(
    () => ({
      type: "FeatureCollection",
      features: observations
        .filter((o) => !o.isDeleted)
        .map((o) => ({
          type: "Feature",
          geometry: { type: "Point", coordinates: [o.lon, o.lat] },
          properties: { species: String(o.answers.species ?? "dog") },
        })),
    }),
    [observations],
  );

  const meFc = useMemo<GeoJSON.FeatureCollection>(
    () =>
      anchorPos
        ? {
            type: "FeatureCollection",
            features: [
              {
                type: "Feature",
                geometry: { type: "Point", coordinates: [anchorPos.lon, anchorPos.lat] },
                properties: {},
              },
            ],
          }
        : emptyFc,
    [anchorPos],
  );

  const pinLinkFc = useMemo<GeoJSON.FeatureCollection>(() => {
    if (!isPlacingPin || !anchorPos || !pinTarget) return emptyFc;
    return {
      type: "FeatureCollection",
      features: [
        {
          type: "Feature",
          geometry: {
            type: "LineString",
            coordinates: [
              [anchorPos.lon, anchorPos.lat],
              [pinTarget.lon, pinTarget.lat],
            ],
          },
          properties: {},
        },
      ],
    };
  }, [isPlacingPin, anchorPos, pinTarget]);

  const syncMapSources = useCallback(
    (map: MapLibreMap) => {
      if (!styleReadyRef.current) return;
      (map.getSource("src-campo-sector") as GeoJSONSource | undefined)?.setData(sectorFc);
      (map.getSource("src-campo-sector-label") as GeoJSONSource | undefined)?.setData(sectorLabelFc);
      (map.getSource("src-campo-tracks") as GeoJSONSource | undefined)?.setData(tracksFc);
      (map.getSource("src-campo-obs") as GeoJSONSource | undefined)?.setData(obsFc);
      (map.getSource("src-campo-me") as GeoJSONSource | undefined)?.setData(meFc);
      (map.getSource("src-campo-pin-link") as GeoJSONSource | undefined)?.setData(pinLinkFc);
    },
    [sectorFc, sectorLabelFc, tracksFc, obsFc, meFc, pinLinkFc],
  );

  // Inicializar MapLibre GL JS offline-first con PMTiles local
  useEffect(() => {
    const container = mapHostRef.current;
    if (!container) return;

    ensurePmTilesProtocol(pkg.sector ? undefined : undefined);
    const map = new maplibregl.Map({
      container,
      style: buildAltamiraBaseStyle("local_pmtiles"),
      center: ALTAMIRA_CENTER,
      zoom: 14.2,
      minZoom: 9.5,
      maxZoom: 19,
      maxBounds: ALTAMIRA_MAX_BOUNDS,
      attributionControl: false,
    });
    map.addControl(new maplibregl.AttributionControl({ compact: false }), "bottom-left");
    mapRef.current = map;

    map.on("style.load", () => {
      if (!map.getSource("src-campo-sector")) {
        map.addSource("src-campo-sector", { type: "geojson", data: sectorFc });
        map.addLayer({
          id: "campo-sector-fill",
          type: "fill",
          source: "src-campo-sector",
          paint: { "fill-color": "#00757a", "fill-opacity": 0.16 },
        });
        map.addLayer({
          id: "campo-sector-outline",
          type: "line",
          source: "src-campo-sector",
          paint: { "line-color": "#00757a", "line-width": 3 },
        });
      }

      if (!map.getSource("src-campo-tracks")) {
        map.addSource("src-campo-tracks", { type: "geojson", data: tracksFc });
        map.addLayer({
          id: "campo-tracks-line",
          type: "line",
          source: "src-campo-tracks",
          layout: { "line-cap": "round", "line-join": "round" },
          paint: {
            "line-color": [
              "case",
              ["==", ["get", "on_route"], false],
              TRACK_COLOR_OFF_ROUTE,
              TRACK_COLOR_ON_ROUTE,
            ],
            "line-width": 5.5,
          },
        });
      }

      if (!map.getSource("src-campo-pin-link")) {
        map.addSource("src-campo-pin-link", { type: "geojson", data: pinLinkFc });
        map.addLayer({
          id: "campo-pin-link-line",
          type: "line",
          source: "src-campo-pin-link",
          paint: {
            "line-color": "#d4a017",
            "line-width": 3,
            "line-dasharray": [2, 2],
          },
        });
      }

      if (!map.getSource("src-campo-obs")) {
        map.addSource("src-campo-obs", { type: "geojson", data: obsFc });
        map.addLayer({
          id: "campo-obs-points",
          type: "circle",
          source: "src-campo-obs",
          paint: {
            "circle-radius": 7.5,
            "circle-color": ["match", ["get", "species"], "cat", "#00757a", "#d4a017"],
            "circle-stroke-color": "#ffffff",
            "circle-stroke-width": 2,
          },
        });
      }

      if (!map.getSource("src-campo-me")) {
        map.addSource("src-campo-me", { type: "geojson", data: meFc });
        map.addLayer({
          id: "campo-me-point",
          type: "circle",
          source: "src-campo-me",
          paint: {
            "circle-radius": 8.5,
            "circle-color": "#b3282d",
            "circle-stroke-color": "#ffffff",
            "circle-stroke-width": 2.5,
          },
        });
      }

      if (!map.getSource("src-campo-sector-label")) {
        map.addSource("src-campo-sector-label", { type: "geojson", data: sectorLabelFc });
        map.addLayer({
          id: "campo-sector-label-layer",
          type: "symbol",
          source: "src-campo-sector-label",
          layout: {
            "symbol-placement": "point",
            "text-field": ["get", "name"],
            "text-font": ["Noto Sans Bold"],
            "text-size": 12.5,
            "text-max-width": 12,
            "text-allow-overlap": false,
          },
          paint: {
            "text-color": "#6d1a2e",
            "text-halo-color": "#ffffff",
            "text-halo-width": 2.0,
          },
        });
      }

      styleReadyRef.current = true;
      const bounds = computeSectorBounds(pkg.sector.geom);
      if (bounds) {
        map.fitBounds(bounds, { padding: 48, duration: 450, maxZoom: 16 });
      }
      syncMapSources(map);
    });

    map.on("move", () => {
      const c = map.getCenter();
      setPinTarget({ lat: c.lat, lon: c.lng });
    });

    return () => {
      styleReadyRef.current = false;
      map.remove();
      mapRef.current = null;
    };
    // Solo se monta al iniciar el recorrido; capas reactivas se sincronizan abajo
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pkg.sector.id]);

  useEffect(() => {
    if (mapRef.current) {
      syncMapSources(mapRef.current);
    }
  }, [syncMapSources]);

  // Telemetría GPS en tiempo real con filtro anti-deriva estática + Turf.js
  useEffect(() => {
    if (!isWalkActive) return;
    if (!("geolocation" in navigator)) {
      setGpsError("Tu navegador no soporta Geolocalización GPS.");
      return;
    }

    const watchId = navigator.geolocation.watchPosition(
      (position) => {
        setGpsError(null);
        const lat = position.coords.latitude;
        const lon = position.coords.longitude;
        const accuracyM = position.coords.accuracy;
        const altitudeM = position.coords.altitude;
        const speedMps = position.coords.speed;
        const timestampMs = position.timestamp || Date.now();

        setRawAccuracyM(Math.round(accuracyM));

        const filterDecision = evaluateTrackFixFilter(
          { lat, lon, accuracyM, altitudeM, speedMps, timestampMs },
          pkg.sector.gps_min_distance_m,
          lastRecordedAnchorRef.current,
          lastHeartbeatMsRef.current,
        );

        const routeEval = evaluateSectorRouteWithTurf(
          pkg.sector.geom,
          lat,
          lon,
          accuracyM,
          pkg.sector.route_buffer_m,
        );

        // Actualiza última ancla válida (si <= 25 m o si todavía no existe ninguna <= 150 m y no es (0,0))
        if (filterDecision.validForSightingAnchor) {
          lastHeartbeatMsRef.current = timestampMs;
          const prevOnRoute = anchorPosRef.current?.onRoute;
          if (prevOnRoute === true && !routeEval.onRoute && typeof navigator.vibrate === "function") {
            try {
              navigator.vibrate([50, 60, 50]);
            } catch {
              // noop
            }
          }
          if (filterDecision.shouldRecordVertex || !anchorPosRef.current) {
            setAnchorPos({
              lat,
              lon,
              accuracyM,
              onRoute: routeEval.onRoute,
            });
          } else {
            setAnchorPos((prev) =>
              prev ? { ...prev, accuracyM, onRoute: routeEval.onRoute } : prev,
            );
          }
        } else if (
          accuracyM > 25 &&
          accuracyM <= 150 &&
          !(Math.abs(lat) < 1e-5 && Math.abs(lon) < 1e-5) &&
          !anchorPosRef.current
        ) {
          setAnchorPos({ lat, lon, accuracyM, onRoute: routeEval.onRoute });
        }

        if (!filterDecision.shouldRecordVertex) {
          return;
        }

        const seqNum = nextSeqNumRef.current++;
        const newPoint: FieldTrackPointRecord = {
          sessionId: session.sessionId,
          seqNum,
          lat,
          lon,
          altitudeM,
          accuracyM,
          speedMps,
          onRoute: routeEval.onRoute,
          isNewSegment: seqNum === 0 || filterDecision.forceNewSegment,
          recordedAtIso: new Date(timestampMs).toISOString(),
        };

        lastRecordedAnchorRef.current = { lat, lon, timestampMs };
        setTrackPoints((prev) => [...prev, newPoint]);
        void fieldDb.trackPoints.add(newPoint);
      },
      (err) => {
        setGpsError(
          err.code === err.PERMISSION_DENIED
            ? "Permiso de ubicación denegado. Habilita GPS para el navegador."
            : "Buscando señal GPS precisa...",
        );
      },
      {
        enableHighAccuracy: true,
        maximumAge: 1000,
        timeout: 15000,
      },
    );

    return () => {
      navigator.geolocation.clearWatch(watchId);
    };
  }, [isWalkActive, pkg.sector, session.sessionId]);

  const pinDistanceMeters = useMemo(() => {
    if (!isPlacingPin || !anchorPos || !pinTarget) return null;
    return Math.round(
      haversineDistanceMeters(anchorPos.lat, anchorPos.lon, pinTarget.lat, pinTarget.lon),
    );
  }, [isPlacingPin, anchorPos, pinTarget]);

  const openQuickCaptureAtCurrentGps = () => {
    const center = mapRef.current?.getCenter();
    const fallbackBounds = computeSectorBounds(pkg.sector.geom);
    const fallbackLat = fallbackBounds
      ? (fallbackBounds[0][1] + fallbackBounds[1][1]) / 2
      : ALTAMIRA_CENTER[1];
    const fallbackLon = fallbackBounds
      ? (fallbackBounds[0][0] + fallbackBounds[1][0]) / 2
      : ALTAMIRA_CENTER[0];

    const lat = anchorPos?.lat ?? center?.lat ?? fallbackLat;
    const lon = anchorPos?.lon ?? center?.lng ?? fallbackLon;
    setCaptureTarget({
      lat,
      lon,
      observerLat: anchorPos?.lat ?? null,
      observerLon: anchorPos?.lon ?? null,
      accuracyM: anchorPos?.accuracyM ?? null,
      pinDistanceMeters: null,
    });
  };

  const handleConfirmManualPin = () => {
    const center = mapRef.current?.getCenter();
    const targetLat = pinTarget?.lat ?? center?.lat ?? anchorPos?.lat ?? ALTAMIRA_CENTER[1];
    const targetLon = pinTarget?.lon ?? center?.lng ?? anchorPos?.lon ?? ALTAMIRA_CENTER[0];
    setIsPlacingPin(false);
    setCaptureTarget({
      lat: targetLat,
      lon: targetLon,
      observerLat: anchorPos?.lat ?? null,
      observerLon: anchorPos?.lon ?? null,
      accuracyM: anchorPos?.accuracyM ?? null,
      pinDistanceMeters,
    });
  };

  const handleSaveObservation = async (payload: {
    answers: Record<string, AnswerValue>;
    animalCount: number;
    notes: string | null;
  }) => {
    if (!captureTarget) return;
    const obs: FieldObservationRecord = {
      obsId: generateUuidV4(),
      sessionId: session.sessionId,
      lat: captureTarget.lat,
      lon: captureTarget.lon,
      observerLat: captureTarget.observerLat,
      observerLon: captureTarget.observerLon,
      accuracyM: captureTarget.accuracyM,
      answers: payload.answers,
      animalCount: payload.animalCount,
      notes: payload.notes,
      isDeleted: false,
      recordedAtIso: new Date().toISOString(),
    };
    await fieldDb.observations.put(obs);
    setObservations((prev) => [...prev, obs]);
    setCaptureTarget(null);

    if (undoTimerRef.current !== null) {
      window.clearTimeout(undoTimerRef.current);
    }
    const spLabel = payload.answers.species === "cat" ? "Gato" : "Perro";
    setUndoCandidate({ obsId: obs.obsId, species: spLabel });
    undoTimerRef.current = window.setTimeout(() => {
      setUndoCandidate(null);
      undoTimerRef.current = null;
    }, 4000);
  };

  const handleUndoLastObservation = async () => {
    if (!undoCandidate) return;
    const targetId = undoCandidate.obsId;
    setUndoCandidate(null);
    if (undoTimerRef.current !== null) {
      window.clearTimeout(undoTimerRef.current);
      undoTimerRef.current = null;
    }
    await fieldDb.observations.update(targetId, { isDeleted: true });
    setObservations((prev) => prev.filter((o) => o.obsId !== targetId));
  };

  const handleFinishSession = async () => {
    const ok = window.confirm("¿Finalizar este recorrido y enviarlo a la cola offline?");
    if (!ok) return;
    setFinishing(true);
    try {
      const endedIso = new Date().toISOString();
      await fieldDb.sessions.update(session.sessionId, {
        endedAtIso: endedIso,
        syncState: "PENDING_SYNC",
      });
      await onRefreshCounts();

      const elapsedMin = Math.max(
        1,
        Math.round((Date.parse(endedIso) - Date.parse(session.startedAtIso)) / 60_000),
      );
      let syncMsg: string | null = "Guardado en Cola Offline (IndexedDB).";
      if (navigator.onLine) {
        const res = await syncPendingSessions({ force: true, onQueueUpdated: onRefreshCounts });
        await onRefreshCounts();
        if (res.accepted > 0 || res.duplicate > 0) {
          syncMsg = "Recorrido enviado y confirmado en el servidor GIS.";
        } else if (res.lastError) {
          syncMsg = res.lastError;
        }
      }

      setCompletedSummary({
        durationLabel: `${elapsedMin} min`,
        distanceLabel: formatDistanceLabel(distanceMeters),
        dogs: counts.dogs,
        cats: counts.cats,
        syncMsg,
      });
    } finally {
      setFinishing(false);
    }
  };

  const handleSyncSummaryNow = async () => {
    setSyncingSummary(true);
    try {
      const res = await syncPendingSessions({ force: true, onQueueUpdated: onRefreshCounts });
      await onRefreshCounts();
      setCompletedSummary((prev) =>
        prev
          ? {
              ...prev,
              syncMsg: res.offline
                ? "Sin conexión. Seguirá en cola hasta recuperar señal."
                : res.accepted > 0 || res.duplicate > 0
                  ? "Sincronizado correctamente en PostGIS."
                  : res.lastError ?? "Sin pendientes.",
            }
          : null,
      );
    } finally {
      setSyncingSummary(false);
    }
  };

  const accuracyBadgeClass =
    rawAccuracyM === null
      ? "campo-pill-neutral"
      : rawAccuracyM <= 15
        ? "campo-pill-ok"
        : rawAccuracyM <= 25
          ? "campo-pill-warn"
          : "campo-pill-danger";

  return (
    <div className="campo-cockpit">
      <div ref={mapHostRef} className="campo-map-canvas" />

      {/* HUD Superior Compacto */}
      <div className="campo-hud-top">
        <div className="campo-hud-card">
          <div className="campo-hud-row">
            <div style={{ display: "flex", gap: 5, flexWrap: "wrap", alignItems: "center" }}>
              <span className={`campo-pill ${accuracyBadgeClass}`}>
                GPS {rawAccuracyM !== null ? `${rawAccuracyM}m` : "---"}
              </span>

              <span
                className={`campo-pill ${
                  anchorPos?.onRoute === false ? "campo-pill-danger" : "campo-pill-ok"
                }`}
              >
                {anchorPos?.onRoute === false ? "FUERA DE ZONA" : "EN SECTOR"}
              </span>

              <span className="campo-pill campo-pill-neutral">
                <PawPrint size={12} /> Perros {counts.dogs} / Gatos {counts.cats}
              </span>

              <span className={`campo-pill ${pendingSyncCount > 0 ? "campo-pill-warn" : "campo-pill-neutral"}`}>
                {isOnline ? <Wifi size={12} /> : <WifiOff size={12} />} Cola: {pendingSyncCount}
              </span>
            </div>

            <button
              type="button"
              disabled={finishing}
              onClick={() => void handleFinishSession()}
              style={{
                border: "none",
                background: "#6d1a2e",
                color: "#ffffff",
                borderRadius: 9,
                padding: "6px 10px",
                fontSize: "0.75rem",
                fontWeight: 800,
                cursor: "pointer",
                display: "inline-flex",
                alignItems: "center",
                gap: 4,
              }}
            >
              <Flag size={13} /> Finalizar
            </button>
          </div>

          <div
            style={{
              display: "flex",
              justifyContent: "space-between",
              fontSize: "0.75rem",
              fontWeight: 700,
              color: "#433e40",
            }}
          >
            <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
              {pkg.sector.name}
            </span>
            <span style={{ flexShrink: 0, marginLeft: 8 }}>
              {formatDistanceLabel(distanceMeters)} · {trackPoints.length} pts
            </span>
          </div>
        </div>

        {/* Aviso visual claro de Screen Wake Lock API */}
        <div
          className={`campo-wakelock-banner ${wakeLockStatus === "active" ? "active" : "warn"}`}
          onClick={() => {
            if (wakeLockStatus !== "active" && wakeLockStatus !== "unsupported") {
              void retryWakeLock();
            }
          }}
        >
          {wakeLockStatus === "active" ? (
            <>
              <ShieldCheck size={15} /> Pantalla activa (Wake Lock GPS protegido)
            </>
          ) : (
            <>
              <ShieldAlert size={15} />
              {wakeLockStatus === "unsupported"
                ? "Mantén la pantalla encendida para que iOS/Android no pause el GPS."
                : "Wake Lock inactivo · Toca aquí para mantener pantalla encendida."}
            </>
          )}
        </div>

        {gpsError && (
          <div className="campo-wakelock-banner warn">
            <AlertTriangle size={15} /> {gpsError}
          </div>
        )}

        {isPlacingPin && (
          <div
            className="campo-hud-card"
            style={{ background: "#fdf2d0", borderColor: "#d4a017", color: "#6b4e00" }}
          >
            <strong style={{ fontSize: "0.84rem" }}>Modo Pin a Distancia</strong>
            <div style={{ fontSize: "0.78rem", fontWeight: 700 }}>
              {pinDistanceMeters !== null
                ? `Mueve el mapa bajo la mira · A ${pinDistanceMeters} m desde tu posición`
                : "Mueve el mapa para ubicar al animal bajo la mira central"}
            </div>
          </div>
        )}
      </div>

      {/* Botón flotante para centrar mapa en ubicación actual */}
      {anchorPos && (
        <button
          type="button"
          title="Centrar en mi ubicación"
          onClick={() => {
            mapRef.current?.flyTo({ center: [anchorPos.lon, anchorPos.lat], zoom: 16 });
          }}
          style={{
            position: "absolute",
            right: 12,
            bottom: 96,
            zIndex: 22,
            width: 48,
            height: 48,
            borderRadius: "50%",
            border: "1.5px solid #cdc4c2",
            background: "#ffffff",
            color: "#6d1a2e",
            boxShadow: "0 4px 12px rgba(0,0,0,0.2)",
            display: "flex",
            alignItems: "center",
            justifyContent: "center",
            cursor: "pointer",
          }}
        >
          <LocateFixed size={22} />
        </button>
      )}

      {/* Mira central de Pin a distancia */}
      {isPlacingPin && (
        <div className="campo-crosshair">
          <Crosshair size={42} color="#b3282d" />
        </div>
      )}

      {/* Barra inferior Zona del Pulgar */}
      <div className="campo-bottom-bar">
        {isPlacingPin ? (
          <>
            <button
              type="button"
              className="campo-btn-giant campo-btn-secondary"
              style={{ flex: 1, minHeight: 58 }}
              onClick={() => setIsPlacingPin(false)}
            >
              Cancelar
            </button>
            <button
              type="button"
              className="campo-btn-giant campo-btn-primary"
              style={{ flex: 1.5, minHeight: 58 }}
              onClick={handleConfirmManualPin}
            >
              <MapPin size={19} /> Confirmar punto
            </button>
          </>
        ) : (
          <>
            <button
              type="button"
              className="campo-btn-giant campo-btn-primary"
              style={{ flex: 1.6, minHeight: 62 }}
              onClick={openQuickCaptureAtCurrentGps}
            >
              <PawPrint size={21} /> Registrar Avistamiento
            </button>
            <button
              type="button"
              className="campo-btn-giant campo-btn-secondary"
              style={{ flex: 1, minHeight: 62, fontSize: "0.86rem" }}
              onClick={() => setIsPlacingPin(true)}
            >
              <Crosshair size={18} /> Pin a distancia
            </button>
          </>
        )}
      </div>

      {/* Snackbar Deshacer (4 segundos) */}
      {undoCandidate && (
        <div className="campo-undo-toast" role="status">
          <span style={{ fontSize: "0.86rem", fontWeight: 700 }}>
            {undoCandidate.species} guardado localmente
          </span>
          <button
            type="button"
            onClick={() => void handleUndoLastObservation()}
            style={{
              border: "none",
              background: "#d4a017",
              color: "#1c191a",
              borderRadius: 10,
              padding: "8px 12px",
              fontWeight: 800,
              cursor: "pointer",
              display: "inline-flex",
              alignItems: "center",
              gap: 5,
            }}
          >
            <RotateCcw size={14} /> Deshacer
          </button>
        </div>
      )}

      {/* BottomSheet Captura Rápida 1-Toque */}
      {captureTarget && (
        <CampoQuickCaptureSheet
          template={pkg.template}
          pinDistanceMeters={captureTarget.pinDistanceMeters}
          onCancel={() => setCaptureTarget(null)}
          onSave={handleSaveObservation}
        />
      )}

      {/* Modal Resumen Cierre y Sincronización */}
      {completedSummary && (
        <div className="campo-sheet-backdrop" style={{ alignItems: "center", padding: 14 }}>
          <div className="campo-card" style={{ width: "100%", maxWidth: 440 }}>
            <h2 style={{ margin: 0, fontSize: "1.14rem", color: "#6d1a2e" }}>
              Recorrido Finalizado
            </h2>
            <div style={{ fontSize: "0.84rem", color: "#4b4547", fontWeight: 600 }}>
              {pkg.sector.name}
            </div>

            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 8 }}>
              <div style={{ background: "#f7f5f4", borderRadius: 10, padding: 10 }}>
                <div style={{ fontSize: "0.72rem", color: "#5e5759", fontWeight: 700 }}>DURACIÓN</div>
                <strong style={{ fontSize: "1.05rem" }}>{completedSummary.durationLabel}</strong>
              </div>
              <div style={{ background: "#f7f5f4", borderRadius: 10, padding: 10 }}>
                <div style={{ fontSize: "0.72rem", color: "#5e5759", fontWeight: 700 }}>DISTANCIA</div>
                <strong style={{ fontSize: "1.05rem" }}>{completedSummary.distanceLabel}</strong>
              </div>
              <div style={{ background: "#d4f2e5", borderRadius: 10, padding: 10 }}>
                <div style={{ fontSize: "0.72rem", color: "#005a3b", fontWeight: 700 }}>PERROS</div>
                <strong style={{ fontSize: "1.05rem" }}>{completedSummary.dogs}</strong>
              </div>
              <div style={{ background: "#d7f0f1", borderRadius: 10, padding: 10 }}>
                <div style={{ fontSize: "0.72rem", color: "#00585c", fontWeight: 700 }}>GATOS</div>
                <strong style={{ fontSize: "1.05rem" }}>{completedSummary.cats}</strong>
              </div>
            </div>

            {completedSummary.syncMsg && (
              <div
                style={{
                  background: "#f0ecea",
                  borderRadius: 10,
                  padding: "9px 12px",
                  fontSize: "0.82rem",
                  fontWeight: 700,
                }}
              >
                {completedSummary.syncMsg}
              </div>
            )}

            <button
              type="button"
              className="campo-btn-giant campo-btn-primary"
              disabled={syncingSummary}
              onClick={() => void handleSyncSummaryNow()}
            >
              <UploadCloud size={19} />
              {syncingSummary ? "Sincronizando..." : "Sincronizar Ahora"}
            </button>

            <button
              type="button"
              className="campo-btn-giant campo-btn-secondary"
              style={{ minHeight: 50 }}
              onClick={() => void onSessionFinished()}
            >
              Volver a Lista de Colonias
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
