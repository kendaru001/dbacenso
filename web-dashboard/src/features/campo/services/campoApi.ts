import { fieldDb, getPrimaryCredentials } from "../db/fieldDb";
import type {
  DeviceCredentialsRecord,
  DeviceRegisterApiResponse,
  FieldPackageRecord,
  PackagesApiResponse,
} from "../types";
import { ensureOfflinePmTilesCached, type OfflineMapCacheStatus } from "./pmtilesOfflineStore";

const API_BASE = (import.meta.env.VITE_API_BASE_URL ?? "").trim().replace(/\/$/, "");

function detectBrowserDeviceMeta(): {
  deviceModel: string;
  osName: string;
  osVersion: string;
} {
  const ua = typeof navigator !== "undefined" ? navigator.userAgent : "PWA Browser";
  const isIos = /iPhone|iPad|iPod/i.test(ua);
  const isAndroid = /Android/i.test(ua);
  const osName = isIos ? "iOS" : isAndroid ? "Android" : "WebPWA";
  const osMatch = isAndroid
    ? ua.match(/Android\s+([0-9._]+)/i)
    : isIos
      ? ua.match(/OS\s+([0-9_]+)/i)
      : null;
  const osVersion = osMatch ? osMatch[1].replace(/_/g, ".") : "PWA";
  const model = isIos
    ? ua.includes("iPad")
      ? "iPad Safari PWA"
      : "iPhone Safari PWA"
    : isAndroid
      ? "Android Browser PWA"
      : "Navegador Campo PWA";
  return {
    deviceModel: model.slice(0, 120),
    osName: osName.slice(0, 32),
    osVersion: osVersion.slice(0, 32),
  };
}

export async function registerBrigadistaDevice(
  rawToken: string,
  brigadistaName: string,
): Promise<DeviceCredentialsRecord> {
  const token = rawToken.trim().toUpperCase();
  const name = brigadistaName.trim();
  if (!/^[A-Z0-9]{6}$/.test(token)) {
    throw new Error("El código de invitación debe tener 6 caracteres alfanuméricos.");
  }
  if (name.length < 2) {
    throw new Error("Ingresa tu nombre completo (mínimo 2 caracteres).");
  }

  const meta = detectBrowserDeviceMeta();
  const res = await fetch(`${API_BASE}/api/v1/auth/register`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      invitation_token: token,
      brigadista_name: name,
      device_model: meta.deviceModel,
      os_name: meta.osName,
      os_version: meta.osVersion,
      app_version: "pwa-1.0.0",
    }),
  });

  if (!res.ok) {
    let msg = `Error de vinculación (HTTP ${res.status})`;
    try {
      const errBody = (await res.json()) as { message?: string };
      if (errBody.message) msg = errBody.message;
    } catch {
      // mantiene mensaje HTTP
    }
    throw new Error(msg);
  }

  const data = (await res.json()) as DeviceRegisterApiResponse;
  const credentials: DeviceCredentialsRecord = {
    id: "primary",
    deviceId: data.device_id,
    deviceToken: data.device_token,
    brigadistaName: name,
    campaignName: data.campaign.name,
    groupName: data.group_name,
    registeredAtIso: data.registered_at,
    lastPackagesSyncIso: null,
    activeTemplate: null,
    offlineMapUrl: "/api/v1/maps/altamira_28003.pmtiles",
  };
  await fieldDb.deviceCredentials.put(credentials);
  return credentials;
}

export async function refreshFieldPackagesFromServer(
  onMapCacheProgress?: (status: OfflineMapCacheStatus) => void,
): Promise<{
  packages: FieldPackageRecord[];
  mapStatus: OfflineMapCacheStatus | null;
}> {
  const creds = await getPrimaryCredentials();
  if (!creds?.deviceToken) {
    throw new Error("Dispositivo no vinculado.");
  }

  const existing = await fieldDb.packages.toArray();
  const res = await fetch(`${API_BASE}/api/v1/packages`, {
    method: "GET",
    headers: {
      Authorization: `Bearer ${creds.deviceToken}`,
    },
  });

  if (!res.ok) {
    if (res.status === 401 || res.status === 403 || res.status === 410) {
      throw new Error("Token de dispositivo inválido o revocado. Solicita un código nuevo.");
    }
    throw new Error(`No se pudieron actualizar sectores (HTTP ${res.status}).`);
  }

  const data = (await res.json()) as PackagesApiResponse;
  const templateById = new Map(data.templates.map((t) => [t.id, t]));
  const primaryTemplate = data.templates[0] ?? creds.activeTemplate;
  const bundleUrl = data.map_bundles[0]?.file_url ?? creds.offlineMapUrl ?? "/api/v1/maps/altamira_28003.pmtiles";

  const records: FieldPackageRecord[] = [];
  for (const pkg of data.packages) {
    const tpl = templateById.get(pkg.template_id) ?? primaryTemplate;
    if (!tpl) continue;
    records.push({
      id: pkg.id,
      name: pkg.name,
      packageVersion: pkg.package_version,
      canRepeat: pkg.can_repeat,
      availableFromIso: pkg.available_from,
      availableUntilIso: pkg.available_until,
      templateId: pkg.template_id,
      mapBundleId: pkg.map_bundle_id,
      sectorId: pkg.sector.id,
      sector: pkg.sector,
      template: tpl,
    });
  }

  await fieldDb.transaction("rw", fieldDb.packages, fieldDb.deviceCredentials, async () => {
    await fieldDb.packages.clear();
    if (records.length > 0) {
      await fieldDb.packages.bulkPut(records);
    }
    await fieldDb.deviceCredentials.update("primary", {
      campaignName: data.campaign_name,
      groupName: data.group_name,
      lastPackagesSyncIso: new Date().toISOString(),
      activeTemplate: primaryTemplate,
      offlineMapUrl: bundleUrl,
    });
  });

  const mapStatus = await ensureOfflinePmTilesCached(bundleUrl, onMapCacheProgress);
  return {
    packages: records.length > 0 ? records : existing,
    mapStatus,
  };
}
