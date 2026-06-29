package com.yourdomain.smokingdetector

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.yourdomain.smokingdetector.R
import java.io.ByteArrayInputStream
import java.io.DataInputStream

class DetectionService : Service(), SmokingSessionManager.SessionListener {

    private lateinit var featurePipeline: SensorFeaturePipeline
    private lateinit var onnxModel: OnnxModel
    private lateinit var sessionManager: SmokingSessionManager
    private lateinit var vibrator: Vibrator
    private lateinit var prefs: AppPreferences

    companion object {
        const val ACTION_START_CONTINUOUS = "ACTION_START_CONTINUOUS"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_PROCESS_DATA = "ACTION_PROCESS_DATA"
        const val EXTRA_SENSOR_DATA = "extra_sensor_data"

        const val ACTION_PROGRESS_UPDATE = "com.yourdomain.smokingdetector.PROGRESS_UPDATE"
        const val ACTION_LOG_UPDATE = "com.yourdomain.smokingdetector.LOG_UPDATE"
        const val ACTION_SESSION_CONFIRMED = "com.yourdomain.smokingdetector.SESSION_CONFIRMED"
        const val EXTRA_CURRENT_PROGRESS = "extra_current_progress"
        const val EXTRA_MAX_PROGRESS = "extra_max_progress"
        const val EXTRA_LOG_MESSAGE = "extra_log_message"
        const val EXTRA_SESSION_COUNT = "extra_session_count"
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundService()

        when (intent?.action) {
            ACTION_PROCESS_DATA -> {
                val data = intent.getByteArrayExtra(EXTRA_SENSOR_DATA)
                if (data != null) {
                    processReceivedData(data)
                }
            }
            ACTION_START_CONTINUOUS -> {
                Log.d("DetectionService", "Continuous mode started, waiting for watch data.")
                if (!this::featurePipeline.isInitialized) {
                    setupMachineLearning()
                }
                featurePipeline.startProcessing()
            }
            ACTION_STOP -> {
                Log.d("DetectionService", "Stop command received. Stopping self.")
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun setupMachineLearning() {
        onnxModel = OnnxModel(this)
        sessionManager = SmokingSessionManager(this)
        sessionManager.setSessionListener(this)
        featurePipeline = SensorFeaturePipeline(
            onPrediction = { result -> sessionManager.addPredictionResult(result.first, result.second) },
            inferenceAction = { features -> onnxModel.predict(features) },
            onProgressUpdate = { current, max ->
                val progressIntent = Intent(ACTION_PROGRESS_UPDATE).apply {
                    putExtra(EXTRA_CURRENT_PROGRESS, current)
                    putExtra(EXTRA_MAX_PROGRESS, max)
                }
                LocalBroadcastManager.getInstance(this).sendBroadcast(progressIntent)
            }
        )
    }

    private fun processReceivedData(data: ByteArray) {
        // ML 관련 클래스가 초기화되지 않았다면 먼저 설정합니다.
        if (!this::featurePipeline.isInitialized) {
            setupMachineLearning()
        }

        val bais = ByteArrayInputStream(data)
        val dis = DataInputStream(bais)

        try {
            // 1. 가장 먼저 데이터의 총 개수를 읽습니다.
            val dataCount = dis.readInt()
            Log.d("DetectionService", "Processing $dataCount data points from watch.")

            // 2. 데이터 개수만큼 반복하며 모든 데이터를 읽습니다.
            for (i in 0 until dataCount) {
                val timestamp = dis.readLong()
                val gFx = dis.readFloat(); val gFy = dis.readFloat(); val gFz = dis.readFloat()
                val accX = dis.readFloat(); val accY = dis.readFloat(); val accZ = dis.readFloat()
                val gyroX = dis.readFloat(); val gyroY = dis.readFloat(); val gyroZ = dis.readFloat()

                // 3. 읽어 들인 값으로 SensorData 객체를 만들고 파이프라인에 추가합니다.
                val sensorData = SensorData(timestamp, gFx, gFy, gFz, accX, accY, accZ, gyroX, gyroY, gyroZ)
                featurePipeline.addSensorData(sensorData)
            }
            Log.d("DetectionService", "Successfully added all sensor data to the pipeline.")

        } catch (e: Exception) {
            Log.e("DetectionService", "Failed to parse sensor data from ByteArray", e)
        } finally {
            dis.close()
            bais.close()
        }
    }



    override fun onSessionConfirmed(newTotalCount: Int) {
        val logMessage = "흡연 세션 확정! (오늘 총 ${newTotalCount}회)"
        Log.i("DetectionService", logMessage)
        prefs.addLog(logMessage)

        showWarningNotification(newTotalCount)
        triggerVibration()

        val intent = Intent(ACTION_SESSION_CONFIRMED).apply {
            putExtra(EXTRA_SESSION_COUNT, newTotalCount)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    override fun onLogUpdate(logMessage: String) {
        Log.d("DetectionService_Log", logMessage)
        prefs.addLog(logMessage)

        val intent = Intent(ACTION_LOG_UPDATE).apply {
            putExtra(EXTRA_LOG_MESSAGE, logMessage)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (this::featurePipeline.isInitialized) featurePipeline.stopProcessing()
        if (this::onnxModel.isInitialized) onnxModel.close()
        Log.d("DetectionService", "Service destroyed.")
    }

    private fun startForegroundService() {
        val channelId = "detection_service_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "흡연 감지 서비스", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("흡연 감지 서비스 실행 중")
            .setContentText("워치로부터 데이터 수신 대기 중")
            .setSmallIcon(R.mipmap.ic_launcher)
            .build()
        startForeground(1, notification)
    }

    private fun showWarningNotification(count: Int) {
        val channelId = "warning_channel"
        val channelName = "흡연 감지 경고"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_HIGH)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("흡연이 감지되었습니다!")
            .setContentText("오늘의 흡연 횟수: ${count}회")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(2, notification)
    }

    private fun triggerVibration() {
        val pattern = longArrayOf(0, 150, 100, 150, 100, 150)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(pattern, -1)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}