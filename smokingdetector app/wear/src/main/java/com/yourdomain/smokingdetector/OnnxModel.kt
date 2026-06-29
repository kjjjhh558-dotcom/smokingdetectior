package com.yourdomain.smokingdetector

import android.content.Context
import android.util.Log
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.util.*
import kotlin.use

class OnnxModel(context: Context) {

    private var ortSession: OrtSession?
    private val ortEnvironment = OrtEnvironment.getEnvironment()
    private val inputName: String

    companion object {
        private const val MODEL_FILE = "smoking_model_final.onnx"
    }

    init {
        val modelBytes = context.assets.open(MODEL_FILE).readBytes()
        ortSession = ortEnvironment.createSession(modelBytes, OrtSession.SessionOptions())
        inputName = ortSession?.inputNames?.iterator()?.next() ?: "input"
    }

    fun predict(features: FloatArray): Pair<Int, Float> {
        Log.d("OnnxModel", "Predicting with ${features.size} features.")
        try {
            ortSession?.let { session ->
                val tensor = OnnxTensor.createTensor(
                    ortEnvironment,
                    FloatBuffer.wrap(features),
                    longArrayOf(1, features.size.toLong())
                )

                tensor.use {
                    val outputs = session.run(Collections.singletonMap(inputName, it))
                    outputs.use {
                        if (outputs.size() > 1) {
                            val probabilitiesTensor = outputs[1]
                            if (probabilitiesTensor is OnnxTensor && probabilitiesTensor.info.type == OnnxJavaType.FLOAT) {
                                val probabilities = probabilitiesTensor.floatBuffer.array()
                                if (probabilities.isNotEmpty()) {
                                    val predictedLabel = probabilities.indices.maxByOrNull { probabilities[it] } ?: -1
                                    val probability = if (predictedLabel != -1) probabilities[predictedLabel] else 0.0f
                                    Log.d("OnnxModel", "Prediction SUCCESS: Label=$predictedLabel, Prob=$probability")
                                    return Pair(predictedLabel, probability)
                                }
                            }
                        }

                        val firstOutput = outputs[0]
                        if (firstOutput is OnnxTensor && firstOutput.info.type == OnnxJavaType.INT64) {
                            val predictedLabel = firstOutput.longBuffer.get(0).toInt()
                            Log.d("OnnxModel", "Prediction SUCCESS: Label=$predictedLabel (from INT64)")
                            return Pair(predictedLabel, 1.0f)
                        }
                        Log.e("OnnxModel", "Failed to get valid output from model. Output count: ${outputs.size()}")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("OnnxModel", "Prediction FAILED!", e)
        }

        return Pair(-1, 0.0f)
    }

    fun close() {
        ortSession?.close()
        ortEnvironment.close()
    }
}