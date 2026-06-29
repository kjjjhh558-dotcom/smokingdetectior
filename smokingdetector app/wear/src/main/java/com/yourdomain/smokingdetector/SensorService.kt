package com.yourdomain.smokingdetector

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import kotlinx.coroutines.*
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job

class SensorService : Service(), SensorEventListener, SmokingSessionManager.SessionListener {

    companion object {
        private const val NOTIFICATION_ID = 2
        private const val CHANNEL_ID = "wear_sensor_service_channel"
        private const val TAG = "SensorService"
        private const val PERMISSION_TAG = "SensorServicePermission"

        private const val ANALYSIS_DURATION_MS = 5 * 60 * 1000L // 5분

        // --- ⬇️ 수정: UI 동기화 플래그 추가 ⬇️ ---
        var isCollectingData: Boolean = false
        var currentCollectionLabel: String? = null
        /**
         * '절전 모드' 중 '연기 감지'로 5분 분석이 실행 중인지 여부.
         */
        var isTriggeredAnalysisRunning: Boolean = false
        // --- ⬆️ 추가 완료 ⬆️ ---
    }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var isInitialized = false

    private lateinit var onnxModel: OnnxModel
    private lateinit var sessionManager: SmokingSessionManager
    private lateinit var vibrator: Vibrator
    private lateinit var sensorManager: SensorManager
    private lateinit var featurePipeline: SensorFeaturePipeline
    private lateinit var powerManager: PowerManager

    private var wakeLock: PowerManager.WakeLock? = null

    private var isHighSensorModeActive = false
    private var analysisTimerJob: Job? = null

    private var isAnalysisMode = true
    private var isAlwaysOnMode = false

    private var isLoggingMode = false
    private var collectionLabel: String? = null
    private val loggingBuffer = mutableListOf<SensorData>()

    private var collectionTimerJob: Job? = null

    private var lastGravity = FloatArray(3) { 0f }
    private var lastLinearAcc = FloatArray(3) { 0f }
    private var lastGyro = FloatArray(3) { 0f }

    private val cooldownObserver = Observer<Boolean> { reset ->
        if (reset && ::sessionManager.isInitialized) {
            sessionManager.resetCooldown()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "SensorService created")

        if (!checkPermissions()) {
            Log.e(PERMISSION_TAG, "필수 권한이 없습니다. 서비스를 중지합니다.")
            isInitialized = false
            stopSelf()
            return
        }

        onnxModel = OnnxModel(this)
        sessionManager = SmokingSessionManager(this)
        sessionManager.setSessionListener(this)
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        featurePipeline = SensorFeaturePipeline(
            onPrediction = { result -> sessionManager.addPredictionResult(result.first, result.second) },
            inferenceAction = { features -> onnxModel.predict(features) },
            onProgressUpdate = { current, max ->
                Log.d(TAG, "SensorService - 데이터 버퍼 진행도: $current / $max")
                EventBus.progressUpdate.postValue(Pair(current, max))
            }
        )

        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:SensorWakeLock")
        wakeLock?.setReferenceCounted(false)

        startForegroundService()
        isInitialized = true

        EventBus.cooldownResetRequest.observeForever(cooldownObserver)
    }

