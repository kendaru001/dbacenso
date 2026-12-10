export type TravelMode = "walking" | "bicycle" | "vehicle";

export type FieldSyncState = "IN_PROGRESS" | "PENDING_SYNC" | "SYNCED" | "FAILED";

export type AnswerValue = string | number | boolean | string[];

export interface SurveyQuestionOption {
  value: string;
  label: string;
  icon_key: string;
  color_hex?: string | null;
  visible_if?: string | null;
}

export interface SurveyQuestion {
  id: string;
  order: number;
  title: string;
  type: "single_choice" | "multi_choice" | "counter" | "text";
  auto_advance: boolean;
  visible_if?: string | null;
  required_if?: string | null;
  min_value?: number | null;
  max_value?: number | null;
  options: SurveyQuestionOption[];
}

export interface SurveyTemplatePayload {
  id: string;
  slug: string;
  version: number;
  title: string;
  schema_sha256: string;
  questions: SurveyQuestion[];
}

export interface SectorConfig {
  id: string;
  code: string;
  name: string;
  zone_type: "urban" | "rural" | "periurban";
  locality?: string | null;
  geom: GeoJSON.Geometry;
  route_buffer_m: number;
  gps_min_interval_s: number;
  gps_min_distance_m: number;
  require_manual_pin: boolean;
  max_sighting_distance_m: number;
}

export interface MapBundlePayload {
  id: string;
  name: string;
  format: "pmtiles" | "mbtiles";
  file_url: string;
  file_size_bytes: number;
  sha256: string;
  min_zoom: number;
  max_zoom: number;
  version: number;
  bounds: GeoJSON.Polygon;
}

export interface PackagesApiResponse {
  server_time: string;
  min_supported_app_version: string;
  campaign_name: string;
  group_name: string;
  packages: Array<{
    id: string;
    name: string;
    package_version: number;
    can_repeat: boolean;
    available_from: string;
    available_until: string | null;
    template_id: string;
    map_bundle_id: string | null;
    sector: SectorConfig;
  }>;
  revoked_package_ids: string[];
  templates: SurveyTemplatePayload[];
  map_bundles: MapBundlePayload[];
}

export interface DeviceRegisterApiResponse {
  device_id: string;
  device_token: string;
  registered_at: string;
  campaign: {
    id: string;
    code: string;
    name: string;
    municipality: string;
  };
  group_id: string;
  group_name: string;
}

export interface DeviceCredentialsRecord {
  id: "primary";
  deviceId: string;
  deviceToken: string;
  brigadistaName: string;
  campaignName: string;
  groupName: string;
  registeredAtIso: string;
  lastPackagesSyncIso: string | null;
  activeTemplate: SurveyTemplatePayload | null;
  offlineMapUrl: string | null;
}

export interface FieldPackageRecord {
  id: string;
  name: string;
  packageVersion: number;
  canRepeat: boolean;
  availableFromIso: string;
  availableUntilIso: string | null;
  templateId: string;
  mapBundleId: string | null;
  sectorId: string;
  sector: SectorConfig;
  template: SurveyTemplatePayload;
}

export interface FieldSessionRecord {
  sessionId: string;
  packageId: string;
  templateId: string;
  sectorId: string;
  sectorCode: string;
  sectorName: string;
  travelMode: TravelMode;
  weatherCode: string | null;
  startedAtIso: string;
  endedAtIso: string | null;
  notes: string | null;
  syncState: FieldSyncState;
  retryCount: number;
  nextRetryAtMs: number;
  lastError: string | null;
}

export interface FieldObservationRecord {
  obsId: string;
  sessionId: string;
  lat: number;
  lon: number;
  observerLat: number | null;
  observerLon: number | null;
  accuracyM: number | null;
  answers: Record<string, AnswerValue>;
  animalCount: number;
  notes: string | null;
  isDeleted: boolean;
  recordedAtIso: string;
}

export interface FieldTrackPointRecord {
  id?: number;
  sessionId: string;
  seqNum: number;
  lat: number;
  lon: number;
  altitudeM: number | null;
  accuracyM: number;
  speedMps: number | null;
  onRoute: boolean;
  isNewSegment: boolean;
  recordedAtIso: string;
}

export interface BulkSyncResponse {
  batch_id: string;
  server_time: string;
  results: Array<{
    session_id: string;
    status: "accepted" | "duplicate" | "rejected";
    observations_inserted: number;
    observations_duplicated: number;
    track_points_inserted: number;
    computed_distance_m: number;
    error_code: string | null;
    error_message: string | null;
  }>;
}
