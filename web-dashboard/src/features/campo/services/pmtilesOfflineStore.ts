import { FetchSource, PMTiles, Protocol, type RangeResponse, type Source } from "pmtiles";

export const PMTILES_CACHE_NAME = "dbacenso-pmtiles-v1";
const OPFS_FILE_NAME = "altamira_28003.pmtiles";
const DEFAULT_MAP_PATH = "/api/v1/maps/altamira_28003.pmtiles";

export interface OfflineMapCacheStatus {
  ready: boolean;
  downloading: boolean;
  progressPct: number;
  sizeBytes: number;
  backend: "opfs" | "cache" | "none";
  error: string | null;
}

let sharedProtocol: Protocol | null = null;
const registeredSourceUrls = new Set<string>();
const memoryBufferByUrl = new Map<string, Promise<ArrayBuffer | null>>();

export function resolvePmTilesUrl(pathOrUrl = DEFAULT_MAP_PATH): string {
  if (/^https?:\/\//i.test(pathOrUrl)) return pathOrUrl;
  const apiBase = (import.meta.env.VITE_API_BASE_URL ?? "").trim().replace(/\/$/, "");
  const fallbackOrigin = typeof window !== "undefined" ? window.location.origin : "http://127.0.0.1:8000";
  const base = apiBase || fallbackOrigin;
  return `${base}${pathOrUrl.startsWith("/") ? pathOrUrl : `/${pathOrUrl}`}`;
}

async function readFromOpfsFile(): Promise<File | null> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) {
    return null;
  }
  try {
    const root = await navigator.storage.getDirectory();
    const handle = await root.getFileHandle(OPFS_FILE_NAME, { create: false });
    const file = await handle.getFile();
    return file.size > 500_000 ? file : null;
  } catch {
    return null;
  }
}

async function writeToOpfs(buffer: ArrayBuffer): Promise<boolean> {
  if (typeof navigator === "undefined" || !navigator.storage?.getDirectory) {
    return false;
  }
  try {
    const root = await navigator.storage.getDirectory();
    const handle = await root.getFileHandle(OPFS_FILE_NAME, { create: true });
    if (typeof handle.createWritable !== "function") {
      return false;
    }
    const writable = await handle.createWritable();
    await writable.write(buffer);
    await writable.close();
    return true;
  } catch {
    return false;
  }
}

async function readFullResponseFromCache(url: string): Promise<ArrayBuffer | null> {
  if (typeof caches === "undefined") return null;
  try {
    const cache = await caches.open(PMTILES_CACHE_NAME);
    const match = await cache.match(url);
    if (!match) return null;
    const buf = await match.arrayBuffer();
    return buf.byteLength > 500_000 ? buf : null;
  } catch {
    return null;
  }
}

async function writeFullResponseToCache(url: string, buffer: ArrayBuffer): Promise<boolean> {
  if (typeof caches === "undefined") return false;
  try {
    const cache = await caches.open(PMTILES_CACHE_NAME);
    const res = new Response(buffer.slice(0), {
      status: 200,
      headers: {
        "Content-Type": "application/vnd.pmtiles",
        "Content-Length": String(buffer.byteLength),
        "Cache-Control": "public, max-age=2592000",
      },
    });
    await cache.put(url, res);
    return true;
  } catch {
    return false;
  }
}

class OfflineFirstPmTilesSource implements Source {
  private readonly url: string;
  private readonly fallback: FetchSource;

  constructor(url: string) {
    this.url = url;
    this.fallback = new FetchSource(url);
  }

  getKey(): string {
    return this.url;
  }

  async getBytes(
    offset: number,
    length: number,
    signal?: AbortSignal,
    etag?: string,
  ): Promise<RangeResponse> {
    const opfsFile = await readFromOpfsFile();
    if (opfsFile && offset + length <= opfsFile.size) {
      const slice = await opfsFile.slice(offset, offset + length).arrayBuffer();
      return {
        data: slice,
        cacheControl: "max-age=2592000",
      };
    }

    let pendingBuf = memoryBufferByUrl.get(this.url);
    if (!pendingBuf) {
      pendingBuf = readFullResponseFromCache(this.url);
      memoryBufferByUrl.set(this.url, pendingBuf);
    }
    const cachedBuffer = await pendingBuf;
    if (cachedBuffer && offset + length <= cachedBuffer.byteLength) {
      return {
        data: cachedBuffer.slice(offset, offset + length),
        cacheControl: "max-age=2592000",
      };
    }

    if (!cachedBuffer) {
      memoryBufferByUrl.delete(this.url);
    }

    return this.fallback.getBytes(offset, length, signal, etag);
  }
}