    private fun checkPermissions(): Boolean {
        val requiredPermissions = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS)
            != PackageManager.PERMISSION_GRANTED) {
            requiredPermissions.add(Manifest.permission.BODY_SENSORS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                requiredPermissions.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (requiredPermissions.isNotEmpty()) {
            Log.w(PERMISSION_TAG, "부족한 권한: $requiredPermissions")
            return false
        }
        return true
    }

    // --- ⬇️ 수정: onStartCommand() (정적 플래그 설정) ⬇️ ---
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {

        if (!isInitialized) {
            Log.w(TAG, "onStartCommand called, but service is not initialized. Stopping.")
            return START_NOT_STICKY
        }

        val newIsAnalysisMode = intent?.getBooleanExtra("is_analysis_mode", true) ?: true
        val newIsAlwaysOnMode = intent?.getBooleanExtra("is_always_on_mode", false) ?: false
        val newIsLoggingMode = intent?.getBooleanExtra("is_logging_mode", false) ?: false
        val newCollectionLabel = intent?.getStringExtra("collection_label")
        val triggeredBySmoke = intent?.getBooleanExtra("triggered_by_smoke", false) ?: false

        if (newIsLoggingMode) {
            if (isLoggingMode && newCollectionLabel == collectionLabel) {
                return START_STICKY
            }
        } else if (newIsAnalysisMode && !triggeredBySmoke) {
            if (isAnalysisMode && newIsAlwaysOnMode == isAlwaysOnMode && !isLoggingMode) {
                return START_STICKY
            }
        }

        Log.i(TAG, "Mode change requested. Resetting all listeners.")

        analysisTimerJob?.cancel()
        collectionTimerJob?.cancel()
        stopHighSensorMode()

        if (newIsLoggingMode) {
            Log.i(TAG, "Mode: Starting DATA COLLECTION for label: $newCollectionLabel")
            isLoggingMode = true
            isAnalysisMode = false
            isAlwaysOnMode = false
            isCollectingData = true
            isTriggeredAnalysisRunning = false // ⬅️ 플래그 리셋
            currentCollectionLabel = newCollectionLabel

            loggingBuffer.clear()
            updateNotification("수집 중: $collectionLabel")
            featurePipeline.stopProcessing()
            registerSensorListeners()
            startCollectionTimer(newCollectionLabel ?: "데이터")

        } else if (newIsAnalysisMode) {
            isLoggingMode = false
            isAnalysisMode = true
            isAlwaysOnMode = newIsAlwaysOnMode
            isCollectingData = false
            currentCollectionLabel = null

            if (isAlwaysOnMode) {
                Log.i(TAG, "Mode: Starting ALWAYS-ON ANALYSIS")
                isTriggeredAnalysisRunning = false // ⬅️ 플래그 리셋
                updateNotification("상시 감지 동작 중...")
                featurePipeline.startProcessing()
                registerSensorListeners()

            } else if (triggeredBySmoke) {
                Log.i(TAG, "Mode: BLE Trigger Received! Starting 5-minute analysis.")
                isTriggeredAnalysisRunning = true // ⬅️ 플래그 설정!
                updateNotification("연기 감지! (5분 분석)")
                featurePipeline.startProcessing()
                registerSensorListeners()

                analysisTimerJob = serviceScope.launch {
                    delay(ANALYSIS_DURATION_MS)
                    Log.i(TAG, "5-minute analysis finished. Stopping SensorService.")
                    stopSelf()
                }
            }

            else {
                Log.i(TAG, "Mode: Switched to POWER-SAVE. SensorService stopping.")
                isTriggeredAnalysisRunning = false // ⬅️ 플래그 리셋
                stopSelf()
            }
        } else {
            Log.i(TAG, "Mode: No active mode specified. Stopping.")
            isTriggeredAnalysisRunning = false // ⬅️ 플래그 리셋
            stopSelf()
        }

        return START_STICKY
    }
    // --- ⬆️ 수정 완료 ⬆️ ---

    private fun startCollectionTimer(label: String) {
        // (이전과 동일)
        collectionTimerJob = serviceScope.launch {
            var elapsedSeconds = 0
            while (isActive) {
                Log.d(TAG, "Collecting [$label]: $elapsedSeconds seconds elapsed.")
                EventBus.collectionTimerUpdate.postValue(elapsedSeconds)
                delay(1000L)
                elapsedSeconds++
            }
        }
    }

    private fun registerSensorListeners() {
        // (이전과 동일)
        if (isHighSensorModeActive) return
        Log.i(TAG, "Starting 10Hz sensor listeners")

        try {
            if (wakeLock?.isHeld == false) {
                if (isAlwaysOnMode || isLoggingMode) {
                    wakeLock?.acquire()
                    Log.i(TAG, "WakeLock acquired (Indefinite).")
                } else {
                    wakeLock?.acquire(ANALYSIS_DURATION_MS + 60_000L)
                    Log.i(TAG, "WakeLock acquired (6 minutes).")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error acquiring WakeLock", e)
        }

        val samplingPeriodUs = 100000
        val gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val linearAccelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val gyroscopeSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        sensorManager.registerListener(this, gravitySensor, samplingPeriodUs)
        sensorManager.registerListener(this, linearAccelSensor, samplingPeriodUs)
        sensorManager.registerListener(this, gyroscopeSensor, samplingPeriodUs)
        isHighSensorModeActive = true
    }

    private fun stopHighSensorMode() {
        // (이전과 동일)
        if (!isHighSensorModeActive) return
        Log.i(TAG, "Stopping 10Hz sensor listeners")

        if (::sensorManager.isInitialized) {
            sensorManager.unregisterListener(this)
        }
        isHighSensorModeActive = false

        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                Log.i(TAG, "WakeLock released.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing WakeLock", e)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        // (이전과 동일)
        if (!isHighSensorModeActive || event == null) return

        when (event.sensor.type) {
            Sensor.TYPE_GRAVITY -> lastGravity = event.values.clone()
            Sensor.TYPE_LINEAR_ACCELERATION -> lastLinearAcc = event.values.clone()
            Sensor.TYPE_GYROSCOPE -> {
                lastGyro = event.values.clone()
                val sensorData = SensorData(
                    timestamp = System.currentTimeMillis(),
                    gFx = lastGravity[0], gFy = lastGravity[1], gFz = lastGravity[2],
                    accX = lastLinearAcc[0], accY = lastLinearAcc[1], accZ = lastLinearAcc[2],
                    gyroX = lastGyro[0], gyroY = lastGyro[1], gyroZ = lastGyro[2]
                )

                if (isLoggingMode) {
                    loggingBuffer.add(sensorData)
                } else {
                    if (::featurePipeline.isInitialized) {
                        featurePipeline.addSensorData(sensorData)
                    }
                }
            }
        }
    }

    override fun onSessionConfirmed(newTotalCount: Int) {
        // (이전과 동일)
        val message = "흡연 감지! (오늘 총 ${newTotalCount}회)"
        Log.i(TAG, message)
        showSmokingDetectedNotification(newTotalCount)
        triggerVibration()
        EventBus.sessionConfirmed.postValue(newTotalCount)
    }

    override fun onLogUpdate(logMessage: String) {
        // (이전과 동일)
        Log.d(TAG, "Log: $logMessage")
        EventBus.logUpdate.postValue(logMessage)
    }

    // --- ⬇️ 수정: onDestroy() (정적 플래그 리셋) ⬇️ ---
    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "SensorService destroyed")

        EventBus.cooldownResetRequest.removeObserver(cooldownObserver)

        isCollectingData = false
        currentCollectionLabel = null
        isTriggeredAnalysisRunning = false // ⬅️ 플래그 리셋

        analysisTimerJob?.cancel()
        collectionTimerJob?.cancel()

        if (!isInitialized) {
            serviceScope.cancel()
            return
        }

        stopHighSensorMode()

        try {
            if (wakeLock?.isHeld == true) {
                Log.w(TAG, "WakeLock was still held in onDestroy. Releasing now.")
                wakeLock?.release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing WakeLock in onDestroy", e)
        }

        if (isLoggingMode && loggingBuffer.isNotEmpty() && collectionLabel != null) {
            Log.d(TAG, "Logging finished. Saving ${loggingBuffer.size} data points.")
            saveBufferToCsv(loggingBuffer.toList(), collectionLabel!!)
        }

        // '자동화 루프' (BLE 서비스 재시작)
        if (!isLoggingMode && !isAlwaysOnMode) {
            Log.i(TAG, "Analysis complete. Restarting BluetoothService (Power-Save Mode).")
            val intent = Intent(this, BluetoothService::class.java)
            ContextCompat.startForegroundService(this, intent)
        }

        if (::featurePipeline.isInitialized) featurePipeline.stopProcessing()
        if (::onnxModel.isInitialized) onnxModel.close()
        serviceScope.cancel()
    }
    // --- ⬆️ 수정 완료 ⬆️ ---

    private fun saveBufferToCsv(data: List<SensorData>, label: String) {
        // (이전과 동일)
        CoroutineScope(Dispatchers.IO).launch {
            val csvHeader = "timestamp,gFx,gFy,gFz,accX,accY,accZ,gyroX,gyroY,gyroZ\n"
            val csvContent = StringBuilder().apply {
                append(csvHeader)
                data.forEach { d ->
                    append("${d.timestamp},${d.gFx},${d.gFy},${d.gFz},${d.accX},${d.accY},${d.accZ},${d.gyroX},${d.gyroY},${d.gyroZ}\n")
                }
            }
            try {
                val fileName = "${label}_${System.currentTimeMillis()}.csv"
                val file = File(applicationContext.filesDir, fileName)
                file.writeText(csvContent.toString())
                Log.i(TAG, "Successfully saved CSV to: ${file.absolutePath}")
            } catch (e: Exception) {
                Log.e(TAG, "Error saving CSV", e)
            }
        }
    }

    private fun showSmokingDetectedNotification(count: Int) {
        // (이전과 동일)
        val channelId = "smoking_warning_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "흡연 감지 경고", NotificationManager.IMPORTANCE_HIGH)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("흡연이 감지되었습니다!")
            .setContentText("오늘의 흡연 횟수: ${count}회")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(3, notification)
    }

    private fun triggerVibration() {
        // (이전과 동일)
        if (::vibrator.isInitialized) {
            val pattern = longArrayOf(0, 200, 100, 200)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        }
    }

    private fun startForegroundService() {
        // (이전과 동일)
        val channelId = CHANNEL_ID
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "흡연 감지/수집 서비스", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("흡연 감지 서비스")
            .setContentText("대기 중...")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String) {
        // (이전과 동일)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("흡연 감지/수집 서비스")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    override fun onBind(intent: Intent?): IBinder? = null
}