package com.yourdomain.smokingdetector

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
    }

    private lateinit var modeSwitch: SwitchMaterial
    private lateinit var modeSwitchLabel: TextView

    private lateinit var analysisLayout: LinearLayout
    private lateinit var powerSaveSwitch: SwitchMaterial
    private lateinit var powerSaveSwitchLabel: TextView
    private lateinit var countTextView: TextView
    private lateinit var statusTextView: TextView
    private lateinit var decrementButton: Button
    private lateinit var incrementButton: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var resetCooldownButton: Button

    private lateinit var collectionLayout: LinearLayout
    private lateinit var collectionStatusTextView: TextView
    private lateinit var collectSmokingButton: Button
    private lateinit var collectNonSmokingButton: Button
    private lateinit var stopCollectionButton: Button

    private lateinit var prefs: AppPreferences

    private var isAnalysisMode = true
    private var isAlwaysOnMode = false

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            if (permissions.all { it.value }) {
                Log.d(TAG, "All permissions granted after request.")
                handlePermissionsGranted()
            } else {
                Log.w(TAG, "Permissions denied after request.")
                handlePermissionsDenied()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wear_main)

        prefs = AppPreferences(this)
        initializeViews()
        setupListeners()
        setupObservers()

        modeSwitch.isEnabled = false
        powerSaveSwitch.isEnabled = false
        analysisLayout.visibility = View.GONE
        collectionLayout.visibility = View.GONE
        statusTextView.text = "권한 확인 중..."
    }

    override fun onStart() {
        super.onStart()
        Log.d(TAG, "onStart: App is visible.")

        if (checkPermissions()) {
            Log.d(TAG, "Permissions already granted.")
            handlePermissionsGranted()
        } else {
            Log.d(TAG, "Permissions not granted. Requesting...")
            statusTextView.text = "서비스를 위해 권한이 필요합니다."
            requestPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        Log.d(TAG, "onResume: App is interactive.")
        if(isAnalysisMode && modeSwitch.isEnabled) {
            updateCountUI(prefs.getSmokingCount())
        }
    }

    override fun onPause() {
        super.onPause()
        Log.d(TAG, "onPause: App is pausing. Services continue running.")
    }

    override fun onStop() {
        super.onStop()
        Log.d(TAG, "onStop: App is no longer visible. Services continue running.")
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "onDestroy: App is fully destroyed.")
        stopAllServices()
    }

    private fun initializeViews() {
        modeSwitch = findViewById(R.id.modeSwitch)
        modeSwitchLabel = findViewById(R.id.modeSwitchLabel)

        analysisLayout = findViewById(R.id.analysisLayout)
        powerSaveSwitch = findViewById(R.id.powerSaveSwitch)
        powerSaveSwitchLabel = findViewById(R.id.powerSaveSwitchLabel)
        countTextView = findViewById(R.id.countTextView)
        statusTextView = findViewById(R.id.statusTextView)
        decrementButton = findViewById(R.id.decrementButton)
        incrementButton = findViewById(R.id.incrementButton)
        progressBar = findViewById(R.id.progressBar)
        resetCooldownButton = findViewById(R.id.resetCooldownButton)

        collectionLayout = findViewById(R.id.collectionLayout)
        collectionStatusTextView = findViewById(R.id.collectionStatusTextView)
        collectSmokingButton = findViewById(R.id.collectSmokingButton)
        collectNonSmokingButton = findViewById(R.id.collectNonSmokingButton)
        stopCollectionButton = findViewById(R.id.stopCollectionButton)
    }

    private fun setupListeners() {
        modeSwitch.setOnCheckedChangeListener { _, isChecked ->
            isAnalysisMode = isChecked
            prefs.setIsAnalysisMode(isAnalysisMode)
            updateUIVisibility()

            if (isAnalysisMode) {
                startCorrectAnalysisService()
            } else {
                stopAllServices()
            }
        }

        powerSaveSwitch.setOnCheckedChangeListener { _, isChecked ->
            isAlwaysOnMode = !isChecked
            prefs.setIsAlwaysOnMode(isAlwaysOnMode)
            updateUIVisibility()

            if (isAnalysisMode) {
                startCorrectAnalysisService()
            }
        }

        decrementButton.setOnClickListener {
            val newCount = prefs.decrementSmokingCount()
            updateCountUI(newCount)
        }
        incrementButton.setOnClickListener {
            val newCount = prefs.incrementSmokingCount()
            updateCountUI(newCount)
        }

        collectSmokingButton.setOnClickListener { startCollection("smoking") }
        collectNonSmokingButton.setOnClickListener { startCollection("non_smoking") }
        stopCollectionButton.setOnClickListener { stopCollection() }

        resetCooldownButton.setOnClickListener {
            if (isAnalysisMode) {
                Log.d(TAG, "Reset Cooldown Button clicked.")
                EventBus.cooldownResetRequest.postValue(true)
                Toast.makeText(this, "쿨다운 해제 요청", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupObservers() {
        EventBus.logUpdate.observe(this, Observer { logMessage ->
            if (isAnalysisMode) {
                statusTextView.text = logMessage
            }
        })
        EventBus.sessionConfirmed.observe(this, Observer { newCount ->
            if (isAnalysisMode) {
                updateCountUI(newCount)
                statusTextView.text = "흡연 감지!"
            }
        })
        EventBus.progressUpdate.observe(this, Observer { (current, max) ->
            if (isAnalysisMode) {
                progressBar.max = max
                progressBar.progress = current
            }
        })

        EventBus.collectionTimerUpdate.observe(this, Observer { seconds ->
            if (!isAnalysisMode) {
                if (stopCollectionButton.isEnabled) {
                    collectionStatusTextView.text = "수집 시간: $seconds 초"
                }
            }
        })
    }

    private fun updateUIVisibility() {
        if (isAnalysisMode) {
            modeSwitchLabel.text = "분석 모드"
            analysisLayout.visibility = View.VISIBLE
            collectionLayout.visibility = View.GONE

            if (isAlwaysOnMode) {
                powerSaveSwitchLabel.text = "상시 모드"
                powerSaveSwitch.isChecked = false
                statusTextView.text = "상시 감지 동작 중"
            } else {
                powerSaveSwitchLabel.text = "절전 모드"
                powerSaveSwitch.isChecked = true
                statusTextView.text = "절전 모드 (연기 감지 대기)"
            }
            updateCountUI(prefs.getSmokingCount())

        } else {
            modeSwitchLabel.text = "수집 모드"
            analysisLayout.visibility = View.GONE
            collectionLayout.visibility = View.VISIBLE
            collectionStatusTextView.text = "수집 대기 중"
            collectSmokingButton.isEnabled = true
            collectNonSmokingButton.isEnabled = true
            stopCollectionButton.isEnabled = false
        }
    }

    private fun updateCountUI(count: Int) {
        countTextView.text = "흡연: ${count}회"
    }

    private fun startCollection(label: String) {
        collectionStatusTextView.text = "'${label}' 수집 시작..."
        collectSmokingButton.isEnabled = false
        collectNonSmokingButton.isEnabled = false
        stopCollectionButton.isEnabled = true

        stopBluetoothService()

        startSensorService(
            isAnalysis = false,
            isAlwaysOn = false,
            isLogging = true,
            label = label
        )
    }

    private fun stopCollection() {
        collectionStatusTextView.text = "파일 저장 중..."
        collectSmokingButton.isEnabled = true
        collectNonSmokingButton.isEnabled = true
        stopCollectionButton.isEnabled = false
        stopSensorService()
    }

    private fun startSensorService(isAnalysis: Boolean, isAlwaysOn: Boolean, isLogging: Boolean, label: String?) {
        val intent = Intent(this, SensorService::class.java).apply {
            putExtra("is_analysis_mode", isAnalysis)
            putExtra("is_always_on_mode", isAlwaysOn)
            putExtra("is_logging_mode", isLogging)
            putExtra("collection_label", label)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopSensorService() {
        stopService(Intent(this, SensorService::class.java))
    }

    private fun startBluetoothService() {
        Log.d(TAG, "Starting BluetoothService for Power-Save mode.")
        val intent = Intent(this, BluetoothService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopBluetoothService() {
        Log.d(TAG, "Stopping BluetoothService.")
        stopService(Intent(this, BluetoothService::class.java))
    }

    private fun startCorrectAnalysisService() {
        if (isAlwaysOnMode) {
            stopBluetoothService()
            startSensorService(
                isAnalysis = true,
                isAlwaysOn = true,
                isLogging = false,
                label = null
            )
        } else {
            stopSensorService()
            startBluetoothService()
        }
    }

    private fun stopAllServices() {
        stopSensorService()
        stopBluetoothService()
    }

    // --- ⬇️ 수정: handlePermissionsGranted() (UI 동기화 로직 3단계) ⬇️ ---
    private fun handlePermissionsGranted() {
        modeSwitch.isEnabled = true
        powerSaveSwitch.isEnabled = true
        resetCooldownButton.isEnabled = true

        if (SensorService.isCollectingData) {
            // 1. (이전과 동일) '수집 중' 상태 복원
            Log.d(TAG, "Syncing UI: Service is already collecting data.")
            isAnalysisMode = false
            isAlwaysOnMode = prefs.getIsAlwaysOnMode()
            modeSwitch.isChecked = false
            powerSaveSwitch.isChecked = !isAlwaysOnMode
            updateUIVisibility()
            collectionStatusTextView.text = "'${SensorService.currentCollectionLabel ?: "데이터"}' 수집 중..."
            collectSmokingButton.isEnabled = false
            collectNonSmokingButton.isEnabled = false
            stopCollectionButton.isEnabled = true

        } else if (SensorService.isTriggeredAnalysisRunning) {
            // 2. ▼▼▼ '5분 분석 중' 상태 복원 (핵심) ▼▼▼
            Log.d(TAG, "Syncing UI: Service is in 5-minute triggered analysis.")
            isAnalysisMode = true
            isAlwaysOnMode = false // '절전 모드'에서 트리거됨

            modeSwitch.isChecked = true
            powerSaveSwitch.isChecked = true // '절전' 스위치 On

            updateUIVisibility()

            // UI 텍스트만 덮어쓰기
            statusTextView.text = "연기 감지! (5분 분석 중)"
            // (startCorrectAnalysisService()를 호출하지 않아 서비스가 유지됨)

        } else {
            // 3. (이전과 동일) '유휴' 상태
            Log.d(TAG, "Syncing UI: Service is idle. Loading from Prefs.")
            isAnalysisMode = prefs.getIsAnalysisMode()
            isAlwaysOnMode = prefs.getIsAlwaysOnMode()

            modeSwitch.isChecked = isAnalysisMode
            powerSaveSwitch.isChecked = !isAlwaysOnMode

            updateUIVisibility()

            if (isAnalysisMode) {
                startCorrectAnalysisService()
            } else {
                stopAllServices()
            }
        }
    }
    // --- ⬆️ 수정 완료 ⬆️ ---

    private fun handlePermissionsDenied() {
        // (이전과 동일)
        statusTextView.text = "권한이 거부되어 앱을 사용할 수 없습니다."
        modeSwitch.isEnabled = false
        powerSaveSwitch.isEnabled = false
        resetCooldownButton.isEnabled = false
        analysisLayout.visibility = View.GONE
        collectionLayout.visibility = View.GONE
        statusTextView.visibility = View.VISIBLE
    }

    private fun checkPermissions(): Boolean {
        // (이전과 동일 - 모든 권한 포함)
        val permissionsToRequest = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.BODY_SENSORS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        }
        return permissionsToRequest.isEmpty()
    }

    private fun requestPermissions() {
        // (이전과 동일 - 모든 권한 포함)
        val permissionsToRequest = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.BODY_SENSORS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            requestPermissionLauncher.launch(permissionsToRequest.toTypedArray())
        }
    }
}