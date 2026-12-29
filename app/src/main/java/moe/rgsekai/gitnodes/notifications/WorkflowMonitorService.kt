package moe.rgsekai.gitnodes.notifications

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R

class WorkflowMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var repository: NotificationRepository

    private val pollTask = object : Runnable {
        override fun run() {
            val configStore = (application as GitNodesApp).configStore
            if (!configStore.isNotificationsMasterEnabled ||
                !configStore.isLiveWorkflowsEnabled ||
                !configStore.isLivePollingEnabled
            ) {
                stopSelf()
                return
            }

            repository.fetchAll { result ->
                if (!result.hasActiveWorkflows) {
                    stopSelf()
                } else {
                    handler.postDelayed(this, POLL_INTERVAL_MS)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val configStore = (application as GitNodesApp).configStore
        repository = NotificationRepository(this, configStore)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, NotificationRepository.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_notifications)
            .setContentTitle(getString(R.string.notif_monitor_service_title))
            .setContentText(getString(R.string.notif_monitor_service_body))
            .setOngoing(true)
            .setSilent(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                SERVICE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(SERVICE_NOTIFICATION_ID, notification)
        }

        handler.removeCallbacks(pollTask)
        handler.post(pollTask)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(pollTask)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val SERVICE_NOTIFICATION_ID = 9001
        private const val POLL_INTERVAL_MS = 10_000L

        fun start(context: Context) {
            val intent = Intent(context, WorkflowMonitorService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
