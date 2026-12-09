package org.dbacenso.field.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "survey_templates")
data class SurveyTemplateEntity(
    @PrimaryKey val id: String,
    val slug: String,
    val version: Int,
    val title: String,
    val schemaSha256: String,
    val questionsJson: String,
)

@Entity(tableName = "map_bundles")
data class MapBundleEntity(
    @PrimaryKey val id: String,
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

@Entity(
    tableName = "survey_packages",
    indices = [
        Index(value = ["templateId"]),
        Index(value = ["mapBundleId"]),
        Index(value = ["availability"]),
    ],
)
data class SurveyPackageEntity(
    @PrimaryKey val id: String,
    val name: String,
    val packageVersion: Int,
    val canRepeat: Boolean,
    val availableFromIso: String,
    val availableUntilIso: String?,
    val templateId: String,
    val mapBundleId: String?,
    val sectorId: String,
    val sectorCode: String,
    val sectorName: String,
    val zoneType: String,
    val locality: String?,
    val sectorGeoJson: String,
    val routeBufferMeters: Float,
    val gpsMinIntervalSec: Int,
    val gpsMinDistanceMeters: Float,
    val requireManualPin: Boolean,
    val maxSightingDistanceMeters: Float,
    val availability: String,
)

@Entity(
    tableName = "survey_sessions",
    indices = [
        Index(value = ["packageId"]),
        Index(value = ["syncState"]),
    ],
)
data class SurveySessionEntity(
    @PrimaryKey val sessionId: String,
    val packageId: String,
    val templateId: String,
    val sectorId: String,
    val sectorName: String,
    val zoneType: String,
    val travelMode: String,
    val weatherCode: String?,
    val startedAtIso: String,
    val endedAtIso: String?,
    val notes: String?,
    val syncState: String,
    val lastError: String? = null,
    val clientAppVersion: String,
)

@Entity(
    tableName = "observations",
    foreignKeys = [
        ForeignKey(
            entity = SurveySessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["sessionId", "recordedAtIso"]),
    ],
)
data class ObservationEntity(
    @PrimaryKey val obsId: String,
    val sessionId: String,
    val lat: Double,
    val lon: Double,
    val observerLat: Double?,
    val observerLon: Double?,
    val accuracyMeters: Float?,
    val answersJson: String,
    val animalCount: Int,
    val notes: String?,
    val isDeleted: Boolean,
    val recordedAtIso: String,
)

@Entity(
    tableName = "track_points",
    foreignKeys = [
        ForeignKey(
            entity = SurveySessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["sessionId", "seqNum"], unique = true),
    ],
)
data class TrackPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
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
