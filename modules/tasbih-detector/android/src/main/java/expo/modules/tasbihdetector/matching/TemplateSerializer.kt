package expo.modules.tasbihdetector.matching

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serializes the compact V1 template (~12–20 KB) to/from the JSON string
 * persisted in SQLite (`tasbihs.template_json`).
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
  )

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
    return root.toString()
  }

  fun fromJson(json: String): TemplateV1 {
    val root = JSONObject(json)
    return TemplateV1(
      version = root.optInt("version", 1),
      extractorId = root.getString("extractorId"),
      durationMs = root.getDouble("durationMs").toFloat(),
      audioFrameMs = root.getDouble("audioFrameMs").toFloat(),
      lipFrameMs = root.getDouble("lipFrameMs").toFloat(),
      audioDim = root.getInt("audioDim"),
      lipDim = root.getInt("lipDim"),
      audioTemplate = jsonToMatrix(root.getJSONArray("audioTemplate")),
      audioWeights = jsonToArray(root.getJSONArray("audioWeights")),
      audioThresholdBal = root.getDouble("audioThresholdBal").toFloat(),
      lipTemplate = jsonToMatrix(root.getJSONArray("lipTemplate")),
      lipWeights = jsonToArray(root.getJSONArray("lipWeights")),
      lipThresholdBal = root.getDouble("lipThresholdBal").toFloat(),
      lipMeanMotion = root.getDouble("lipMeanMotion").toFloat(),
      selfDistanceAudio = root.getDouble("selfDistanceAudio").toFloat(),
      selfDistanceLip = root.getDouble("selfDistanceLip").toFloat(),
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
