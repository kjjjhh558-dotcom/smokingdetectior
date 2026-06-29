package com.yourdomain.smokingdetector

import android.content.Context
import android.content.SharedPreferences

class AppPreferences(context: Context) {

    companion object {
        private const val PREFS_NAME = "smoking_detector_prefs"
        private const val KEY_SMOKING_COUNT = "smoking_count"
        // 3-Mode 저장을 위한 키
        private const val KEY_IS_ANALYSIS_MODE = "is_analysis_mode"
        private const val KEY_IS_ALWAYS_ON_MODE = "is_always_on_mode"
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // --- 흡연 횟수 저장 ---

    fun getSmokingCount(): Int {
        return prefs.getInt(KEY_SMOKING_COUNT, 0)
    }

    fun incrementSmokingCount(): Int {
        val newCount = getSmokingCount() + 1
        prefs.edit().putInt(KEY_SMOKING_COUNT, newCount).apply()
        return newCount
    }

    fun decrementSmokingCount(): Int {
        val currentCount = getSmokingCount()
        if (currentCount > 0) {
            val newCount = currentCount - 1
            prefs.edit().putInt(KEY_SMOKING_COUNT, newCount).apply()
            return newCount
        }
        return 0
    }

    // --- 3-Mode 설정 저장 ---

    /**
     * 메인 모드 저장 (true: 분석 모드, false: 수집 모드)
     */
    fun setIsAnalysisMode(isAnalysis: Boolean) {
        prefs.edit().putBoolean(KEY_IS_ANALYSIS_MODE, isAnalysis).apply()
    }

    /**
     * 메인 모드 불러오기 (기본값: true '분석 모드')
     */
    fun getIsAnalysisMode(): Boolean {
        return prefs.getBoolean(KEY_IS_ANALYSIS_MODE, true)
    }

    /**
     * 분석 모드 저장 (true: 상시 모드, false: 절전 모드)
     */
    fun setIsAlwaysOnMode(isAlwaysOn: Boolean) {
        prefs.edit().putBoolean(KEY_IS_ALWAYS_ON_MODE, isAlwaysOn).apply()
    }

    /**
     * 분석 모드 불러오기 (기본값: false '절전 모드')
     */
    fun getIsAlwaysOnMode(): Boolean {
        return prefs.getBoolean(KEY_IS_ALWAYS_ON_MODE, false)
    }
}