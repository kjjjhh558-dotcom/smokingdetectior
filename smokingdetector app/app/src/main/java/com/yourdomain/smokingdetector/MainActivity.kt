package com.yourdomain.smokingdetector

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.yourdomain.smokingdetector.databinding.ActivityMainBinding
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    // AppPreferences는 SmokingSessionManager.kt 파일 안에 정의되어 있습니다.
    // 여기서는 폰 앱의 UI 상태 저장용으로 별도로 사용합니다.
    // private lateinit var prefs: AppPreferences

    private val loggingDataReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == DataLayerListenerService.ACTION_LOGGING_DATA_RECEIVED) {
                intent.getByteArrayExtra("raw_data")?.let {
                    updateLogView("워치로부터 전체 데이터 수신! CSV 파일로 저장합니다...")
                    saveDataAsCsv(it)
                }
            }
        }
    }

    // 여러 권한을 요청하기 위한 런처
    private val requestMultiplePermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            permissions.entries.forEach {
                Log.d("MainActivity", "${it.key} = ${it.value}")
                if (!it.value) {
                    Toast.makeText(this, "${it.key} 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // CSV 저장을 위해 필요한 권한들을 요청합니다.
        checkAndRequestPermissions()
    }

    override fun onResume() {
        super.onResume()
        LocalBroadcastManager.getInstance(this).registerReceiver(
            loggingDataReceiver,
            IntentFilter(DataLayerListenerService.ACTION_LOGGING_DATA_RECEIVED)
        )
        updateLogView("데이터 수집을 위해 워치 앱을 실행해주세요.")
    }

    override fun onPause() {
        super.onPause()
        LocalBroadcastManager.getInstance(this).unregisterReceiver(loggingDataReceiver)
    }

    private fun saveDataAsCsv(data: ByteArray) {
        val sensorDataList = parseSensorData(data)
        if (sensorDataList.isEmpty()) {
            updateLogView("오류: 변환할 데이터가 없습니다.")
            return
        }

        val csvHeader = "timestamp,gFx,gFy,gFz,accX,accY,accZ,gyroX,gyroY,gyroZ\n"
        val csvContent = StringBuilder().apply {
            append(csvHeader)
            sensorDataList.forEach { d ->
                append("${d.timestamp},${d.gFx},${d.gFy},${d.gFz},${d.accX},${d.accY},${d.accZ},${d.gyroX},${d.gyroY},${d.gyroZ}\n")
            }
        }

        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val fileName = "smoking_data_$timestamp.csv"

            // ▼▼▼ 안드로이드 버전에 따라 저장 방식 분기 처리 ▼▼▼
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10 (API 29) 이상 방식
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                if (uri == null) throw Exception("Failed to create new MediaStore record.")
                resolver.openOutputStream(uri)?.use { it.write(csvContent.toString().toByteArray()) }

            } else {
                // Android 9 (API 28) 이하 구형 방식
                @Suppress("DEPRECATION")
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val file = File(downloadsDir, fileName)
                FileOutputStream(file).use { it.write(csvContent.toString().toByteArray()) }
            }

            Log.d("MainActivity", "Successfully saved CSV to Downloads: $fileName")
            updateLogView("CSV 저장 성공: $fileName")

        } catch (e: Exception) {
            Log.e("MainActivity", "Error saving CSV", e)
            updateLogView("오류: CSV 파일 저장 실패. 저장 권한을 확인해주세요.")
        }
    }

    private fun parseSensorData(data: ByteArray): List<SensorData> {
        val list = mutableListOf<SensorData>()
        val bais = ByteArrayInputStream(data)
        val dis = DataInputStream(bais)
        try {
            val count = dis.readInt()
            for (i in 0 until count) {
                val timestamp = dis.readLong()
                val gFx = dis.readFloat(); val gFy = dis.readFloat(); val gFz = dis.readFloat()
                val accX = dis.readFloat(); val accY = dis.readFloat(); val accZ = dis.readFloat()
                val gyroX = dis.readFloat(); val gyroY = dis.readFloat(); val gyroZ = dis.readFloat()
                list.add(SensorData(timestamp, gFx, gFy, gFz, accX, accY, accZ, gyroX, gyroY, gyroZ))
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Failed to parse sensor data", e)
        } finally {
            try { dis.close() } catch (e: Exception) {}
            try { bais.close() } catch (e: Exception) {}
        }
        return list
    }

    private fun checkAndRequestPermissions() {
        val permissionsToRequest = mutableListOf<String>()
        // Android 9 이하에서는 저장소 쓰기 권한이 필요
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        // Android 13 이상에서는 알림 권한이 필요
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            requestMultiplePermissionsLauncher.launch(permissionsToRequest.toTypedArray())
        }
    }

    private fun updateLogView(log: String) {
        // 스마트폰 앱의 UI 레이아웃에 tvLogView와 logScrollView가 있다고 가정
        // binding.tvLogView.append("\n$log")
        // binding.logScrollView.post { binding.logScrollView.fullScroll(View.FOCUS_DOWN) }
        Toast.makeText(this, log, Toast.LENGTH_LONG).show() // UI가 없으므로 간단히 토스트로 표시
    }
}