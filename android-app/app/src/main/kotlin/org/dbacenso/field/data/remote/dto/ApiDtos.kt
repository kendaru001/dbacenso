package org.dbacenso.field.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class ApiErrorDto(
    val code: String = "UNKNOWN_ERROR",
    val message: String = "Unexpected server error",
    val details: JsonObject? = null,
)

@Serializable
data class DeviceRegisterRequestDto(
    @SerialName("invitation_token") val invitationToken: String,
    @SerialName("brigadista_name") val brigadistaName: String,
    @SerialName("device_model") val deviceModel: String,
    @SerialName("os_name") val osName: String = "Android",
    @SerialName("os_version") val osVersion: String,
    @SerialName("app_version") val appVersion: String,
)

@Serializable
data class CampaignSummaryDto(
    val id: String,
    val code: String,
    val name: String,
    val municipality: String,
)

@Serializable
data class DeviceRegisterResponseDto(
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_token") val deviceToken: String,
    @SerialName("token_type") val tokenType: String,
    @SerialName("brigadista_name") val brigadistaName: String,
    @SerialName("group_id") val groupId: String,
    @SerialName("group_name") val groupName: String,
    val campaign: CampaignSummaryDto,
    @SerialName("registered_at") val registeredAt: String,
)

@Serializable
data class QuestionOptionDto(
    val value: String,
    val label: String,
    @SerialName("icon_key") val iconKey: String,
    @SerialName("color_hex") val colorHex: String? = null,
    @SerialName("visible_if") val visibleIf: String? = null,
)

@Serializable
data class SurveyQuestionDto(
    val id: String,
    val order: Int,
    val title: String,
    val type: String,
    @SerialName("auto_advance") val autoAdvance: Boolean = true,
    @SerialName("visible_if") val visibleIf: String? = null,
    @SerialName("required_if") val requiredIf: String? = "true",
    @SerialName("min_value") val minValue: Int? = null,
    @SerialName("max_value") val maxValue: Int? = null,
    val options: List<QuestionOptionDto> = emptyList(),
)

@Serializable
data class SurveyTemplateDto(
    val id: String,
    val slug: String,
    val version: Int,
    val title: String,
    @SerialName("schema_sha256") val schemaSha256: String,
    val questions: List<SurveyQuestionDto>,
)

@Serializable
data class MapBundleDto(
    val id: String,
    val name: String,
    val format: String,
    @SerialName("file_url") val fileUrl: String,
    @SerialName("file_size_bytes") val fileSizeBytes: Long,
    val sha256: String,
    @SerialName("min_zoom") val minZoom: Int,
    @SerialName("max_zoom") val maxZoom: Int,
    val version: Int,
    val bounds: JsonObject,
)

@Serializable
data class SectorDto(
    val id: String,
    val code: String,
    val name: String,
    @SerialName("zone_type") val zoneType: String,
    val locality: String? = null,
    val geom: JsonObject,
    @SerialName("route_buffer_m") val routeBufferM: Float,
    @SerialName("gps_min_interval_s") val gpsMinIntervalS: Int,
    @SerialName("gps_min_distance_m") val gpsMinDistanceM: Float,
    @SerialName("require_manual_pin") val requireManualPin: Boolean,
    @SerialName("max_sighting_distance_m") val maxSightingDistanceM: Float,
)

@Serializable
data class SurveyPackageItemDto(
    val id: String,
    val name: String,
    @SerialName("package_version") val packageVersion: Int,
    @SerialName("can_repeat") val canRepeat: Boolean,
    @SerialName("available_from") val availableFrom: String,
    @SerialName("available_until") val availableUntil: String? = null,
    @SerialName("template_id") val templateId: String,
    @SerialName("map_bundle_id") val mapBundleId: String? = null,
    val sector: SectorDto,
)

@Serializable
data class PackagesDownloadResponseDto(
    @SerialName("server_time") val serverTime: String,
    @SerialName("min_supported_app_version") val minSupportedAppVersion: String,
    @SerialName("campaign_name") val campaignName: String,
    @SerialName("group_name") val groupName: String,
    val packages: List<SurveyPackageItemDto>,
    @SerialName("revoked_package_ids") val revokedPackageIds: List<String> = emptyList(),
    val templates: List<SurveyTemplateDto>,
    @SerialName("map_bundles") val mapBundles: List<MapBundleDto>,
)

@Serializable
data class TrackPointSyncDto(
    @SerialName("seq_num") val seqNum: Int,
    val lat: Double,
    val lon: Double,
    @SerialName("altitude_m") val altitudeM: Double? = null,
    @SerialName("accuracy_m") val accuracyM: Float,
    @SerialName("speed_mps") val speedMps: Float? = null,
    @SerialName("on_route") val onRoute: Boolean,
    @SerialName("is_new_segment") val isNewSegment: Boolean = false,
    @SerialName("recorded_at") val recordedAt: String,
)

@Serializable
data class ObservationSyncDto(
    @SerialName("obs_id") val obsId: String,
    val lat: Double,
    val lon: Double,
    @SerialName("observer_lat") val observerLat: Double? = null,
    @SerialName("observer_lon") val observerLon: Double? = null,
    @SerialName("accuracy_m") val accuracyM: Float? = null,
    val answers: Map<String, JsonElement>,
    @SerialName("animal_count") val animalCount: Int = 1,
    val notes: String? = null,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
    @SerialName("recorded_at") val recordedAt: String,
)

@Serializable
data class SurveySessionSyncDto(
    @SerialName("session_id") val sessionId: String,
    @SerialName("package_id") val packageId: String,
    @SerialName("template_id") val templateId: String,
    @SerialName("sector_id") val sectorId: String,
    @SerialName("travel_mode") val travelMode: String,
    @SerialName("weather_code") val weatherCode: String? = null,
    @SerialName("started_at") val startedAt: String,
    @SerialName("ended_at") val endedAt: String,
    val notes: String? = null,
    @SerialName("client_app_version") val clientAppVersion: String,
    @SerialName("track_points") val trackPoints: List<TrackPointSyncDto>,
    val observations: List<ObservationSyncDto>,
)

@Serializable
data class BulkSurveySyncRequestDto(
    @SerialName("batch_id") val batchId: String,
    @SerialName("sent_at") val sentAt: String,
    val sessions: List<SurveySessionSyncDto>,
)

@Serializable
data class SessionSyncItemResultDto(
    @SerialName("session_id") val sessionId: String,
    val status: String,
    @SerialName("observations_inserted") val observationsInserted: Int = 0,
    @SerialName("observations_duplicated") val observationsDuplicated: Int = 0,
    @SerialName("track_points_inserted") val trackPointsInserted: Int = 0,
    @SerialName("computed_distance_m") val computedDistanceM: Float = 0f,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("error_message") val errorMessage: String? = null,
)

@Serializable
data class BulkSurveySyncResponseDto(
    @SerialName("batch_id") val batchId: String,
    @SerialName("server_time") val serverTime: String,
    val results: List<SessionSyncItemResultDto>,
)
