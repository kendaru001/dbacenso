package org.dbacenso.field.domain.model

import kotlinx.serialization.Serializable

enum class ZoneType(val apiValue: String, val displayLabel: String) {
    URBAN("urban", "Urbano"),
    RURAL("rural", "Rural"),
    PERIURBAN("periurban", "Periurbano"),
    ;

    companion object {
        fun fromApi(value: String): ZoneType =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: URBAN
    }
}

enum class TravelMode(val apiValue: String, val displayLabel: String) {
    WALKING("walking", "A pie"),
    BICYCLE("bicycle", "Bicicleta"),
    VEHICLE("vehicle", "Vehículo"),
    ;

    companion object {
        fun fromApi(value: String): TravelMode =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: WALKING
    }
}

enum class QuestionType(val apiValue: String) {
    SINGLE_CHOICE("single_choice"),
    MULTI_CHOICE("multi_choice"),
    COUNTER("counter"),
    TEXT("text"),
    ;

    companion object {
        fun fromApi(value: String): QuestionType =
            entries.firstOrNull { it.apiValue.equals(value, ignoreCase = true) } ?: SINGLE_CHOICE
    }
}

enum class SyncState {
    IN_PROGRESS,
    PENDING_SYNC,
    SYNCED,
    REJECTED,
}

enum class PackageAvailability {
    AVAILABLE,
    REVOKED,
}

@Serializable
sealed interface AnswerValue {
    @Serializable
    data class TextVal(val value: String) : AnswerValue

    @Serializable
    data class IntVal(val value: Int) : AnswerValue

    @Serializable
    data class BoolVal(val value: Boolean) : AnswerValue

    @Serializable
    data class MultiVal(val values: List<String>) : AnswerValue
}

@Serializable
data class QuestionOption(
    val value: String,
    val label: String,
    val iconKey: String,
    val colorHex: String? = null,
    val visibleIf: String? = null,
)

@Serializable
data class SurveyQuestion(
    val id: String,
    val order: Int,
    val title: String,
    val type: QuestionType,
    val autoAdvance: Boolean = true,
    val visibleIf: String? = null,
    val requiredIf: String? = "true",
    val minValue: Int? = null,
    val maxValue: Int? = null,
    val options: List<QuestionOption> = emptyList(),
)

@Serializable
data class SurveyTemplate(
    val id: String,
    val slug: String,
    val version: Int,
    val title: String,
    val schemaSha256: String,
    val questions: List<SurveyQuestion>,
)

@Serializable
data class SectorConfig(
    val id: String,
    val code: String,
    val name: String,
    val zoneType: ZoneType,
    val locality: String? = null,
    val geoJsonGeometry: String,
    val routeBufferMeters: Float = 25f,
    val gpsMinIntervalSec: Int = 3,
    val gpsMinDistanceMeters: Float = 4f,
    val requireManualPin: Boolean = false,
    val maxSightingDistanceMeters: Float = 100f,
)

data class MapBundleInfo(
    val id: String,
    val name: String,
    val format: String,
    val fileUrl: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val minZoom: Int,
    val maxZoom: Int,
    val version: Int,
    val boundsGeoJson: String,
    val localFilePath: String? = null,
)

data class SurveyPackage(
    val id: String,
    val name: String,
    val packageVersion: Int,
    val canRepeat: Boolean,
    val availableFromIso: String,
    val availableUntilIso: String?,
    val templateId: String,
    val mapBundleId: String?,
    val sector: SectorConfig,
    val availability: PackageAvailability = PackageAvailability.AVAILABLE,
)

data class SurveySession(
    val sessionId: String,
    val packageId: String,
    val templateId: String,
    val sectorId: String,
    val sectorName: String,
    val zoneType: ZoneType,
    val travelMode: TravelMode,
    val weatherCode: String?,
    val startedAtIso: String,
    val endedAtIso: String?,
    val notes: String?,
    val syncState: SyncState,
    val lastError: String? = null,
)

data class Observation(
    val obsId: String,
    val sessionId: String,
    val lat: Double,
    val lon: Double,
    val observerLat: Double?,
    val observerLon: Double?,
    val accuracyMeters: Float?,
    val answers: Map<String, AnswerValue>,
    val animalCount: Int,
    val notes: String?,
    val isDeleted: Boolean,
    val recordedAtIso: String,
)

data class TrackPoint(
    val id: Long = 0L,
    val sessionId: String,
    val seqNum: Int,
    val lat: Double,
    val lon: Double,
    val altitudeMeters: Double?,
    val accuracyMeters: Float,
    val speedMps: Float?,
    val onRoute: Boolean,
    val isNewSegment: Boolean,
    val recordedAtIso: String,
)

data class LiveTrackingStatus(
    val isRunning: Boolean = false,
    val sessionId: String? = null,
    val lastLat: Double? = null,
    val lastLon: Double? = null,
    val accuracyMeters: Float? = null,
    val onRoute: Boolean? = null,
    val pointCount: Int = 0,
    val distanceMeters: Double = 0.0,
    val observationCount: Int = 0,
    val mockLocationDetected: Boolean = false,
    val errorMessage: String? = null,
)