export function registerOfflinePmTilesArchive(protocol: Protocol, mapUrl = resolvePmTilesUrl()): void {
  sharedProtocol = protocol;
  if (registeredSourceUrls.has(mapUrl)) return;
  const instance = new PMTiles(new OfflineFirstPmTilesSource(mapUrl));
  protocol.add(instance);
  registeredSourceUrls.add(mapUrl);
}

export async function inspectOfflinePmTilesStatus(mapPathOrUrl = DEFAULT_MAP_PATH): Promise<OfflineMapCacheStatus> {
  const url = resolvePmTilesUrl(mapPathOrUrl);
  const opfsFile = await readFromOpfsFile();
  if (opfsFile) {
    return {
      ready: true,
      downloading: false,
      progressPct: 100,
      sizeBytes: opfsFile.size,
      backend: "opfs",
      error: null,
    };
  }
  const cacheBuf = await readFullResponseFromCache(url);
  if (cacheBuf) {
    return {
      ready: true,
      downloading: false,
      progressPct: 100,
      sizeBytes: cacheBuf.byteLength,
      backend: "cache",
      error: null,
    };
  }
  return {
    ready: false,
    downloading: false,
    progressPct: 0,
    sizeBytes: 0,
    backend: "none",
    error: null,
  };
}

export async function ensureOfflinePmTilesCached(
  mapPathOrUrl = DEFAULT_MAP_PATH,
  onProgress?: (status: OfflineMapCacheStatus) => void,
): Promise<OfflineMapCacheStatus> {
  const url = resolvePmTilesUrl(mapPathOrUrl);
  if (sharedProtocol) {
    registerOfflinePmTilesArchive(sharedProtocol, url);
  }

  const existing = await inspectOfflinePmTilesStatus(url);
  if (existing.ready) {
    onProgress?.(existing);
    return existing;
  }

  onProgress?.({
    ready: false,
    downloading: true,
    progressPct: 2,
    sizeBytes: 0,
    backend: "none",
    error: null,
  });

  try {
    const response = await fetch(url, { mode: "cors", cache: "no-store" });
    if (!response.ok) {
      throw new Error(`HTTP ${response.status} al descargar mapa offline`);
    }

    const contentLength = Number(response.headers.get("Content-Length") ?? "0") || 3_311_036;
    let buffer: ArrayBuffer;

    if (response.body) {
      const reader = response.body.getReader();
      const chunks: Uint8Array[] = [];
      let received = 0;

      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) {
          chunks.push(value);
          received += value.byteLength;
          onProgress?.({
            ready: false,
            downloading: true,
            progressPct: Math.min(96, Math.round((received / contentLength) * 100)),
            sizeBytes: received,
            backend: "none",
            error: null,
          });
        }
      }

      const merged = new Uint8Array(received);
      let cursor = 0;
      for (const chunk of chunks) {
        merged.set(chunk, cursor);
        cursor += chunk.byteLength;
      }
      buffer = merged.buffer;
    } else {
      buffer = await response.arrayBuffer();
    }

    const opfsSaved = await writeToOpfs(buffer);
    const cacheSaved = await writeFullResponseToCache(url, buffer);
    memoryBufferByUrl.set(url, Promise.resolve(buffer));

    const finalStatus: OfflineMapCacheStatus = {
      ready: opfsSaved || cacheSaved,
      downloading: false,
      progressPct: 100,
      sizeBytes: buffer.byteLength,
      backend: opfsSaved ? "opfs" : cacheSaved ? "cache" : "none",
      error: null,
    };
    onProgress?.(finalStatus);
    return finalStatus;
  } catch (err) {
    const failStatus: OfflineMapCacheStatus = {
      ready: false,
      downloading: false,
      progressPct: 0,
      sizeBytes: 0,
      backend: "none",
      error: err instanceof Error ? err.message : "No se pudo guardar el mapa offline.",
    };
    onProgress?.(failStatus);
    return failStatus;
  }
}
