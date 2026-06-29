package com.yourdomain.smokingdetector

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.*

class SmokingSessionManager(context: Context) {

    companion object {
        private const val TAG = "SmokingSessionManager"
        private const val SESSION_COOLDOWN_MS = 300_000L // 5분
        private const val SMOKING_PROBABILITY_THRESHOLD = 0.7 // 70%
    }

    private val prefs = AppPreferences(context)
    private var listener: SessionListener? = null

    private var lastSessionConfirmedTime: Long = 0L

    interface SessionListener {
        fun onSessionConfirmed(newTotalCount: Int)
        fun onLogUpdate(logMessage: String)
    }

    fun setSessionListener(listener: SessionListener) {
        this.listener = listener
    }

    fun addPredictionResult(label: Int, probability: Float) {
        val currentTime = System.currentTimeMillis()
        val timeString = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(currentTime))

        val logMessage: String

        if (label == 1 && probability >= SMOKING_PROBABILITY_THRESHOLD) {

            if (currentTime - lastSessionConfirmedTime < SESSION_COOLDOWN_MS) {
                logMessage = "$timeString - 흡연 감지 (쿨다운)"
                Log.d(TAG, "Cooldown active. Ignoring prediction.")

            } else {
                Log.i(TAG, "SESSION CONFIRMED: Single prediction threshold met.")
                lastSessionConfirmedTime = currentTime

                val newCount = prefs.incrementSmokingCount()

                logMessage = "$timeString - 흡연 감지! (카운트: $newCount)"
                listener?.onSessionConfirmed(newCount)
            }

        } else {
            logMessage = "$timeString - 비흡연 (%.1f%%)".format(probability * 100)
        }

        Log.d(TAG, logMessage)
        listener?.onLogUpdate(logMessage)
    }

    // --- ⬇️ 추가: '쿨다운' 강제 해제 함수 ⬇️ ---
    /**
     * MainActivity로부터 쿨다운 해제 요청을 받으면 호출됩니다.
     */
    fun resetCooldown() {
        // 쿨다운이 걸려 있을 때만 작동
        if (System.currentTimeMillis() - lastSessionConfirmedTime < SESSION_COOLDOWN_MS) {
            lastSessionConfirmedTime = 0L // 쿨다운 타이머 리셋
            Log.i(TAG, "Cooldown has been manually reset by user.")

            // UI에 즉시 피드백
            listener?.onLogUpdate("쿨다운 해제됨 (감지 가능)")
        }
    }
    // --- ⬆️ 추가 완료 ⬆️ ---
}