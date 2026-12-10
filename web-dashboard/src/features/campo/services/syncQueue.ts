import { fieldDb, getPrimaryCredentials } from "../db/fieldDb";
import type { BulkSyncResponse, FieldSessionRecord } from "../types";

const API_BASE = (import.meta.env.VITE_API_BASE_URL ?? "").trim().replace(/\/$/, "");
const MAX_SESSIONS_PER_BATCH = 20;
const BASE_BACKOFF_MS = 3_000;
const MAX_BACKOFF_MS = 300_000;

export interface SyncQueueResult {
  attempted: number;
  accepted: number;
  duplicate: number;
  rejected: number;
  deferred: number;
  offline: boolean;
  lastError: string | null;
}

let inFlightSync: Promise<SyncQueueResult> | null = null;
let scheduledRetryTimer: number | null = null;

export async function compressJsonPayloadGzip(jsonString: string): Promise<{
  body: BodyInit;
  isGzip: boolean;
}> {
  if (typeof CompressionStream === "undefined") {
    return { body: jsonString, isGzip: false };
  }
  try {
    const rawBlob = new Blob([jsonString], { type: "application/json" });
    const compressedStream = rawBlob.stream().pipeThrough(new CompressionStream("gzip"));
    const compressedBuffer = await new Response(compressedStream).arrayBuffer();
    return {
      body: new Blob([compressedBuffer], { type: "application/json" }),
      isGzip: true,
    };
  } catch {
    return { body: jsonString, isGzip: false };
  }
}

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

async function buildSyncBatchPayload(sessions: FieldSessionRecord[]) {
  const nowIso = new Date().toISOString();
  const sessionsPayload = await Promise.all(
    sessions.map(async (session) => {
      const [trackPoints, observations] = await Promise.all([
        fieldDb.trackPoints.where("sessionId").equals(session.sessionId).sortBy("seqNum"),
        fieldDb.observations.where("sessionId").equals(session.sessionId).sortBy("recordedAtIso"),
      ]);

      const validObservations = observations.filter(
        (obs) => Object.keys(obs.answers).length > 0,
      );

      return {
        session_id: session.sessionId,
        package_id: session.packageId,
        template_id: session.templateId,
        sector_id: session.sectorId,
        travel_mode: session.travelMode,
        weather_code: session.weatherCode,
        started_at: session.startedAtIso,
        ended_at: session.endedAtIso ?? nowIso,
        notes: session.notes,
        client_app_version: "pwa-1.0.0",
        track_points: trackPoints.map((pt) => ({
          seq_num: pt.seqNum,
          lat: pt.lat,
          lon: pt.lon,
          altitude_m: pt.altitudeM,
          accuracy_m: Math.max(pt.accuracyM, 0),
          speed_mps: pt.speedMps,
          on_route: pt.onRoute,
          is_new_segment: pt.isNewSegment,
          recorded_at: pt.recordedAtIso,
        })),
        observations: validObservations.map((obs) => {
          const hasObserverPair = obs.observerLat !== null && obs.observerLon !== null;
          return {
            obs_id: obs.obsId,
            lat: obs.lat,
            lon: obs.lon,
            observer_lat: hasObserverPair ? obs.observerLat : null,
            observer_lon: hasObserverPair ? obs.observerLon : null,
            accuracy_m: obs.accuracyM,
            answers: obs.answers,
            animal_count: Math.max(1, obs.animalCount),
            notes: obs.notes,
            is_deleted: obs.isDeleted,
            recorded_at: obs.recordedAtIso,
          };
        }),
      };
    }),
  );

  return {
    batch_id: generateUuidV4(),
    sent_at: nowIso,
    sessions: sessionsPayload,
  };
}

function scheduleNextRetry(delayMs: number, onUpdated?: () => void): void {
  if (typeof window === "undefined") return;
  if (scheduledRetryTimer !== null) {
    window.clearTimeout(scheduledRetryTimer);
  }
  scheduledRetryTimer = window.setTimeout(() => {
    scheduledRetryTimer = null;
    if (navigator.onLine) {
      void syncPendingSessions({ force: false, onQueueUpdated: onUpdated });
    }
  }, delayMs);
}

