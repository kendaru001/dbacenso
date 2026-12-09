export type ZoneType = "urban" | "rural" | "periurban";
export type InegiImportScope = "urban" | "rural" | "all";

export interface SectorBulkImportResult {
  source: string;
  created_count: number;
  skipped_count: number;
  invalid_count: number;
  created_codes: string[];
  errors: string[];
}

export interface ColoniaReferenceItem {
  cve_loc: string;
  locality: string;
  tipo: string;
  name: string;
}

export interface AdminOverview {
  campaign_name: string;
  municipality: string;
  total_sectors: number;
  active_devices: number;
  total_sessions: number;
  total_observations: number;
  total_animals: number;
  total_dogs: number;
  total_cats: number;
  total_km_surveyed: number;
  total_area_km2: number;
  animals_per_km2: number;
  animals_per_km: number;
  collar_count: number;
  sterilized_count: number;
  lesion_count: number;
  collar_rate_pct: number;
  sterilized_rate_pct: number;
  lesion_rate_pct: number;
}

export interface GeoJsonGeometry {
  type: "Polygon" | "MultiPolygon" | "LineString";
  coordinates: unknown;
}

export interface SectorAnalytics {
  id: string;
  code: string;
  name: string;
  zone_type: ZoneType;
  locality: string | null;
  geom: GeoJsonGeometry;
  area_km2: number;
  route_buffer_m: number;
  gps_min_interval_s: number;
  gps_min_distance_m: number;
  require_manual_pin: boolean;
  max_sighting_distance_m: number;
  total_sessions: number;
  total_km_surveyed: number;
  total_dogs: number;
  total_cats: number;
  total_animals: number;
  animals_per_km2: number;
  animals_per_km: number;
  collar_count: number;
  sterilized_count: number;
  lesion_count: number;
  collar_rate_pct: number;
  sterilized_rate_pct: number;
}

export interface BrigadistaAnalytics {
  device_id: string;
  brigadista_name: string;
  total_sessions: number;
  total_km_surveyed: number;
  total_animals: number;
  total_dogs: number;
  total_cats: number;
  collar_rate_pct: number;
  sterilized_rate_pct: number;
}

export interface DashboardMapData {
  overview: AdminOverview;
  sectors: SectorAnalytics[];
  brigadistas: BrigadistaAnalytics[];
  observations_geojson: GeoJSON.FeatureCollection;
  tracks_geojson: GeoJSON.FeatureCollection;
  sectors_geojson: GeoJSON.FeatureCollection;
}

export interface SectorCreatePayload {
  code: string;
  name: string;
  zone_type: ZoneType;
  locality?: string | null;
  geom: GeoJsonGeometry;
  route_buffer_m: number;
  gps_min_interval_s: number;
  gps_min_distance_m: number;
  require_manual_pin: boolean;
  max_sighting_distance_m: number;
  can_repeat: boolean;
  create_package: boolean;
}

export interface SectorUpdatePayload {
  name?: string;
  zone_type?: ZoneType;
  locality?: string | null;
  geom?: GeoJsonGeometry;
  route_buffer_m?: number;
  gps_min_interval_s?: number;
  gps_min_distance_m?: number;
  require_manual_pin?: boolean;
  max_sighting_distance_m?: number;
}

export interface InvitationTokenItem {
  id: string;
  token_code: string;
  label: string | null;
  max_uses: number;
  used_count: number;
  expires_at: string;
  revoked_at: string | null;
  created_by: string;
  created_at: string;
  deep_link: string;
  qr_image_url: string;
  is_active: boolean;
}

export interface DeviceItem {
  id: string;
  brigadista_name: string;
  device_model: string;
  os_name: string;
  os_version: string;
  app_version: string;
  status: string;
  registered_at: string;
  last_sync_at: string | null;
}

export interface MapFilters {
  species: "all" | "dog" | "cat";
  zone_type: "" | ZoneType;
  sector_id: string;
  indicator: "" | "collar" | "sterilized" | "lesion";
  date_from: string;
  date_to: string;
}

export type AdminRole = "viewer" | "coordinator" | "superadmin";

export interface AdminUser {
  username: string;
  role: AdminRole;
  auth_method: string;
}

export interface AdminLoginResponse {
  access_token: string;
  token_type: "bearer";
  expires_in: number;
  username: string;
  role: AdminRole;
}

export interface SurveyTemplateOption {
  value: string;
  label: string;
  icon_key?: string;
  color_hex?: string;
}

export interface SurveyTemplateQuestion {
  id: string;
  order: number;
  title: string;
  type: "single_choice" | "multi_choice" | string;
  auto_advance?: boolean;
  visible_if?: string | null;
  required_if?: string | null;
  options?: SurveyTemplateOption[];
}

export interface ActiveSurveyTemplate {
  id: string;
  slug: string;
  version: number;
  title: string;
  schema_sha256: string;
  is_active: boolean;
  question_count: number;
  questions: SurveyTemplateQuestion[];
}

export interface SectorBulkConfigPayload {
  zone_type?: ZoneType | null;
  locality?: string | null;
  route_buffer_m?: number;
  gps_min_interval_s?: number;
  gps_min_distance_m?: number;
  require_manual_pin?: boolean;
  max_sighting_distance_m?: number;
}

export interface SectorBulkConfigResult {
  updated_sectors: number;
  updated_packages: number;
  zone_type: string | null;
  locality: string | null;
}
