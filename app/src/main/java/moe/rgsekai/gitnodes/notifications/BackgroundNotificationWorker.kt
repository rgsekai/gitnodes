package moe.rgsekai.gitnodes.notifications

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import moe.rgsekai.gitnodes.GitNodesApp
import java.util.concurrent.TimeUnit

class BackgroundNotificationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : Worker(appContext, workerParams) {

    override fun doWork(): Result {
        val app = applicationContext as? GitNodesApp ?: return Result.success()
        val configStore = app.configStore
        if (!configStore.isNotificationsMasterEnabled) {
            return Result.success()
        }
        val config = configStore.getConfig()
        if (config.apiHost.isBlank()) {
            return Result.success()
        }

        val repo = NotificationRepository(applicationContext, configStore)
        repo.fetchAllSync(workflowsOnly = false)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "gitnodes_background_notifications"

        fun syncSchedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<BackgroundNotificationWorker>(
                15,
                TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
