import { useCallback, useEffect, useState } from "react";
import { CampoCockpitView } from "./components/CampoCockpitView";
import { CampoRegistrationView } from "./components/CampoRegistrationView";
import { CampoSectorsView } from "./components/CampoSectorsView";
import { fieldDb, getPendingSyncCount, getPrimaryCredentials } from "./db/fieldDb";
import { attachSyncQueueListeners, syncPendingSessions } from "./services/syncQueue";
import type { DeviceCredentialsRecord, FieldPackageRecord, FieldSessionRecord } from "./types";
import "./campo.css";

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

export function CampoApp() {
  const [booting, setBooting] = useState(true);
  const [credentials, setCredentials] = useState<DeviceCredentialsRecord | null>(null);
  const [packages, setPackages] = useState<FieldPackageRecord[]>([]);
  const [activeSession, setActiveSession] = useState<FieldSessionRecord | null>(null);
  const [cockpitOpen, setCockpitOpen] = useState(false);
  const [pendingCount, setPendingCount] = useState(0);
  const [isOnline, setIsOnline] = useState(() =>
    typeof navigator !== "undefined" ? navigator.onLine : true,
  );

  const initialQueryToken = (() => {
    if (typeof window === "undefined") return "";
    const params = new URLSearchParams(window.location.search);
    return (params.get("token") ?? "").replace(/[^A-Za-z0-9]/g, "").toUpperCase().slice(0, 6);
  })();

  const loadLocalState = useCallback(async () => {
    const [creds, pkgs, pending, inProgress] = await Promise.all([
      getPrimaryCredentials(),
      fieldDb.packages.toArray(),
      getPendingSyncCount(),
      fieldDb.sessions.where("syncState").equals("IN_PROGRESS").first(),
    ]);
    setCredentials(creds);
    setPackages(pkgs);
    setPendingCount(pending);
    setActiveSession(inProgress ?? null);
  }, []);

  useEffect(() => {
    void loadLocalState().finally(() => setBooting(false));

    const handleOnlineState = () => setIsOnline(navigator.onLine);
    window.addEventListener("online", handleOnlineState);
    window.addEventListener("offline", handleOnlineState);

    const detachQueue = attachSyncQueueListeners(() => {
      void loadLocalState();
    });

    if (navigator.onLine) {
      void syncPendingSessions({ force: false, onQueueUpdated: () => void loadLocalState() });
    }

    return () => {
      window.removeEventListener("online", handleOnlineState);
      window.removeEventListener("offline", handleOnlineState);
      detachQueue();
    };
  }, [loadLocalState]);

  const handleStartWalk = async (pkg: FieldPackageRecord) => {
    const existing = await fieldDb.sessions.where("syncState").equals("IN_PROGRESS").first();
    if (existing && existing.packageId === pkg.id) {
      setActiveSession(existing);
      setCockpitOpen(true);
      return;
    }
    if (existing) {
      await fieldDb.sessions.update(existing.sessionId, {
        endedAtIso: new Date().toISOString(),
        syncState: "PENDING_SYNC",
      });
    }

    const newSession: FieldSessionRecord = {
      sessionId: generateUuidV4(),
      packageId: pkg.id,
      templateId: pkg.templateId,
      sectorId: pkg.sectorId,
      sectorCode: pkg.sector.code,
      sectorName: pkg.sector.name,
      travelMode: "walking",
      weatherCode: null,
      startedAtIso: new Date().toISOString(),
      endedAtIso: null,
      notes: null,
      syncState: "IN_PROGRESS",
      retryCount: 0,
      nextRetryAtMs: 0,
      lastError: null,
    };
    await fieldDb.sessions.put(newSession);
    setActiveSession(newSession);
    setCockpitOpen(true);
    await loadLocalState();
  };

  const handleUnlink = async () => {
    await fieldDb.deviceCredentials.clear();
    await fieldDb.packages.clear();
    setCredentials(null);
    setPackages([]);
    setActiveSession(null);
    setCockpitOpen(false);
  };

  if (booting) {
    return (
      <div className="campo-shell" style={{ alignItems: "center", justifyContent: "center" }}>
        <p style={{ fontWeight: 700, color: "#6d1a2e" }}>Iniciando almacenamiento offline...</p>
      </div>
    );
  }

  if (!credentials) {
    return (
      <CampoRegistrationView
        initialToken={initialQueryToken}
        onRegistered={() => {
          void loadLocalState();
        }}
      />
    );
  }

  if (cockpitOpen && activeSession) {
    const activePkg =
      packages.find((p) => p.id === activeSession.packageId) ??
      packages.find((p) => p.sectorId === activeSession.sectorId);
    if (activePkg) {
      return (
        <CampoCockpitView
          session={activeSession}
          pkg={activePkg}
          pendingSyncCount={pendingCount}
          isOnline={isOnline}
          onRefreshCounts={loadLocalState}
          onSessionFinished={async () => {
            setCockpitOpen(false);
            await loadLocalState();
          }}
        />
      );
    }
  }

  return (
    <CampoSectorsView
      credentials={credentials}
      packages={packages}
      activeSession={activeSession}
      pendingCount={pendingCount}
      isOnline={isOnline}
      onPackagesRefreshed={loadLocalState}
      onStartWalk={handleStartWalk}
      onResumeWalk={(sess) => {
        setActiveSession(sess);
        setCockpitOpen(true);
      }}
      onUnlink={handleUnlink}
    />
  );
}