export async function syncPendingSessions(options?: {
  force?: boolean;
  onQueueUpdated?: () => void;
}): Promise<SyncQueueResult> {
  if (inFlightSync) {
    return inFlightSync;
  }

  const run = async (): Promise<SyncQueueResult> => {
    const force = options?.force ?? false;
    const creds = await getPrimaryCredentials();
    if (!creds?.deviceToken) {
      return {
        attempted: 0,
        accepted: 0,
        duplicate: 0,
        rejected: 0,
        deferred: 0,
        offline: typeof navigator !== "undefined" ? !navigator.onLine : false,
        lastError: "Dispositivo sin vincular.",
      };
    }

    if (typeof navigator !== "undefined" && !navigator.onLine) {
      return {
        attempted: 0,
        accepted: 0,
        duplicate: 0,
        rejected: 0,
        deferred: await fieldDb.sessions.where("syncState").anyOf(["PENDING_SYNC", "FAILED"]).count(),
        offline: true,
        lastError: "Sin conexión a internet. Tus recorridos siguen seguros en IndexedDB.",
      };
    }

    const nowMs = Date.now();
    const candidates = await fieldDb.sessions
      .where("syncState")
      .anyOf(["PENDING_SYNC", "FAILED"])
      .sortBy("startedAtIso");

    const readySessions = force
      ? candidates
      : candidates.filter((s) => s.nextRetryAtMs <= nowMs);

    if (readySessions.length === 0) {
      return {
        attempted: 0,
        accepted: 0,
        duplicate: 0,
        rejected: 0,
        deferred: candidates.length,
        offline: false,
        lastError: null,
      };
    }

    let accepted = 0;
    let duplicate = 0;
    let rejected = 0;
    let deferred = 0;
    let lastError: string | null = null;

    for (let offset = 0; offset < readySessions.length; offset += MAX_SESSIONS_PER_BATCH) {
      const batchSessions = readySessions.slice(offset, offset + MAX_SESSIONS_PER_BATCH);
      const payload = await buildSyncBatchPayload(batchSessions);
      const jsonStr = JSON.stringify(payload);
      const { body, isGzip } = await compressJsonPayloadGzip(jsonStr);

      const headers: Record<string, string> = {
        Authorization: `Bearer ${creds.deviceToken}`,
        "Content-Type": "application/json",
      };
      if (isGzip) {
        headers["Content-Encoding"] = "gzip";
      }

      try {
        const res = await fetch(`${API_BASE}/api/v1/surveys/sync`, {
          method: "POST",
          headers,
          body,
        });

        if (res.status === 503 || res.status === 429 || res.status >= 500) {
          const errorDetail = `Servidor ocupado (HTTP ${res.status}). Reintentando automáticamente.`;
          lastError = errorDetail;
          let maxDelayMs = BASE_BACKOFF_MS;
          for (const sess of batchSessions) {
            const nextRetryCount = (sess.retryCount || 0) + 1;
            const delayMs = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * 2 ** (nextRetryCount - 1));
            maxDelayMs = Math.max(maxDelayMs, delayMs);
            await fieldDb.sessions.update(sess.sessionId, {
              syncState: "PENDING_SYNC",
              retryCount: nextRetryCount,
              nextRetryAtMs: Date.now() + delayMs,
              lastError: errorDetail,
            });
            deferred++;
          }
          scheduleNextRetry(maxDelayMs, options?.onQueueUpdated);
          options?.onQueueUpdated?.();
          continue;
        }

        if (!res.ok) {
          let errMsg = `Error de sincronización (HTTP ${res.status})`;
          try {
            const errJson = (await res.json()) as { message?: string };
            if (errJson.message) errMsg = errJson.message;
          } catch {
            // mantiene mensaje genérico
          }
          lastError = errMsg;
          for (const sess of batchSessions) {
            await fieldDb.sessions.update(sess.sessionId, {
              syncState: "FAILED",
              retryCount: (sess.retryCount || 0) + 1,
              nextRetryAtMs: Date.now() + 30_000,
              lastError: errMsg,
            });
            rejected++;
          }
          options?.onQueueUpdated?.();
          continue;
        }

        const data = (await res.json()) as BulkSyncResponse;
        for (const item of data.results) {
          if (item.status === "accepted") {
            accepted++;
            await fieldDb.sessions.update(item.session_id, {
              syncState: "SYNCED",
              lastError: null,
              nextRetryAtMs: 0,
            });
          } else if (item.status === "duplicate") {
            duplicate++;
            await fieldDb.sessions.update(item.session_id, {
              syncState: "SYNCED",
              lastError: null,
              nextRetryAtMs: 0,
            });
          } else {
            rejected++;
            lastError = item.error_message ?? item.error_code ?? "Sesión rechazada por validación.";
            await fieldDb.sessions.update(item.session_id, {
              syncState: "FAILED",
              lastError,
              retryCount: 1,
              nextRetryAtMs: Date.now() + 60_000,
            });
          }
        }
        options?.onQueueUpdated?.();
      } catch {
        const netMsg = "Sin alcance al servidor. Se reintentará al recuperar señal.";
        lastError = netMsg;
        let minDelayMs = MAX_BACKOFF_MS;
        for (const sess of batchSessions) {
          const nextRetryCount = (sess.retryCount || 0) + 1;
          const delayMs = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * 2 ** (nextRetryCount - 1));
          minDelayMs = Math.min(minDelayMs, delayMs);
          await fieldDb.sessions.update(sess.sessionId, {
            syncState: "PENDING_SYNC",
            retryCount: nextRetryCount,
            nextRetryAtMs: Date.now() + delayMs,
            lastError: netMsg,
          });
          deferred++;
        }
        scheduleNextRetry(minDelayMs, options?.onQueueUpdated);
        options?.onQueueUpdated?.();
      }
    }

    return {
      attempted: readySessions.length,
      accepted,
      duplicate,
      rejected,
      deferred,
      offline: false,
      lastError,
    };
  };

  inFlightSync = run().finally(() => {
    inFlightSync = null;
  });
  return inFlightSync;
}

export function attachSyncQueueListeners(onQueueUpdated?: () => void): () => void {
  const handleOnline = () => {
    void syncPendingSessions({ force: true, onQueueUpdated });
  };
  window.addEventListener("online", handleOnline);
  return () => {
    window.removeEventListener("online", handleOnline);
    if (scheduledRetryTimer !== null) {
      window.clearTimeout(scheduledRetryTimer);
      scheduledRetryTimer = null;
    }
  };
}
