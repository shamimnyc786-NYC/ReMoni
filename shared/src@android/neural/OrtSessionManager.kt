package com.shamim.remotemonitor.neural

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Single shared ONNX Runtime Mobile environment for all neural backends.
 * Sessions try NNAPI first and fall back to CPU; every failure degrades to
 * null so callers fall back to heuristic extractors. Never throws.
 */
object OrtSessionManager {
    private val env: OrtEnvironment? by lazy {
        if (isEmulatorX86()) {
            null
        } else {
            runCatching { OrtEnvironment.getEnvironment() }.getOrNull()
        }
    }

    private fun isEmulatorX86(): Boolean {
        val supportedAbis = android.os.Build.SUPPORTED_ABIS
        val isX86 = supportedAbis.any { it.contains("x86") }
        val isEmulator = android.os.Build.FINGERPRINT.contains("sdk_gphone") ||
                android.os.Build.FINGERPRINT.startsWith("generic") ||
                android.os.Build.FINGERPRINT.startsWith("unknown") ||
                android.os.Build.MODEL.contains("google_sdk") ||
                android.os.Build.MODEL.contains("Emulator") ||
                android.os.Build.HARDWARE.contains("goldfish") ||
                android.os.Build.HARDWARE.contains("ranchu") ||
                android.os.Build.PRODUCT.contains("sdk_gphone")
        return isX86 && isEmulator
    }

    private val sessions = ConcurrentHashMap<String, OrtSession>()

    /** Loads (and caches) a session for [modelPath], or null when unavailable. */
    @Synchronized
    fun loadModel(modelPath: String): OrtSession? {
        sessions[modelPath]?.let { return it }
        val environment = env ?: return null
        val session = runCatching { createSession(environment, modelPath, useNnapi = true) }
            .getOrNull()
            ?: runCatching { createSession(environment, modelPath, useNnapi = false) }.getOrNull()
            ?: return null
        sessions[modelPath] = session
        return session
    }

    @Synchronized
    fun closeAll() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
    }

    private fun createSession(
        environment: OrtEnvironment,
        modelPath: String,
        useNnapi: Boolean,
    ): OrtSession {
        val options = OrtSession.SessionOptions()
        try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setIntraOpNumThreads(2)
            if (useNnapi) {
                options.addNnapi()
            }
            return environment.createSession(modelPath, options)
        } finally {
            runCatching { options.close() }
        }
    }

    /** Runs a single float input → first float tensor output. Null on failure. */
    fun runFloatModel(
        session: OrtSession,
        inputName: String,
        inputData: FloatArray,
        inputShape: LongArray,
    ): Array<FloatArray>? {
        return runCatching {
            val buffer = FloatBuffer.wrap(inputData)
            val tensor = OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), buffer, inputShape)
            try {
                val output = session.run(mapOf(inputName to tensor))
                try {
                    @Suppress("UNCHECKED_CAST")
                    (output.get(0).value as? Array<FloatArray>)?.map { it.copyOf() }?.toTypedArray()
                } finally {
                    runCatching { output.close() }
                }
            } finally {
                runCatching { tensor.close() }
            }
        }.getOrNull()
    }
}
