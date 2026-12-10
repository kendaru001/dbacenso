import { useEffect, useMemo, useState } from "react";
import {
  CheckCircle2,
  CloudOff,
  Compass,
  Download,
  LogOut,
  MapPin,
  PawPrint,
  Play,
  RefreshCw,
  Search,
  UploadCloud,
  Wifi,
} from "lucide-react";
import { fieldDb } from "../db/fieldDb";
import { detectNearestSectorPackage } from "../geo/fieldGeo";
import { refreshFieldPackagesFromServer } from "../services/campoApi";
import {
  ensureOfflinePmTilesCached,
  inspectOfflinePmTilesStatus,
  type OfflineMapCacheStatus,
} from "../services/pmtilesOfflineStore";
import { syncPendingSessions, type SyncQueueResult } from "../services/syncQueue";
import type { DeviceCredentialsRecord, FieldPackageRecord, FieldSessionRecord } from "../types";

interface CampoSectorsViewProps {
  credentials: DeviceCredentialsRecord;
  packages: FieldPackageRecord[];
  activeSession: FieldSessionRecord | null;
  pendingCount: number;
  isOnline: boolean;
  onPackagesRefreshed: () => Promise<void>;
  onStartWalk: (pkg: FieldPackageRecord) => Promise<void>;
  onResumeWalk: (session: FieldSessionRecord) => void;
  onUnlink: () => Promise<void>;
}

