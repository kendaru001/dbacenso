package org.dbacenso.field.domain.repository

import kotlinx.coroutines.flow.Flow
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.MapBundleInfo
import org.dbacenso.field.domain.model.Observation
import org.dbacenso.field.domain.model.SurveyPackage
import org.dbacenso.field.domain.model.SurveySession
import org.dbacenso.field.domain.model.SurveyTemplate
import org.dbacenso.field.domain.model.TrackPoint
import org.dbacenso.field.domain.model.TravelMode

sealed interface AuthResult {
    data object Success : AuthResult
    data class Error(val code: String, val message: String) : AuthResult
}

sealed interface SyncSummary {
    data class Success(val accepted: Int, val duplicate: Int, val rejected: Int) : SyncSummary
    data class Error(val code: String, val message: String, val deviceRevoked: Boolean = false) : SyncSummary
}

interface AuthRepository {
    fun isRegistered(): Boolean
    fun getBaseUrl(): String
    fun setBaseUrl(url: String)
    fun getBrigadistaName(): String?
    fun getCampaignName(): String?
    fun getGroupName(): String?
    suspend fun registerDevice(
        baseUrl: String,
        invitationToken: String,
        brigadistaName: String,
    ): AuthResult
    suspend fun clearSession()
}

interface PackageRepository {
    fun observePackages(): Flow<List<SurveyPackage>>
    suspend fun getPackage(packageId: String): SurveyPackage?
    suspend fun getTemplate(templateId: String): SurveyTemplate?
    suspend fun getMapBundle(bundleId: String): MapBundleInfo?
    suspend fun refreshPackages(): SyncSummary
}

interface SurveyRepository {
    fun observeSessions(): Flow<List<SurveySession>>
    fun observeSession(sessionId: String): Flow<SurveySession?>
    fun observeTrackPoints(sessionId: String): Flow<List<TrackPoint>>
    fun observeObservations(sessionId: String): Flow<List<Observation>>
    fun observePendingSyncCount(): Flow<Int>
    suspend fun getSession(sessionId: String): SurveySession?
    suspend fun startSession(
        surveyPackage: SurveyPackage,
        travelMode: TravelMode,
        weatherCode: String?,
    ): SurveySession
    suspend fun recordObservation(
        sessionId: String,
        lat: Double,
        lon: Double,
        observerLat: Double?,
        observerLon: Double?,
        accuracyMeters: Float?,
        answers: Map<String, AnswerValue>,
        animalCount: Int,
        notes: String?,
    ): Observation
    suspend fun softDeleteObservation(obsId: String)
    suspend fun restoreObservation(obsId: String)
    suspend fun updateObservation(
        obsId: String,
        answers: Map<String, AnswerValue>,
        animalCount: Int,
        notes: String?,
    )
    suspend fun completeSession(sessionId: String, notes: String?): SurveySession?
    suspend fun syncPendingNow(
        onBatchProgress: ((completedBatches: Int, totalBatches: Int) -> Unit)? = null,
    ): SyncSummary
}
