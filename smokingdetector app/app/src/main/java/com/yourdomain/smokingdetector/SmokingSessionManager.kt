package com.yourdomain.smokingdetector

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.text.SimpleDateFormat
import java.util.*
import kotlin.collections.ArrayList

enum class AppMode {
    BACKGROUND,
    FOREGROUND
}

object AppModeManager {
    var currentMode: AppMode = AppMode.BACKGROUND
}

class SmokingSessionManager(context: Context) {

    interface SessionListener {
        fun onSessionConfirmed(newTotalCount: Int)
        fun onLogUpdate(logMessage: String)
    }

    private var listener: SessionListener? = null
    fun setSessionListener(listener: SessionListener) {
        this.listener = listener
    }

    private val recentDetections = ArrayList<Boolean>()
    private var cooldownUntilTimestamp: Long = 0L
    private var consecutiveSmokingCount = 0

    private val prefs = AppPreferences(context)

    companion object {
        private const val DETECTION_BUFFER_SIZE = 15
        private const val CONFIRM_THRESHOLD = 3
        private const val COOLDOWN_MINUTES = 5
        private const val OVERRIDE_THRESHOLD = 10
    }

    fun addPredictionResult(label: Int, probability: Float) {
        val isSmoking = label == 1
        val logTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val probPercent = "%.1f%%".format(probability * 100)

        val statusText = if (isSmoking) "흡연 의심" else "비흡연"
        listener?.onLogUpdate("$logTime - $statusText (확률: $probPercent)")

        if (isSmoking) {
            consecutiveSmokingCount++
        } else {
            consecutiveSmokingCount = 0
        }

        recentDetections.add(isSmoking)
        if (recentDetections.size > DETECTION_BUFFER_SIZE) {
            recentDetections.removeAt(0)
        }

        checkSessionStatus()
    }

    private fun checkSessionStatus() {
        when (AppModeManager.currentMode) {
            AppMode.BACKGROUND -> checkBackgroundSession()
            AppMode.FOREGROUND -> checkForegroundSession()
        }
    }

    private fun checkBackgroundSession() {
        val lastDetection = recentDetections.lastOrNull() ?: return

        if (System.currentTimeMillis() >= cooldownUntilTimestamp && lastDetection) {
            listener?.onLogUpdate("--> [백그라운드] 심박수 트리거 후 흡연 동작 감지! 세션 확정!")
            confirmSession()
        }
    }

    private fun checkForegroundSession() {
        val currentTime = System.currentTimeMillis()
        val isCooldownActive = currentTime < cooldownUntilTimestamp

        if (consecutiveSmokingCount >= OVERRIDE_THRESHOLD) {
            if (isCooldownActive) {
                listener?.onLogUpdate("--> [포그라운드] 쿨다운 중이지만, 연속 감지로 카운트 추가!")
            }
            confirmSession()
            return
        }

        if (isCooldownActive) {
            val remainingSeconds = (cooldownUntilTimestamp - currentTime) / 1000
            listener?.onLogUpdate("--> [포그라운드] 쿨다운 활성화 중... (${remainingSeconds}초 남음)")
            return
        }

        val smokingDetectionsInBu_ffer = recentDetections.count { it }
        if (smokingDetectionsInBu_ffer >= CONFIRM_THRESHOLD) {
            listener?.onLogUpdate("--> [포그라운드] 흡연 의심 3회 이상! 세션 확정!")
            confirmSession()
        }
    }

    private fun confirmSession() {
        val newCount = prefs.incrementSmokingCount()
        cooldownUntilTimestamp = System.currentTimeMillis() + COOLDOWN_MINUTES * 60 * 1000

        recentDetections.clear()
        consecutiveSmokingCount = 0

        listener?.onSessionConfirmed(newCount)
    }

    fun getInitialCount(): Int {
        return prefs.getSmokingCount()
    }
}

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("smoking_app_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val MAX_LOG_ENTRIES = 200
    }

    private val todayDateString: String
        get() = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    fun getSmokingCount(): Int {
        resetIfNewDay()
        return prefs.getInt("count_$todayDateString", 0)
    }

    fun incrementSmokingCount(): Int {
        val currentCount = getSmokingCount()
        val newCount = currentCount + 1
        prefs.edit().putInt("count_$todayDateString", newCount).apply()
        return newCount
    }

    fun decrementSmokingCount(): Int {
        val currentCount = getSmokingCount()
        val newCount = if (currentCount > 0) currentCount - 1 else 0
        prefs.edit().putInt("count_$todayDateString", newCount).apply()
        return newCount
    }

    fun addLog(logMessage: String) {
        val logs = getLogs().toMutableList()
        logs.add(logMessage)

        while (logs.size > MAX_LOG_ENTRIES) {
            logs.removeAt(0)
        }

        val jsonLogs = gson.toJson(logs)
        prefs.edit().putString("logs_$todayDateString", jsonLogs).apply()
    }

    fun getLogs(): List<String> {
        resetIfNewDay()
        val jsonLogs = prefs.getString("logs_$todayDateString", null)
        return if (jsonLogs != null) {
            val type = object : TypeToken<List<String>>() {}.type
            gson.fromJson(jsonLogs, type)
        } else {
            emptyList()
        }
    }

    private fun resetIfNewDay() {
        val lastDate = prefs.getString("last_date", null)
        if (lastDate != todayDateString) {
            prefs.edit()
                .clear()
                .putString("last_date", todayDateString)
                .apply()
        }
    }
}