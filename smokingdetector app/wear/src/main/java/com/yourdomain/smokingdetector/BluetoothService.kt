package com.yourdomain.smokingdetector

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor // ⬅️ 1. Descriptor 임포트
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.UUID

class BluetoothService : Service() {

    companion object {
        private const val TAG = "BluetoothService"
        private const val NOTIFICATION_ID = 3
        private const val CHANNEL_ID = "ble_service_channel"

        private const val TARGET_DEVICE_ADDRESS = "C4:BE:84:23:AF:7F"

        // AT-09/HM-10 UART UUIDs
        private val UART_SERVICE_UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        private val UART_RX_TX_CHAR_UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")

        // --- ⬇️ 2. 'Notify' 활성화를 위한 표준 CCCD UUID 추가 ⬇️ ---
        /**
         * Client Characteristic Configuration Descriptor (CCCD) UUID
         * (Notify/Indicate 활성화에 필수)
         */
        private val CCC_DESCRIPTOR_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        // --- ⬆️ 추가 완료 ⬆️ ---

        const val ACTION_SMOKE_DETECTED = "com.yourdomain.smokingdetector.SMOKE_DETECTED"
    }

    private lateinit var bluetoothManager: BluetoothManager
    private var bluetoothAdapter: BluetoothAdapter? = null
    private val bleScanner by lazy { bluetoothAdapter?.bluetoothLeScanner }
    private var bluetoothGatt: BluetoothGatt? = null

    private var isScanning = false
    private var isConnected = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "BluetoothService created.")
        bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "BluetoothService started.")
        startForegroundService()

        if (!checkPermissions()) {
            Log.e(TAG, "BLE Permissions not granted. Stopping service.")
            stopSelf()
            return START_NOT_STICKY
        }

        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
            Log.e(TAG, "Bluetooth is not enabled. Stopping service.")
            stopSelf()
            return START_NOT_STICKY
        }

        connectDirectly()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun connectDirectly() {
        if (isConnected || !checkPermissions()) return
        try {
            val device = bluetoothAdapter?.getRemoteDevice(TARGET_DEVICE_ADDRESS)
            if (device == null) {
                Log.e(TAG, "Device not found with provided address. Falling back to scan.")
                startBleScan()
                return
            }
            Log.i(TAG, "Attempting direct connection to $TARGET_DEVICE_ADDRESS")
            updateNotification("연기 감지기 연결 중...")
            bluetoothGatt = device.connectGatt(this, false, gattCallback)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Invalid Bluetooth address provided. Falling back to scan.", e)
            startBleScan()
        }
    }


    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            super.onScanResult(callbackType, result)
            Log.i(TAG, "Target device found via SCAN: $TARGET_DEVICE_ADDRESS. Connecting...")
            stopBleScan()
            connectToDevice(result.device)
        }
        override fun onScanFailed(errorCode: Int) {
            Log.e(TAG, "BLE Scan failed with error code: $errorCode")
            handler.postDelayed({ startBleScan() }, 5000)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        if (isScanning || isConnected || !checkPermissions()) return
        val scanFilter = ScanFilter.Builder()
            .setDeviceAddress(TARGET_DEVICE_ADDRESS)
            .build()
        val scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        isScanning = true
        bleScanner?.startScan(listOf(scanFilter), scanSettings, scanCallback)
        updateNotification("연기 감지기 스캔 중... (Fallback)")
        Log.d(TAG, "Starting BLE scan for $TARGET_DEVICE_ADDRESS (Fallback)")
        handler.postDelayed({
            if (isScanning) {
                Log.w(TAG, "Scan timeout. Retrying direct connection.")
                stopBleScan()
                connectDirectly()
            }
        }, 15000)
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        if (isScanning && checkPermissions()) {
            isScanning = false
            bleScanner?.stopScan(scanCallback)
            Log.d(TAG, "BLE scan stopped.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        if (checkPermissions()) {
            updateNotification("연기 감지기 연결 중...")
            bluetoothGatt = device.connectGatt(this, false, gattCallback)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "Connected to GATT server.")
                isConnected = true
                updateNotification("연기 감지기 연결됨 (대기)")
                if (checkPermissions()) {
                    handler.postDelayed({ gatt.discoverServices() }, 500)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Log.w(TAG, "Disconnected from GATT server.")
                isConnected = false
                bluetoothGatt?.close()
                bluetoothGatt = null
                handler.postDelayed({ connectDirectly() }, 2000)
            }
        }

        // --- ⬇️ 3. 수정: onServicesDiscovered (Descriptor 작성 로직 추가) ⬇️ ---
        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val service = gatt.getService(UART_SERVICE_UUID)
            if (service == null) {
                Log.e(TAG, "UART Service (ffe0) not found!")
                gatt.disconnect()
                return
            }
            val characteristic = service.getCharacteristic(UART_RX_TX_CHAR_UUID)
            if (characteristic == null) {
                Log.e(TAG, "UART RX/TX Characteristic (ffe1) not found!")
                gatt.disconnect()
                return
            }

            if (checkPermissions()) {
                // 1단계: OS에 알림 켜기
                gatt.setCharacteristicNotification(characteristic, true)

                // 2단계: 모듈(AT-09)에 알림 켜기
                val descriptor = characteristic.getDescriptor(CCC_DESCRIPTOR_UUID)
                if (descriptor != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        // Android 13+
                        gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        // Android 12 이하
                        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        gatt.writeDescriptor(descriptor)
                    }
                    Log.d(TAG, "Writing CCCD Descriptor to enable notifications...")
                } else {
                    Log.e(TAG, "CCCD Descriptor (2902) not found!")
                    gatt.disconnect()
                }
            }
        }
        // --- ⬆️ 수정 완료 ⬆️ ---

        // --- ⬇️ 4. 추가: onDescriptorWrite (구독 완료 콜백) ⬇️ ---
        override fun onDescriptorWrite(gatt: BluetoothGatt?, descriptor: BluetoothGattDescriptor?, status: Int) {
            super.onDescriptorWrite(gatt, descriptor, status)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "Subscribed to UART RX/TX. Ready to receive data.")
            } else {
                Log.e(TAG, "Failed to write descriptor! Status: $status")
            }
        }
        // --- ⬆️ 추가 완료 ⬆️ ---

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            handleDataReceived(value)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            handleDataReceived(characteristic.value)
        }
    }

    private fun handleDataReceived(data: ByteArray?) {
        if (data == null) return

        try {
            val receivedString = String(data, Charsets.UTF_8).trim()
            Log.d(TAG, "Received data: $receivedString")

            if (receivedString.contains("SMOKE_DETECTED")) {
                Log.i(TAG, "!!! SMOKE DETECTED !!! Triggering SensorService.")

                val sensorServiceIntent = Intent(this, SensorService::class.java).apply {
                    putExtra("is_analysis_mode", true)
                    putExtra("is_always_on_mode", false)
                    putExtra("is_logging_mode", false)
                    putExtra("triggered_by_smoke", true)
                }
                ContextCompat.startForegroundService(this, sensorServiceIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing received data", e)
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "BluetoothService destroyed.")
        stopBleScan()
        if (checkPermissions()) {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        }
        handler.removeCallbacksAndMessages(null)
    }

    private fun checkPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun startForegroundService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "BLE 감시 서비스", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("흡연 감지 서비스")
            .setContentText("절전 모드 (BLE 감시)")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()

        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        startForeground(NOTIFICATION_ID, notification, serviceType)
    }

    private fun updateNotification(text: String) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("흡연 감지 서비스")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}