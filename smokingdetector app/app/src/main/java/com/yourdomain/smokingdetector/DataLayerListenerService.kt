package com.yourdomain.smokingdetector

import android.content.Intent
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService

class DataLayerListenerService : WearableListenerService() {

    companion object {
        const val SENSOR_DATA_PATH = "/sensor_data"
        const val LOGGING_DATA_PATH = "/logging_data" // 새 경로
        const val ACTION_LOGGING_DATA_RECEIVED = "com.yourdomain.smokingdetector.LOGGING_DATA_RECEIVED"
        private const val TAG = "DataLayerListener"
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val path = messageEvent.path
        val data = messageEvent.data
        Log.d(TAG, "Message received on path: $path, size: ${data?.size ?: 0}")

        when (path) {
            SENSOR_DATA_PATH -> {
                // 이 경로는 이제 사용하지 않으므로 비워두거나 로그만 남깁니다.
                Log.d(TAG, "Ignoring message from old path: $path")
            }
            LOGGING_DATA_PATH -> {
                // 새로 추가된 로깅 데이터 처리
                if (data != null) {
                    val intent = Intent(ACTION_LOGGING_DATA_RECEIVED).apply {
                        putExtra("raw_data", data)
                    }
                    LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
                } else {
                    Log.w(TAG, "Received null data on $path")
                }
            }
        }
    }
}