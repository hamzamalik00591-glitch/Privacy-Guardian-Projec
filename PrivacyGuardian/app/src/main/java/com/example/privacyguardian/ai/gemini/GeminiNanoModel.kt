package com.example.privacyguardian.ai.gemini

import android.os.Build
import androidx.annotation.RequiresApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

enum class LanguageModelAvailability { NOT_CHECKED, NOT_SUPPORTED, UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, AVAILABLE, ERROR }

data class LanguageModelStatus(val availability: LanguageModelAvailability, val detail: String)

/** An on-device text model used only to word investigation summaries. */
interface OnDeviceLanguageModel {
    /** The result of the most recent [checkStatus] (NOT_CHECKED before the first). */
    val lastStatus: LanguageModelStatus
    suspend fun checkStatus(): LanguageModelStatus
    /** Generates text for [prompt]. Throws if the model is unavailable or fails. */
    suspend fun generate(prompt: String): String
}

/**
 * Gemini Nano through ML Kit GenAI Prompt API (com.google.mlkit:genai-prompt 1.0.0), which runs the model in
 * Android's AICore system service on supported devices. Inference stays on the device. The model is used only
 * when AICore reports it AVAILABLE: Privacy Guardian never starts the large model download itself, and
 * AICore allows inference only while the calling app is in the foreground.
 * ML Kit GenAI needs Android 8.0 (API 26); on older devices this reports NOT_SUPPORTED without touching it.
 */
@Singleton
class GeminiNanoModel @Inject constructor() : OnDeviceLanguageModel {

    @Volatile
    override var lastStatus: LanguageModelStatus = LanguageModelStatus(LanguageModelAvailability.NOT_CHECKED, "Not checked yet.")
        private set

    override suspend fun checkStatus(): LanguageModelStatus {
        val status = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            LanguageModelStatus(LanguageModelAvailability.NOT_SUPPORTED, "Needs Android 8.0 or later.")
        } else {
            try {
                when (NanoClient.status()) {
                    FeatureStatus.AVAILABLE -> LanguageModelStatus(LanguageModelAvailability.AVAILABLE, "Ready on this device (AICore).")
                    FeatureStatus.DOWNLOADABLE -> LanguageModelStatus(
                        LanguageModelAvailability.DOWNLOADABLE,
                        "Supported, but the model is not downloaded. Privacy Guardian does not start the download."
                    )
                    FeatureStatus.DOWNLOADING -> LanguageModelStatus(LanguageModelAvailability.DOWNLOADING, "AICore is downloading the model.")
                    else -> LanguageModelStatus(LanguageModelAvailability.UNAVAILABLE, "This device does not support Gemini Nano.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: GenAiException) {
                LanguageModelStatus(LanguageModelAvailability.UNAVAILABLE, "AICore reported error ${e.errorCode}: ${e.message ?: "not available"}.")
            } catch (e: Exception) {
                LanguageModelStatus(LanguageModelAvailability.ERROR, "Status check failed: ${e.message ?: e.javaClass.simpleName}.")
            }
        }
        lastStatus = status
        return status
    }

    override suspend fun generate(prompt: String): String {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { "Gemini Nano needs Android 8.0 or later" }
        return withTimeout(GENERATION_TIMEOUT_MS) { NanoClient.generate(prompt) }
    }

    /** Kept in its own class so ML Kit types are never loaded on API 24-25. */
    @RequiresApi(Build.VERSION_CODES.O)
    private object NanoClient {
        suspend fun status(): Int {
            val model = Generation.getClient()
            try {
                return model.checkStatus()
            } finally {
                model.close()
            }
        }

        suspend fun generate(prompt: String): String {
            val model = Generation.getClient()
            try {
                val request = generateContentRequest(TextPart(prompt)) {
                    // Low temperature: the text should restate the findings, not be creative.
                    temperature = 0.2f
                    topK = 16
                    maxOutputTokens = 256
                }
                return model.generateContent(request).candidates.firstOrNull()?.text.orEmpty()
            } finally {
                model.close()
            }
        }
    }

    private companion object {
        const val GENERATION_TIMEOUT_MS = 45_000L
    }
}
