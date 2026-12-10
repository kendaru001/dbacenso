import type {
  ActiveSurveyTemplate,
  AdminLoginResponse,
  AdminUser,
  ColoniaReferenceItem,
  DashboardMapData,
  DeviceItem,
  InegiImportScope,
  InvitationTokenItem,
  MapFilters,
  SectorAnalytics,
  SectorBulkConfigPayload,
  SectorBulkConfigResult,
  SectorBulkImportResult,
  SectorCreatePayload,
  SectorUpdatePayload,
  ZoneType,
} from "../types/gis";

const API_BASE = (import.meta.env.VITE_API_BASE_URL ?? "").replace(/\/$/, "");
const TOKEN_STORAGE_KEY = "dbacenso_admin_jwt";

let unauthorizedHandler: (() => void) | null = null;

export function setUnauthorizedHandler(handler: (() => void) | null): void {
  unauthorizedHandler = handler;
}

export function getStoredAdminToken(): string | null {
  try {
    return window.sessionStorage.getItem(TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function clearStoredAdminToken(): void {
  try {
    window.sessionStorage.removeItem(TOKEN_STORAGE_KEY);
  } catch {
    // ignora errores en contextos restringidos
  }
}

function saveAdminToken(token: string): void {
  try {
    window.sessionStorage.setItem(TOKEN_STORAGE_KEY, token);
  } catch {
    // ignora errores en contextos restringidos
  }
}

function authHeaders(extra?: HeadersInit): HeadersInit {
  const token = getStoredAdminToken();
  const base: Record<string, string> = {};
  if (token) {
    base["Authorization"] = `Bearer ${token}`;
  }
  if (extra && !Array.isArray(extra) && !(extra instanceof Headers)) {
    Object.assign(base, extra);
  }
  return base;
}

function buildFilterQuery(filters?: Partial<MapFilters>): string {
  if (!filters) return "";
  const params = new URLSearchParams();
  if (filters.species && filters.species !== "all") {
    params.set("species", filters.species);
  }
  if (filters.zone_type) {
    params.set("zone_type", filters.zone_type);
  }
  if (filters.sector_id) {
    params.set("sector_id", filters.sector_id);
  }
  if (filters.indicator) {
    params.set("indicator", filters.indicator);
  }
  if (filters.date_from) {
    params.set("date_from", `${filters.date_from}T00:00:00Z`);
  }
  if (filters.date_to) {
    params.set("date_to", `${filters.date_to}T23:59:59Z`);
  }
  const qs = params.toString();
  return qs ? `?${qs}` : "";
}

async function requestJson<T>(path: string, init?: RequestInit, useAuth = true): Promise<T> {
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
  };
  if (useAuth) {
    const token = getStoredAdminToken();
    if (token) {
      headers["Authorization"] = `Bearer ${token}`;
    }
  }
  if (init?.headers && !Array.isArray(init.headers) && !(init.headers instanceof Headers)) {
    Object.assign(headers, init.headers);
  }

  const resp = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers,
  });

  if (resp.status === 401 && useAuth) {
    clearStoredAdminToken();
    unauthorizedHandler?.();
  }

  if (!resp.ok) {
    let message = `HTTP ${resp.status}`;
    try {
      const body = (await resp.json()) as {
        message?: string;
        detail?: string | Array<{ loc?: unknown[]; msg?: string }>;
      };
      if (body.message) {
        message = body.message;
      } else if (typeof body.detail === "string" && body.detail.trim()) {
        message = body.detail;
      } else if (Array.isArray(body.detail) && body.detail.length > 0) {
        const joined = body.detail
          .map((item) => {
            const loc = Array.isArray(item.loc)
              ? item.loc.filter((part) => part !== "body" && part !== "query" && part !== "path").join(".")
              : "";
            const msg = item.msg ?? "Valor inválido";
            return loc ? `${loc}: ${msg}` : msg;
          })
          .join("; ");
        if (joined) {
          message = joined;
        }
      }
    } catch {
      // ignora JSON inválido en cuerpo de error
    }
    throw new Error(message);
  }
  if (resp.status === 204) {
    return undefined as T;
  }
  return (await resp.json()) as T;
}

async function fetchAuthorizedBlob(path: string): Promise<Blob> {
  const resp = await fetch(`${API_BASE}${path}`, {
    headers: authHeaders(),
  });
  if (resp.status === 401) {
    clearStoredAdminToken();
    unauthorizedHandler?.();
  }
  if (!resp.ok) {
    throw new Error(`No se pudo descargar el recurso (HTTP ${resp.status})`);
  }
  return await resp.blob();
}