export function CampoSectorsView({
  credentials,
  packages,
  activeSession,
  pendingCount,
  isOnline,
  onPackagesRefreshed,
  onStartWalk,
  onResumeWalk,
  onUnlink,
}: CampoSectorsViewProps) {
  const [query, setQuery] = useState("");
  const [mapCache, setMapCache] = useState<OfflineMapCacheStatus>({
    ready: false,
    downloading: false,
    progressPct: 0,
    sizeBytes: 0,
    backend: "none",
    error: null,
  });
  const [syncing, setSyncing] = useState(false);
  const [refreshingPkgs, setRefreshingPkgs] = useState(false);
  const [syncNotice, setSyncNotice] = useState<string | null>(null);
  const [nearestPkgId, setNearestPkgId] = useState<string | null>(null);
  const [nearestHint, setNearestHint] = useState<string | null>(null);

  useEffect(() => {
    const mapUrl = credentials.offlineMapUrl ?? "/api/v1/maps/altamira_28003.pmtiles";
    void inspectOfflinePmTilesStatus(mapUrl).then(setMapCache);
  }, [credentials.offlineMapUrl]);

  useEffect(() => {
    if (!("geolocation" in navigator) || packages.length === 0) return;
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        const detected = detectNearestSectorPackage(
          packages,
          pos.coords.latitude,
          pos.coords.longitude,
        );
        if (detected) {
          setNearestPkgId(detected.pkg.id);
          setNearestHint(
            detected.inside
              ? `Estás dentro de ${detected.pkg.sector.name}`
              : `Más cercana (${Math.round(detected.distanceMeters)} m): ${detected.pkg.sector.name}`,
          );
        }
      },
      () => {
        // Ignora silenciosamente si GPS tarda antes de iniciar recorrido
      },
      { enableHighAccuracy: false, timeout: 5000, maximumAge: 60_000 },
    );
  }, [packages]);

  const filteredPackages = useMemo(() => {
    const q = query.trim().toLowerCase();
    const list = q
      ? packages.filter(
          (p) =>
            p.sector.name.toLowerCase().includes(q) ||
            p.sector.code.toLowerCase().includes(q) ||
            (p.sector.locality ?? "").toLowerCase().includes(q),
        )
      : packages;

    return [...list].sort((a, b) => {
      if (a.id === nearestPkgId && b.id !== nearestPkgId) return -1;
      if (b.id === nearestPkgId && a.id !== nearestPkgId) return 1;
      return a.sector.name.localeCompare(b.sector.name, "es");
    });
  }, [packages, query, nearestPkgId]);

  const handleDownloadMap = async () => {
    const mapUrl = credentials.offlineMapUrl ?? "/api/v1/maps/altamira_28003.pmtiles";
    const status = await ensureOfflinePmTilesCached(mapUrl, setMapCache);
    setMapCache(status);
  };

  const handleSyncNow = async () => {
    setSyncing(true);
    setSyncNotice(null);
    try {
      const res: SyncQueueResult = await syncPendingSessions({
        force: true,
        onQueueUpdated: onPackagesRefreshed,
      });
      await onPackagesRefreshed();
      if (res.offline) {
        setSyncNotice("Sin conexión a internet. Se enviará automáticamente al recuperar señal.");
      } else if (res.accepted > 0 || res.duplicate > 0) {
        setSyncNotice(
          `Sincronización completada: ${res.accepted} enviadas, ${res.duplicate} ya registradas.`,
        );
      } else if (res.lastError) {
        setSyncNotice(res.lastError);
      } else {
        setSyncNotice("No había recorridos pendientes por sincronizar.");
      }
    } finally {
      setSyncing(false);
    }
  };

  const handleRefreshPackages = async () => {
    setRefreshingPkgs(true);
    setSyncNotice(null);
    try {
      await refreshFieldPackagesFromServer(setMapCache);
      await onPackagesRefreshed();
      setSyncNotice("Sectores y mapa offline actualizados.");
    } catch (err) {
      setSyncNotice(err instanceof Error ? err.message : "No se pudieron actualizar paquetes.");
    } finally {
      setRefreshingPkgs(false);
    }
  };

  const handleSafeUnlink = async () => {
    const unsynced = await fieldDb.sessions.where("syncState").anyOf(["IN_PROGRESS", "PENDING_SYNC", "FAILED"]).count();
    if (unsynced > 0) {
      const ok = window.confirm(
        `Tienes ${unsynced} recorrido(s) sin sincronizar en este navegador. ¿Seguro que deseas desvincular?`,
      );
      if (!ok) return;
    }
    await onUnlink();
  };

  return (
    <div className="campo-shell">
      <header className="campo-topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <div className="brand-icon">
            <PawPrint size={20} />
          </div>
          <div>
            <h1>{credentials.brigadistaName}</h1>
            <p>{credentials.campaignName} · {packages.length} colonias listas</p>
          </div>
        </div>
        <div style={{ display: "flex", alignItems: "center", gap: 6 }}>
          <span className={`campo-pill ${isOnline ? "campo-pill-ok" : "campo-pill-warn"}`}>
            {isOnline ? <Wifi size={12} /> : <CloudOff size={12} />}
            {isOnline ? "En línea" : "Offline"}
          </span>
          <button
            type="button"
            onClick={() => void handleSafeUnlink()}
            title="Cambiar brigadista"
            style={{
              border: "1px solid rgba(255,255,255,0.3)",
              background: "rgba(255,255,255,0.12)",
              color: "#ffffff",
              borderRadius: 10,
              padding: "7px 9px",
              cursor: "pointer",
            }}
          >
            <LogOut size={15} />
          </button>
        </div>
      </header>

      <main className="campo-body">
        {activeSession && (
          <div
            className="campo-card"
            style={{ borderColor: "#00875a", background: "#d4f2e5" }}
          >
            <div style={{ fontWeight: 800, color: "#005a3b", fontSize: "0.94rem" }}>
              Recorrido en curso detectado
            </div>
            <div style={{ fontSize: "0.84rem", color: "#004d33" }}>
              {activeSession.sectorName}
            </div>
            <button
              type="button"
              className="campo-btn-giant campo-btn-emerald"
              onClick={() => onResumeWalk(activeSession)}
            >
              <Play size={18} /> Reanudar Cabina de Campo
            </button>
          </div>
        )}

        <section className="campo-card">
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
            <div>
              <strong style={{ fontSize: "0.94rem" }}>Cola Offline GZIP & Mapa Vectorial</strong>
              <div style={{ fontSize: "0.78rem", color: "#5e5759", marginTop: 2 }}>
                {mapCache.ready
                  ? `Mapa Altamira listo (${(mapCache.sizeBytes / 1_048_576).toFixed(2)} MB · ${mapCache.backend.toUpperCase()})`
                  : mapCache.downloading
                    ? `Descargando mapa offline... ${mapCache.progressPct}%`
                    : "Mapa vectorial .pmtiles aún no guardado localmente"}
              </div>
            </div>
            <span className={`campo-pill ${pendingCount > 0 ? "campo-pill-warn" : "campo-pill-ok"}`}>
              Cola: {pendingCount}
            </span>
          </div>

          {syncNotice && (
            <div
              style={{
                background: "#f0ecea",
                borderRadius: 10,
                padding: "8px 10px",
                fontSize: "0.8rem",
                fontWeight: 700,
              }}
            >
              {syncNotice}
            </div>
          )}

          <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            <button
              type="button"
              className="campo-btn-giant campo-btn-primary"
              style={{ flex: 1, minHeight: 50, fontSize: "0.9rem" }}
              onClick={() => void handleSyncNow()}
              disabled={syncing || !isOnline}
            >
              <UploadCloud size={18} />
              {syncing ? "Enviando GZIP..." : "Sincronizar Ahora"}
            </button>

            {!mapCache.ready && (
              <button
                type="button"
                className="campo-btn-giant campo-btn-secondary"
                style={{ minHeight: 50, fontSize: "0.86rem" }}
                onClick={() => void handleDownloadMap()}
                disabled={mapCache.downloading || !isOnline}
              >
                <Download size={17} /> Guardar Mapa (3.3 MB)
              </button>
            )}

            <button
              type="button"
              className="campo-btn-giant campo-btn-secondary"
              style={{ minHeight: 50, padding: "0 14px" }}
              onClick={() => void handleRefreshPackages()}
              disabled={refreshingPkgs || !isOnline}
              title="Actualizar catálogo de colonias"
            >
              <RefreshCw size={17} />
            </button>
          </div>
        </section>

        {nearestHint && (
          <div
            style={{
              background: "#fdf2d0",
              border: "1.5px solid #d4a017",
              borderRadius: 12,
              padding: "9px 12px",
              fontSize: "0.82rem",
              fontWeight: 700,
              color: "#6b4e00",
              display: "flex",
              alignItems: "center",
              gap: 8,
            }}
          >
            <Compass size={17} /> {nearestHint}
          </div>
        )}

        <div style={{ position: "relative" }}>
          <Search
            size={18}
            color="#66686b"
            style={{ position: "absolute", left: 14, top: "50%", transform: "translateY(-50%)" }}
          />
          <input
            className="campo-input"
            style={{ paddingLeft: 42 }}
            placeholder="Buscar colonia, AGEB o ejido..."
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          {filteredPackages.map((pkg) => {
            const isNearest = pkg.id === nearestPkgId;
            return (
              <article
                key={pkg.id}
                className="campo-card"
                style={isNearest ? { borderColor: "#00875a", borderWidth: 2 } : undefined}
              >
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "flex-start", gap: 8 }}>
                  <div>
                    <div style={{ fontSize: "0.74rem", fontWeight: 800, color: "#6d1a2e" }}>
                      {pkg.sector.code} · {pkg.sector.zone_type.toUpperCase()}
                      {pkg.sector.locality ? ` · ${pkg.sector.locality}` : ""}
                    </div>
                    <h3 style={{ margin: "3px 0 0", fontSize: "1rem", fontWeight: 800 }}>
                      {pkg.sector.name}
                    </h3>
                  </div>
                  {isNearest && (
                    <span className="campo-pill campo-pill-ok">
                      <CheckCircle2 size={12} /> Cercana
                    </span>
                  )}
                </div>

                <div style={{ fontSize: "0.78rem", color: "#5e5759" }}>
                  GPS cada {pkg.sector.gps_min_interval_s}s / {pkg.sector.gps_min_distance_m}m · Tolerancia{" "}
                  {pkg.sector.route_buffer_m}m
                </div>

                <button
                  type="button"
                  className="campo-btn-giant campo-btn-emerald"
                  style={{ minHeight: 54 }}
                  onClick={() => void onStartWalk(pkg)}
                >
                  <MapPin size={18} /> Iniciar Recorrido en este Sector
                </button>
              </article>
            );
          })}
        </div>
      </main>
    </div>
  );
}
