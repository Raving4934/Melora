package com.leyu.melora.playback

import org.json.JSONArray
import org.json.JSONObject

/** 偏好、备份和编辑草稿共用同一份参数格式。 */
internal fun ParametricEq.encodeSettings() = JSONObject()
    .put("enabled", enabled)
    .put("preampDb", preampDb.toDouble())
    .put("bands", JSONArray().apply {
        for (band in bands) {
            put(JSONObject()
                .put("type", band.type.name)
                .put("frequencyHz", band.frequencyHz.toDouble())
                .put("gainDb", band.gainDb.toDouble())
                .put("q", band.q.toDouble())
                .put("enabled", band.enabled))
        }
    })

internal fun decodeParametricEqSettings(value: JSONObject): ParametricEq {
    val bands = value.getJSONArray("bands")
    require(bands.length() <= ParametricEq.MAX_BANDS) { "均衡器滤波器过多" }
    return ParametricEq(
        enabled = value.getBoolean("enabled"),
        preampDb = value.getDouble("preampDb").toFloat(),
        bands = List(bands.length()) { index ->
            val band = bands.getJSONObject(index)
            ParametricEq.Band(
                type = ParametricEq.Type.valueOf(band.getString("type")),
                frequencyHz = band.getDouble("frequencyHz").toFloat(),
                gainDb = band.getDouble("gainDb").toFloat(),
                q = band.getDouble("q").toFloat(),
                enabled = band.getBoolean("enabled"),
            )
        },
    )
}
