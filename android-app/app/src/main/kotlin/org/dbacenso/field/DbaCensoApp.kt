package org.dbacenso.field

import android.app.Application
import android.content.Context
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import org.dbacenso.field.data.sync.SurveySyncWorker
import org.dbacenso.field.di.AppContainer
import org.maplibre.android.MapLibre

class DbaCensoApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        container = AppContainer(this)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.DEBUG else android.util.Log.INFO)
            .setWorkerFactory(DbaCensoWorkerFactory())
            .build()

    private class DbaCensoWorkerFactory : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? = when (workerClassName) {
            SurveySyncWorker::class.java.name -> SurveySyncWorker(appContext, workerParameters)
            else -> null
        }
    }
}
