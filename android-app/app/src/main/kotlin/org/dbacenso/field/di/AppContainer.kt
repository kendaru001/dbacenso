package org.dbacenso.field.di

import android.content.Context
import androidx.room.Room
import androidx.work.WorkManager
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.dbacenso.field.BuildConfig
import org.dbacenso.field.data.local.db.DbaCensoDatabase
import org.dbacenso.field.data.prefs.DeviceCredentialsStore
import org.dbacenso.field.data.remote.api.BearerAuthInterceptor
import org.dbacenso.field.data.remote.api.DbaCensoApiClient
import org.dbacenso.field.data.remote.api.GzipRequestInterceptor
import org.dbacenso.field.data.repository.OfflineAuthRepository
import org.dbacenso.field.data.repository.OfflinePackageRepository
import org.dbacenso.field.data.repository.OfflineSurveyRepository
import org.dbacenso.field.data.sync.SyncScheduler
import org.dbacenso.field.domain.engine.SurveyStateMachine
import org.dbacenso.field.domain.repository.AuthRepository
import org.dbacenso.field.domain.repository.PackageRepository
import org.dbacenso.field.domain.repository.SurveyRepository
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val credentialsStore: DeviceCredentialsStore by lazy {
        DeviceCredentialsStore(appContext)
    }

    val database: DbaCensoDatabase by lazy {
        Room.databaseBuilder(
            appContext,
            DbaCensoDatabase::class.java,
            "dbacenso_field.db",
        ).build()
    }

    private val okHttpClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(BearerAuthInterceptor(credentialsStore))
            .addInterceptor(GzipRequestInterceptor())

        if (BuildConfig.DEBUG) {
            builder.addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                    redactHeader("Authorization")
                    redactHeader("Cookie")
                },
            )
        }
        builder.build()
    }

    val apiClient: DbaCensoApiClient by lazy {
        DbaCensoApiClient(okHttpClient, credentialsStore)
    }

    val syncScheduler: SyncScheduler by lazy {
        SyncScheduler(WorkManager.getInstance(appContext))
    }

    val authRepository: AuthRepository by lazy {
        OfflineAuthRepository(credentialsStore, apiClient)
    }

    val packageRepository: PackageRepository by lazy {
        OfflinePackageRepository(
            appContext = appContext,
            packageDao = database.packageDao(),
            apiClient = apiClient,
            credentialsStore = credentialsStore,
        )
    }

    val surveyRepository: SurveyRepository by lazy {
        OfflineSurveyRepository(
            sessionDao = database.sessionDao(),
            observationDao = database.observationDao(),
            trackPointDao = database.trackPointDao(),
            apiClient = apiClient,
            credentialsStore = credentialsStore,
            syncScheduler = syncScheduler,
        )
    }

    val surveyStateMachine: SurveyStateMachine by lazy {
        SurveyStateMachine()
    }
}
