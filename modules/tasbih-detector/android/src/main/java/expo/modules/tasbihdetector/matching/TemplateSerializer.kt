package expo.modules.tasbihdetector.matching

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serializes the compact V1 template (~12–20 KB) to/from the JSON string
 * persisted in SQLite (`tasbihs.template_json`).
 *
 * Templates may be partial: an auto-learned session can have only an audio
 * template (Mic Only / no face visible) or only a lip template (Lips Only).
 * All metadata fields are optional and default cleanly for older V1 JSON.
 */
object TemplateSerializer {
  data class TemplateV1(
    val version: Int = 1,
    val extractorId: String,
    val durationMs: Float,
    val audioFrameMs: Float,
    val lipFrameMs: Float,
    val audioDim: Int,
    val lipDim: Int,
    val audioTemplate: Array<FloatArray>,
    val audioWeights: FloatArray,
    val audioThresholdBal: Float,
    val lipTemplate: Array<FloatArray>,
    val lipWeights: FloatArray,
    val lipThresholdBal: Float,
    val lipMeanMotion: Float,
    val selfDistanceAudio: Float,
    val selfDistanceLip: Float,
    val sampleCountAudio: Int = 0,
    val sampleCountLip: Int = 0,
    val audioDistMean: Float = 0f,
    val audioDistStd: Float = 0f,
    val lipDistMean: Float = 0f,
    val lipDistStd: Float = 0f,
    val autoLearned: Boolean = false,
    val audioDurationMs: Float = 0f,
    val lipDurationMs: Float = 0f,
  ) {
    val hasAudio: Boolean get() = audioTemplate.isNotEmpty()
    val hasLip: Boolean get() = lipTemplate.isNotEmpty()
  }

  fun fromBuilt(built: TemplateBuilder.BuiltTemplate, extractorId: String): TemplateV1 =
    TemplateV1(
      version = 1,
      extractorId = extractorId,
      durationMs = built.durationMs,
      audioFrameMs = built.audioFrameMs,
      lipFrameMs = built.lipFrameMs,
      audioDim = built.audioDim,
      lipDim = built.lipDim,
      audioTemplate = built.audioTemplate,
      audioWeights = built.audioWeights,
      audioThresholdBal = built.audioThresholdBal,
      lipTemplate = built.lipTemplate,
      lipWeights = built.lipWeights,
      lipThresholdBal = built.lipThresholdBal,
      lipMeanMotion = built.lipMeanMotion,
      selfDistanceAudio = built.selfDistanceAudio,
      selfDistanceLip = built.selfDistanceLip,
      audioDurationMs = built.durationMs,
      lipDurationMs = built.durationMs,
    )

  fun toJson(template: TemplateV1): String {
    val root = JSONObject()
    root.put("version", template.version)
    root.put("extractorId", template.extractorId)
    root.put("durationMs", template.durationMs.toDouble())
    root.put("audioFrameMs", template.audioFrameMs.toDouble())
    root.put("lipFrameMs", template.lipFrameMs.toDouble())
    root.put("audioDim", template.audioDim)
    root.put("lipDim", template.lipDim)
    root.put("audioTemplate", matrixToJson(template.audioTemplate))
    root.put("audioWeights", arrayToJson(template.audioWeights))
    root.put("audioThresholdBal", template.audioThresholdBal.toDouble())
    root.put("lipTemplate", matrixToJson(template.lipTemplate))
    root.put("lipWeights", arrayToJson(template.lipWeights))
    root.put("lipThresholdBal", template.lipThresholdBal.toDouble())
    root.put("lipMeanMotion", template.lipMeanMotion.toDouble())
    root.put("selfDistanceAudio", template.selfDistanceAudio.toDouble())
    root.put("selfDistanceLip", template.selfDistanceLip.toDouble())
    root.put("sampleCountAudio", template.sampleCountAudio)
    root.put("sampleCountLip", template.sampleCountLip)
    root.put("audioDistMean", template.audioDistMean.toDouble())
    root.put("audioDistStd", template.audioDistStd.toDouble())
    root.put("lipDistMean", template.lipDistMean.toDouble())
    root.put("lipDistStd", template.lipDistStd.toDouble())
    root.put("autoLearned", template.autoLearned)
    root.put("audioDurationMs", template.audioDurationMs.toDouble())
    root.put("lipDurationMs", template.lipDurationMs.toDouble())
    return root.toString()
  }

  fun fromJson(json: String): TemplateV1 {
    val root = JSONObject(json)
    val audioTemplate = root.optJSONArray("audioTemplate")?.let { jsonToMatrix(it) } ?: emptyArray()
    val lipTemplate = root.optJSONArray("lipTemplate")?.let { jsonToMatrix(it) } ?: emptyArray()
    val audioWeights = root.optJSONArray("audioWeights")?.let { jsonToArray(it) } ?: FloatArray(0)
    val lipWeights = root.optJSONArray("lipWeights")?.let { jsonToArray(it) } ?: FloatArray(0)
    val durationMs = root.optDouble("durationMs", 0.0).toFloat()
    return TemplateV1(
      version = root.optInt("version", 1),
      extractorId = root.optString("extractorId", "oww_v1").ifEmpty { "oww_v1" },
      durationMs = durationMs,
      audioFrameMs = root.optDouble("audioFrameMs", 80.0).toFloat(),
      lipFrameMs = root.optDouble("lipFrameMs", 40.0).toFloat(),
      audioDim = root.optInt("audioDim", audioTemplate.firstOrNull()?.size ?: 0),
      lipDim = root.optInt("lipDim", lipTemplate.firstOrNull()?.size ?: 0),
      audioTemplate = audioTemplate,
      audioWeights = audioWeights,
      audioThresholdBal = root.optDouble("audioThresholdBal", 0.3).toFloat(),
      lipTemplate = lipTemplate,
      lipWeights = lipWeights,
      lipThresholdBal = root.optDouble("lipThresholdBal", 0.3).toFloat(),
      lipMeanMotion = root.optDouble("lipMeanMotion", 0.0).toFloat(),
      selfDistanceAudio = root.optDouble("selfDistanceAudio", 0.0).toFloat(),
      selfDistanceLip = root.optDouble("selfDistanceLip", 0.0).toFloat(),
      sampleCountAudio = root.optInt("sampleCountAudio", 0),
      sampleCountLip = root.optInt("sampleCountLip", 0),
      audioDistMean = root.optDouble("audioDistMean", 0.0).toFloat(),
      audioDistStd = root.optDouble("audioDistStd", 0.0).toFloat(),
      lipDistMean = root.optDouble("lipDistMean", 0.0).toFloat(),
      lipDistStd = root.optDouble("lipDistStd", 0.0).toFloat(),
      autoLearned = root.optBoolean("autoLearned", false),
      audioDurationMs = root.optDouble("audioDurationMs", 0.0).toFloat(),
      lipDurationMs = root.optDouble("lipDurationMs", 0.0).toFloat(),
    )
  }

  private fun matrixToJson(matrix: Array<FloatArray>): JSONArray {
    val arr = JSONArray()
    for (row in matrix) arr.put(arrayToJson(row))
    return arr
  }

  private fun arrayToJson(values: FloatArray): JSONArray {
    val arr = JSONArray()
    for (v in values) arr.put(v.toDouble())
    return arr
  }

  private fun jsonToMatrix(arr: JSONArray): Array<FloatArray> {
    return Array(arr.length()) { i -> jsonToArray(arr.getJSONArray(i)) }
  }

  private fun jsonToArray(arr: JSONArray): FloatArray {
    return FloatArray(arr.length()) { i -> arr.getDouble(i).toFloat() }
  }
}
