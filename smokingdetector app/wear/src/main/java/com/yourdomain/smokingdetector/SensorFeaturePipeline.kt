package com.yourdomain.smokingdetector

import android.util.Log
import kotlinx.coroutines.*
import java.util.LinkedList
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

data class SensorData(
    val timestamp: Long,
    val gFx: Float, val gFy: Float, val gFz: Float,
    val accX: Float, val accY: Float, val accZ: Float,
    val gyroX: Float, val gyroY: Float, val gyroZ: Float
)

class SensorFeaturePipeline(
    private val onPrediction: (Pair<Int, Float>) -> Unit,
    private val inferenceAction: (FloatArray) -> Pair<Int, Float>,
    private val onProgressUpdate: (current: Int, max: Int) -> Unit
) {
    companion object {
        private const val SENSOR_DELAY_HZ = 10
        // ▼▼▼ 80초 윈도우, 20초 슬라이딩으로 상수 재설정 ▼▼▼
        const val WINDOW_SIZE = 800      // 80초 (10Hz * 80s)
        const val STEP_SIZE = 200        // 20초 (10Hz * 20s)
        const val SHORT_WINDOW_SIZE = 100
        const val SHORT_STEP_SIZE = 25
        private const val PROCESSING_INTERVAL_MS = 1000L // 1초마다 루프 실행
    }

    private val scope = CoroutineScope(Dispatchers.Default)
    private var processingJob: Job? = null
    var isProcessing = false

    private val sensorDataBuffer = LinkedList<SensorData>()

    fun startProcessing() {
        if (isProcessing) return
        isProcessing = true
        synchronized(sensorDataBuffer) {
            sensorDataBuffer.clear()
        }
        processingJob = processDataLoop()
    }

    fun stopProcessing() {
        isProcessing = false
        processingJob?.cancel()
        processingJob = null
    }

    fun addSensorData(data: SensorData) {
        synchronized(sensorDataBuffer) {
            sensorDataBuffer.add(data)
            // 버퍼가 너무 커지는 것을 방지
            while (sensorDataBuffer.size > WINDOW_SIZE + STEP_SIZE) {
                sensorDataBuffer.removeFirst()
            }
        }
    }

    private fun processDataLoop() = scope.launch {
        while (isProcessing) {
            var dataToProcess: List<SensorData>? = null

            synchronized(sensorDataBuffer) {
                // 버퍼에 분석할 데이터(80초)가 충분히 쌓였는지 확인
                if (sensorDataBuffer.size >= WINDOW_SIZE) {
                    dataToProcess = sensorDataBuffer.take(WINDOW_SIZE)
                    // 20초(STEP_SIZE) 만큼 버퍼의 맨 앞 데이터를 제거
                    repeat(STEP_SIZE) {
                        if (sensorDataBuffer.isNotEmpty()) sensorDataBuffer.removeFirst()
                    }
                }
            }

            dataToProcess?.let { data ->
                // ▼▼▼ 80초 데이터에 맞는 다중 스케일 특징 추출 함수 다시 사용 ▼▼▼
                val features = extractMultiScaleFeatures(data)
                if (features.isNotEmpty()) {
                    val result = inferenceAction(features)
                    withContext(Dispatchers.Main) {
                        onPrediction(result)
                    }
                }
            }

            withContext(Dispatchers.Main) {
                onProgressUpdate(synchronized(sensorDataBuffer) { sensorDataBuffer.size }, WINDOW_SIZE)
            }

            delay(PROCESSING_INTERVAL_MS)
        }
    }

    // ▼▼▼ 80초 데이터 분석을 위한 다중 스케일 특징 추출 함수 복원 ▼▼▼
    private fun extractMultiScaleFeatures(data: List<SensorData>): FloatArray {
        if (data.size < WINDOW_SIZE) return floatArrayOf()
        val shortFeaturesInLong = mutableListOf<FloatArray>()
        val puffEvents = mutableListOf<Int>()
        for (j in 0..data.size - SHORT_WINDOW_SIZE step SHORT_STEP_SIZE) {
            val shortSegment = data.subList(j, j + SHORT_WINDOW_SIZE)
            val shortFeat = extractBasicFeatures(shortSegment)
            if (shortFeat.isNotEmpty()) {
                shortFeaturesInLong.add(shortFeat)
                val accMag = shortSegment.map { sqrt(it.accX.pow(2) + it.accY.pow(2) + it.accZ.pow(2)) }
                if (accMag.isNotEmpty()) {
                    val mean = accMag.average().toFloat()
                    val std = accMag.map { it.toDouble() }.stdDev().toFloat()
                    val threshold = mean + 2 * std
                    if ((accMag.maxOrNull() ?: 0f) > threshold) {
                        puffEvents.add(j)
                    }
                }
            }
        }
        if (shortFeaturesInLong.isEmpty()) return floatArrayOf()
        val numFeatures = shortFeaturesInLong.first().size
        val meanFeat = FloatArray(numFeatures) { i -> shortFeaturesInLong.map { it[i] }.average().toFloat() }
        val stdFeat = FloatArray(numFeatures) { i -> shortFeaturesInLong.map { it[i].toDouble() }.stdDev().toFloat() }
        val patternFeatures = calculatePatternFeatures(puffEvents)
        return meanFeat + stdFeat + patternFeatures
    }

    private fun extractBasicFeatures(segment: List<SensorData>): FloatArray {
        if (segment.isEmpty()) return floatArrayOf()
        val features = mutableListOf<Float>()
        val dataColumns = listOf(
            segment.map { it.gFx.toDouble() }, segment.map { it.gFy.toDouble() }, segment.map { it.gFz.toDouble() },
            segment.map { it.accX.toDouble() }, segment.map { it.accY.toDouble() }, segment.map { it.accZ.toDouble() },
            segment.map { it.gyroX.toDouble() }, segment.map { it.gyroY.toDouble() }, segment.map { it.gyroZ.toDouble() }
        )
        for (column in dataColumns) {
            if (column.isNotEmpty()) {
                features.addAll(listOf(
                    column.average().toFloat(),
                    column.stdDev().toFloat(),
                    ((column.maxOrNull() ?: 0.0) - (column.minOrNull() ?: 0.0)).toFloat(),
                    (column.percentile(75.0) - column.percentile(25.0)).toFloat()
                ))
            } else {
                features.addAll(listOf(0f, 0f, 0f, 0f))
            }
        }
        val accMag = segment.map { sqrt(it.accX.pow(2) + it.accY.pow(2) + it.accZ.pow(2).toDouble()) }
        val gyroMag = segment.map { sqrt(it.gyroX.pow(2) + it.gyroY.pow(2) + it.gyroZ.pow(2).toDouble()) }
        listOf(accMag, gyroMag).forEach { mag ->
            if (mag.isNotEmpty()) {
                val magAsDouble = mag.map { it.toDouble() }
                features.addAll(listOf(magAsDouble.average().toFloat(), magAsDouble.stdDev().toFloat()))
            } else {
                features.addAll(listOf(0f, 0f))
            }
        }
        return features.toFloatArray()
    }

    private fun calculatePatternFeatures(puffEvents: List<Int>): FloatArray {
        if (puffEvents.size < 2) return FloatArray(8) { 0f }
        val intervals = (1 until puffEvents.size).map { (puffEvents[it] - puffEvents[it - 1]) * (1f / SENSOR_DELAY_HZ) }
        if (intervals.isEmpty()) return FloatArray(8) { 0f }
        val intervalsAsDouble = intervals.map { it.toDouble() }
        val avgInterval = intervalsAsDouble.average().toFloat()
        val intervalStd = intervalsAsDouble.stdDev().toFloat()
        return floatArrayOf(
            avgInterval,
            intervalStd,
            intervalStd / (avgInterval + 1e-6f),
            puffEvents.size / (WINDOW_SIZE.toFloat() / SENSOR_DELAY_HZ),
            intervals.count { it < 5.0 }.toFloat() / intervals.size,
            intervals.count { it > 15.0 }.toFloat() / intervals.size,
            intervals.maxOrNull() ?: 0f,
            intervals.minOrNull() ?: 0f
        )
    }
}

fun List<Double>.stdDev(): Double {
    if (this.size < 2) return 0.0
    val mean = this.average()
    return sqrt(this.sumOf { (it - mean).pow(2) } / this.size)
}

fun List<Double>.percentile(percentile: Double): Double {
    if (this.isEmpty()) return 0.0
    val sorted = this.sorted()
    val k = (sorted.size - 1) * (percentile / 100.0)
    val f = floor(k)
    val c = ceil(k)
    if (f == c) return sorted[k.toInt()]
    val d0 = sorted[f.toInt()] * (c - k)
    val d1 = sorted[c.toInt()] * (k - f)
    return d0 + d1
}