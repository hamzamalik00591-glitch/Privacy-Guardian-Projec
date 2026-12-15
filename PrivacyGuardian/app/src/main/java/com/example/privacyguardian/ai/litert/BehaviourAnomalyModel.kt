package com.example.privacyguardian.ai.litert

import android.content.Context
import android.util.Log
import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.features.BehaviourFeature
import dagger.hilt.android.qualifiers.ApplicationContext
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import javax.inject.Inject
import javax.inject.Singleton

/** Result of running the autoencoder on one day. All values are INFERRED. */
data class MlResult(
    val modelVersion: String,
    val error: Float,
    val threshold: Float,
    val score: Float,
    /** Error above the threshold. */
    val aboveThreshold: Boolean,
    /** What the app alerts on: above the threshold AND a meaningful absolute increase. */
    val isAnomalous: Boolean,
    val contributions: List<FeatureContribution>,
    val inferenceTimeMs: Long
)

/** Whether the model can be used, and why not if it cannot. */
sealed interface ModelStatus {
    data class Ready(val metadata: ModelMetadata) : ModelStatus
    data class Unavailable(val reason: String) : ModelStatus
}

interface BehaviourAnomalyModel {
    val status: ModelStatus
    /** Scores [vector] against an ESTABLISHED [baseline]; null when the model is unavailable. */
    fun score(vector: List<Float?>, baseline: BaselineProfile): MlResult?
}

/**
 * Runs assets/ml/behaviour_autoencoder.tflite with the LiteRT Interpreter, entirely on the device.
 * Loaded lazily once; any problem (missing file, metadata mismatch, native error) makes the model
 * Unavailable and the app keeps using the statistical detector.
 */
@Singleton
class LiteRtBehaviourModel @Inject constructor(
    @ApplicationContext private val context: Context
) : BehaviourAnomalyModel {

    private val lock = Any()
    private var interpreter: Interpreter? = null
    private val loaded: ModelStatus by lazy { load() }

    override val status: ModelStatus get() = loaded

    private fun load(): ModelStatus = try {
        val metadata = context.assets.open(METADATA_ASSET).bufferedReader().use { ModelMetadata.parse(it.readText()) }
        val problem = metadata.incompatibility()
        if (problem != null) {
            ModelStatus.Unavailable("Model ${metadata.modelVersion} does not match this app ($problem).")
        } else {
            val options = Interpreter.Options().setNumThreads(1)
            val model = Interpreter(mapAsset(MODEL_ASSET), options)
            val inShape = model.getInputTensor(0).shape()
            val outShape = model.getOutputTensor(0).shape()
            val n = BehaviourFeature.entries.size
            if (inShape.last() != n || outShape.last() != n) {
                model.close()
                ModelStatus.Unavailable("Model tensors have shape ${inShape.contentToString()}, expected [1, $n].")
            } else {
                interpreter = model
                ModelStatus.Ready(metadata)
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Behaviour model could not be loaded", e)
        ModelStatus.Unavailable("The model file could not be loaded (${e.javaClass.simpleName}).")
    } catch (e: UnsatisfiedLinkError) {
        Log.w(TAG, "LiteRT native library unavailable", e)
        ModelStatus.Unavailable("The LiteRT runtime is not available on this device.")
    }

    override fun score(vector: List<Float?>, baseline: BaselineProfile): MlResult? {
        val metadata = (status as? ModelStatus.Ready)?.metadata ?: return null
        val input = ModelMath.normalise(vector, baseline)
        val output = Array(1) { FloatArray(BehaviourFeature.entries.size) }
        val started = System.nanoTime()
        synchronized(lock) {
            val model = interpreter ?: return null
            model.run(arrayOf(input.values), output)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        val reconstruction = output[0]
        val error = ModelMath.maskedError(input, reconstruction)
        val above = error > metadata.threshold
        return MlResult(
            modelVersion = metadata.modelVersion,
            error = error,
            threshold = metadata.threshold,
            score = ModelMath.score(error, metadata.threshold),
            aboveThreshold = above,
            isAnomalous = above && ModelMath.meaningfulIncrease(vector, baseline),
            contributions = ModelMath.contributions(vector, baseline, input, reconstruction),
            inferenceTimeMs = elapsedMs
        )
    }

    /** Runs the model on a raw, already-normalised input. Used by the parity test only. */
    fun reconstruct(values: FloatArray): FloatArray? {
        if (status !is ModelStatus.Ready) return null
        val output = Array(1) { FloatArray(BehaviourFeature.entries.size) }
        synchronized(lock) { interpreter?.run(arrayOf(values), output) ?: return null }
        return output[0]
    }

    private fun mapAsset(name: String): MappedByteBuffer =
        context.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).use { stream ->
                stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }

    companion object {
        const val MODEL_ASSET = "ml/behaviour_autoencoder.tflite"
        const val METADATA_ASSET = "ml/behaviour_autoencoder.json"
        private const val TAG = "BehaviourModel"
    }
}
