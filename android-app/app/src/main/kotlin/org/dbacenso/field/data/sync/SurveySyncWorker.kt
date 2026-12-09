package org.dbacenso.field.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import org.dbacenso.field.DbaCensoApp
import org.dbacenso.field.domain.repository.SyncSummary

class SurveySyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as DbaCensoApp).container
        if (!container.credentialsStore.isRegistered()) {
            return Result.success()
        }
        return when (val summary = container.surveyRepository.syncPendingNow()) {
            is SyncSummary.Success -> Result.success()
            is SyncSummary.Error -> {
                if (summary.deviceRevoked) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        }
    }
}
