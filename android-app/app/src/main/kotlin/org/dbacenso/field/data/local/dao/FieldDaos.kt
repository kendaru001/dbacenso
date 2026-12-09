package org.dbacenso.field.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import org.dbacenso.field.data.local.entity.MapBundleEntity
import org.dbacenso.field.data.local.entity.ObservationEntity
import org.dbacenso.field.data.local.entity.SurveyPackageEntity
import org.dbacenso.field.data.local.entity.SurveySessionEntity
import org.dbacenso.field.data.local.entity.SurveyTemplateEntity
import org.dbacenso.field.data.local.entity.TrackPointEntity

@Dao
interface PackageDao {
    @Query("SELECT * FROM survey_packages ORDER BY name ASC")
    fun observeAllPackages(): Flow<List<SurveyPackageEntity>>

    @Query("SELECT id FROM survey_packages")
    suspend fun getAllPackageIds(): List<String>

    @Query("SELECT * FROM survey_packages WHERE id = :packageId LIMIT 1")
    suspend fun getPackageById(packageId: String): SurveyPackageEntity?

    @Query("SELECT * FROM survey_templates WHERE id = :templateId LIMIT 1")
    suspend fun getTemplateById(templateId: String): SurveyTemplateEntity?

    @Query("SELECT * FROM map_bundles WHERE id = :bundleId LIMIT 1")
    suspend fun getMapBundleById(bundleId: String): MapBundleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTemplates(templates: List<SurveyTemplateEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMapBundles(bundles: List<MapBundleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPackages(packages: List<SurveyPackageEntity>)

    @Query("UPDATE survey_packages SET availability = :availability WHERE id IN (:packageIds)")
    suspend fun updateAvailability(packageIds: List<String>, availability: String)

    @Query("UPDATE map_bundles SET localFilePath = :localPath WHERE id = :bundleId")
    suspend fun updateMapBundleLocalPath(bundleId: String, localPath: String)

    @Transaction
    suspend fun reconcileCatalog(
        templates: List<SurveyTemplateEntity>,
        bundles: List<MapBundleEntity>,
        packages: List<SurveyPackageEntity>,
        revokedPackageIds: List<String>,
    ) {
        if (templates.isNotEmpty()) upsertTemplates(templates)
        if (bundles.isNotEmpty()) upsertMapBundles(bundles)
        if (packages.isNotEmpty()) upsertPackages(packages)
        if (revokedPackageIds.isNotEmpty()) updateAvailability(revokedPackageIds, "REVOKED")
    }
}

@Dao
interface SessionDao {
    @Query("SELECT * FROM survey_sessions ORDER BY startedAtIso DESC")
    fun observeAllSessions(): Flow<List<SurveySessionEntity>>

    @Query("SELECT * FROM survey_sessions WHERE sessionId = :sessionId LIMIT 1")
    fun observeSessionById(sessionId: String): Flow<SurveySessionEntity?>

    @Query("SELECT * FROM survey_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getById(sessionId: String): SurveySessionEntity?

    @Query("SELECT * FROM survey_sessions WHERE syncState = :syncState ORDER BY startedAtIso ASC LIMIT :limit")
    suspend fun getBySyncState(syncState: String, limit: Int): List<SurveySessionEntity>

    @Query("SELECT COUNT(*) FROM survey_sessions WHERE syncState = 'PENDING_SYNC'")
    fun observePendingSyncCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM survey_sessions WHERE syncState = 'PENDING_SYNC'")
    suspend fun getPendingSyncCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: SurveySessionEntity)

    @Query("UPDATE survey_sessions SET endedAtIso = :endedAtIso, notes = :notes, syncState = :syncState WHERE sessionId = :sessionId")
    suspend fun markCompleted(sessionId: String, endedAtIso: String, notes: String?, syncState: String)

    @Query("UPDATE survey_sessions SET syncState = :syncState, lastError = :lastError WHERE sessionId = :sessionId")
    suspend fun updateSyncState(sessionId: String, syncState: String, lastError: String?)
}

@Dao
interface ObservationDao {
    @Query("SELECT * FROM observations WHERE sessionId = :sessionId AND isDeleted = 0 ORDER BY recordedAtIso DESC")
    fun observeActiveForSession(sessionId: String): Flow<List<ObservationEntity>>

    @Query("SELECT COUNT(*) FROM observations WHERE sessionId = :sessionId AND isDeleted = 0")
    fun observeActiveCountForSession(sessionId: String): Flow<Int>

    @Query("SELECT * FROM observations WHERE sessionId = :sessionId ORDER BY recordedAtIso ASC")
    suspend fun getAllForSession(sessionId: String): List<ObservationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(observation: ObservationEntity)

    @Query("UPDATE observations SET isDeleted = :isDeleted WHERE obsId = :obsId")
    suspend fun setDeleted(obsId: String, isDeleted: Boolean)

    @Query("UPDATE observations SET answersJson = :answersJson, animalCount = :animalCount, notes = :notes WHERE obsId = :obsId")
    suspend fun updateObservation(obsId: String, answersJson: String, animalCount: Int, notes: String?)
}

@Dao
interface TrackPointDao {
    @Query("SELECT * FROM track_points WHERE sessionId = :sessionId ORDER BY seqNum ASC")
    fun observeForSession(sessionId: String): Flow<List<TrackPointEntity>>

    @Query("SELECT * FROM track_points WHERE sessionId = :sessionId ORDER BY seqNum ASC")
    suspend fun getAllForSession(sessionId: String): List<TrackPointEntity>

    @Query("SELECT COALESCE(MAX(seqNum), -1) FROM track_points WHERE sessionId = :sessionId")
    suspend fun getMaxSeqNum(sessionId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(point: TrackPointEntity): Long
}
