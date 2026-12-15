package com.example.privacyguardian

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.privacyguardian.ai.anomaly.BaselineProfile
import com.example.privacyguardian.ai.anomaly.FeatureStats
import com.example.privacyguardian.ai.litert.LiteRtBehaviourModel
import com.example.privacyguardian.ai.litert.ModelMath
import com.example.privacyguardian.ai.litert.ModelMetadata
import com.example.privacyguardian.ai.litert.ModelStatus
import com.example.privacyguardian.data.local.entities.BaselineStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Runs the real model shipped in the APK on the golden cases written by ml/train_autoencoder.py and checks
 * that Kotlin computes the same model input and the same reconstruction error as Python/TensorFlow.
 * The cases come from the SIMULATED test set.
 */
@RunWith(AndroidJUnit4::class)
class ModelParityTest {

    private val appContext = ApplicationProvider.getApplicationContext<Context>()
    private val testContext = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun shippedModel_loads_andMetadataMatchesTheAppSchema() {
        val model = LiteRtBehaviourModel(appContext)
        val status = model.status
        if (status !is ModelStatus.Ready) fail("model unavailable: ${(status as ModelStatus.Unavailable).reason}")
        val metadata = (status as ModelStatus.Ready).metadata
        assertNull(metadata.incompatibility())
        assertTrue(metadata.threshold > 0f)
        assertTrue(metadata.trainingData.contains("SIMULATED"))
        assertTrue(metadata.evaluation!!.dataset.contains("SIMULATED"))
    }

    @Test
    fun incompatibleMetadata_isRejected() {
        val json = appContext.assets.open(LiteRtBehaviourModel.METADATA_ASSET).bufferedReader().use { it.readText() }
        val ok = ModelMetadata.parse(json)
        assertNull(ok.incompatibility())
        assertTrue(ok.copy(featureSchemaVersion = 99).incompatibility()!!.contains("schema"))
        assertTrue(ok.copy(featureNames = ok.featureNames.reversed()).incompatibility() != null)
        assertTrue(ok.copy(clipHigh = 3f).incompatibility() != null)
        assertTrue(ok.copy(stdFloors = ok.stdFloors.map { it * 2 }).incompatibility() != null)
    }

    @Test
    fun goldenCases_matchPythonInputsAndErrors() {
        val model = LiteRtBehaviourModel(appContext)
        val root = JSONObject(testContext.assets.open("ml/golden_cases.json").bufferedReader().use { it.readText() })
        val metadata = (model.status as ModelStatus.Ready).metadata
        assertEquals(metadata.modelVersion, root.getString("model_version"))
        val cases = root.getJSONArray("cases")
        assertTrue(cases.length() >= 10)

        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val vectorJson = c.getJSONArray("vector")
            val vector = (0 until vectorJson.length()).map { if (vectorJson.isNull(it)) null else vectorJson.getDouble(it).toFloat() }
            val baselineJson = c.getJSONArray("baseline")
            val baseline = BaselineProfile(
                stats = (0 until baselineJson.length()).map { j ->
                    if (baselineJson.isNull(j)) null else baselineJson.getJSONObject(j).let {
                        FeatureStats(it.getDouble("mean").toFloat(), it.getDouble("std").toFloat(), it.getInt("n"))
                    }
                },
                sampleCount = 28, status = BaselineStatus.ESTABLISHED
            )

            val input = ModelMath.normalise(vector, baseline)
            val expectedInput = c.getJSONArray("expected_input")
            val expectedMask = c.getJSONArray("expected_mask")
            for (j in input.values.indices) {
                assertEquals("case $i input $j", expectedInput.getDouble(j).toFloat(), input.values[j], 1e-4f)
                assertEquals("case $i mask $j", expectedMask.getDouble(j).toFloat(), input.mask[j], 0f)
            }

            val reconstruction = model.reconstruct(input.values)!!
            val error = ModelMath.maskedError(input, reconstruction)
            val expected = c.getDouble("expected_error").toFloat()
            assertTrue("case $i (${c.getString("kind")}): error $error vs python $expected",
                abs(error - expected) <= 1e-4f + 1e-3f * expected)
        }
    }
}