export const gisApi = {
  isAuthenticated(): boolean {
    return Boolean(getStoredAdminToken());
  },

  async login(username: string, password: string): Promise<AdminLoginResponse> {
    const res = await requestJson<AdminLoginResponse>(
      "/api/v1/admin/auth/login",
      {
        method: "POST",
        body: JSON.stringify({ username, password }),
      },
      false,
    );
    saveAdminToken(res.access_token);
    return res;
  },

  logout(): void {
    const token = getStoredAdminToken();
    clearStoredAdminToken();
    if (token) {
      void fetch(`${API_BASE}/api/v1/admin/auth/logout`, {
        method: "POST",
        headers: { Authorization: `Bearer ${token}` },
        keepalive: true,
      }).catch(() => undefined);
    }
  },

  getMe(): Promise<AdminUser> {
    return requestJson<AdminUser>("/api/v1/admin/auth/me");
  },

  getMapData(filters?: Partial<MapFilters>): Promise<DashboardMapData> {
    return requestJson<DashboardMapData>(`/api/v1/admin/map-data${buildFilterQuery(filters)}`);
  },

  createSector(payload: SectorCreatePayload): Promise<SectorAnalytics> {
    return requestJson<SectorAnalytics>("/api/v1/admin/sectors", {
      method: "POST",
      body: JSON.stringify(payload),
    });
  },

  updateSector(sectorId: string, payload: SectorUpdatePayload): Promise<SectorAnalytics> {
    return requestJson<SectorAnalytics>(`/api/v1/admin/sectors/${sectorId}`, {
      method: "PATCH",
      body: JSON.stringify(payload),
    });
  },

  deleteSector(sectorId: string, force = false): Promise<void> {
    return requestJson<void>(`/api/v1/admin/sectors/${sectorId}${force ? "?force=true" : ""}`, {
      method: "DELETE",
    });
  },

  importInegiSectors(payload: {
    scope: InegiImportScope;
    only_populated: boolean;
    create_packages: boolean;
    update_existing?: boolean;
  }): Promise<SectorBulkImportResult> {
    return requestJson<SectorBulkImportResult>("/api/v1/admin/sectors/import-inegi", {
      method: "POST",
      body: JSON.stringify(payload),
    });
  },

  importBulkGeoJson(payload: {
    feature_collection: unknown;
    default_zone_type: "urban" | "rural" | "periurban";
    code_prefix: string;
    route_buffer_m: number;
    create_packages: boolean;
  }): Promise<SectorBulkImportResult> {
    return requestJson<SectorBulkImportResult>("/api/v1/admin/sectors/import-geojson", {
      method: "POST",
      body: JSON.stringify(payload),
    });
  },

  listTokens(): Promise<InvitationTokenItem[]> {
    return requestJson<InvitationTokenItem[]>("/api/v1/admin/tokens");
  },

  createToken(payload: { label: string; max_uses: number; expires_in_days: number }): Promise<InvitationTokenItem> {
    return requestJson<InvitationTokenItem>("/api/v1/admin/tokens", {
      method: "POST",
      body: JSON.stringify(payload),
    });
  },

  revokeToken(tokenCode: string): Promise<InvitationTokenItem> {
    return requestJson<InvitationTokenItem>(`/api/v1/admin/tokens/${tokenCode}`, {
      method: "DELETE",
    });
  },

  listDevices(): Promise<DeviceItem[]> {
    return requestJson<DeviceItem[]>("/api/v1/admin/devices");
  },

  listOfficialColonias(): Promise<ColoniaReferenceItem[]> {
    return requestJson<ColoniaReferenceItem[]>("/api/v1/admin/reference/colonias");
  },

  bulkUpdateSectorConfig(payload: SectorBulkConfigPayload): Promise<SectorBulkConfigResult> {
    return requestJson<SectorBulkConfigResult>("/api/v1/admin/sectors/bulk-config", {
      method: "PATCH",
      body: JSON.stringify(payload),
    });
  },

  getActiveTemplate(): Promise<ActiveSurveyTemplate> {
    return requestJson<ActiveSurveyTemplate>("/api/v1/admin/template");
  },

  sectorsCatalogGeoJsonPath(zoneType?: ZoneType | ""): string {
    if (zoneType) {
      return `/api/v1/admin/sectors/catalog-geojson?zone_type=${encodeURIComponent(zoneType)}`;
    }
    return "/api/v1/admin/sectors/catalog-geojson";
  },

  async fetchAuthorizedBlobUrl(path: string): Promise<string> {
    const blob = await fetchAuthorizedBlob(path);
    return URL.createObjectURL(blob);
  },

  async downloadAuthorizedFile(path: string, filename: string): Promise<void> {
    const blob = await fetchAuthorizedBlob(path);
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = filename;
    document.body.appendChild(link);
    link.click();
    link.remove();
    URL.revokeObjectURL(url);
  },

  geoJsonExportPath(filters?: Partial<MapFilters>): string {
    return `/api/v1/admin/exports/geojson${buildFilterQuery(filters)}`;
  },

  excelExportPath(filters?: Partial<MapFilters>): string {
    return `/api/v1/admin/exports/excel${buildFilterQuery(filters)}`;
  },
};
