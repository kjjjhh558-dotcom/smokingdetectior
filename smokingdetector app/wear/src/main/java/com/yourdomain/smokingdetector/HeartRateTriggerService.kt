package com.yourdomain.smokingdetector

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveMonitoringClient
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.PassiveListenerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.content.pm.ServiceInfo

class HeartRateTriggerService : Service() {

    companion object {
        private const val TAG = "HeartRateTriggerService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "heart_rate_trigger_channel"
        private const val HEART_RATE_THRESHOLD = 100.0
    }

    private lateinit var passiveMonitoringClient: PassiveMonitoringClient
    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var isMonitoring = false
    private var isServiceStarting = false // 중복 실행 방지 플래그

    private val passiveListenerCallback = object : androidx.health.services.client.PassiveListenerCallback {
        override fun onNewDataPointsReceived(dataPoints: androidx.health.services.client.data.DataPointContainer) {
            val heartRateDataPoint = dataPoints.getData(DataType.HEART_RATE_BPM).firstOrNull()
            if (heartRateDataPoint != null) {
                val heartRate = heartRateDataPoint.value
                Log.d(TAG, "Current Heart Rate: $heartRate bpm")

                if (heartRate > HEART_RATE_THRESHOLD && !isServiceStarting) {
                    isServiceStarting = true
                    Log.i(TAG, "Heart rate threshold exceeded! Starting SensorService directly.")

                    // ▼▼▼ 알림 대신 SensorService를 '분석 모드'로 직접 실행 ▼▼▼
                    val sensorServiceIntent = Intent(applicationContext, SensorService::class.java).apply {
                        putExtra("is_logging_mode", false) // 실시간 분석 모드
                    }
                    ContextCompat.startForegroundService(applicationContext, sensorServiceIntent)

                    // '감시자'는 임무를 완수했으므로 스스로 종료
                    stopSelf()
                }
            }
        }

        override fun onRegistrationFailed(throwable: Throwable) {
            Log.e(TAG, "Passive monitoring registration failed", throwable)
            isMonitoring = false
        }
    }

    override fun onCreate() {
        super.onCreate()
        passiveMonitoringClient = HealthServices.getClient(this).passiveMonitoringClient
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "HeartRateTriggerService started.")
        val notification = createNotification("백그라운드 감시 활성화") // 알림 생성

        // --- ⬇️ 수정: 포그라운드 서비스 유형(Type) 지정 ⬇️ ---
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH // 'health' 유형 명시
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        startMonitoring()
        return START_STICKY
    }

    private fun startMonitoring() {
        if (isMonitoring) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "BODY_SENSORS permission not granted. Stopping service.")
            stopSelf()
            return
        }

        serviceScope.launch {
            try {
                val config = PassiveListenerConfig.builder()
                    .setDataTypes(setOf(DataType.HEART_RATE_BPM))
                    .build()
                passiveMonitoringClient.setPassiveListenerCallback(config, passiveListenerCallback)
                isMonitoring = true
                Log.d(TAG, "Passive monitoring started.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start passive monitoring", e)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.launch {
            try {
                passiveMonitoringClient.clearPassiveListenerCallbackAsync()
                isMonitoring = false
                Log.d(TAG, "Passive monitoring stopped.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear passive listener", e)
            }
        }
        serviceScope.cancel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "백그라운드 심박수 감시", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle("흡연 감지 서비스")
        .setContentText(text)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setOngoing(true)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null
}