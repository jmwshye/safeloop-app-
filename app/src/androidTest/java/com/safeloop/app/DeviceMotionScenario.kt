package com.safeloop.app

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject

internal data class DeviceMotionScenario(
    val stepMs: Long,
    val samples: List<DoubleArray>,
    val selfCheckCount: Int
) {
    companion object {
        fun load(id: String): DeviceMotionScenario {
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            val json = assets.open("scenarios/$id.json").bufferedReader(Charsets.UTF_8).use {
                JSONObject(it.readText())
            }
            require(json.getInt("schemaVersion") == 1 && json.getString("id") == id)
            require(json.getString("sensor") == "linearAcceleration" && json.getString("unit") == "m/s²")
            require(!json.getBoolean("highRisk")) { "$id requires a different work mode" }
            val stepMs = json.getLong("stepMs")
            require(stepMs > 0)
            val samples = buildList {
                val blocks = json.getJSONArray("blocks")
                for (i in 0 until blocks.length()) {
                    val block = blocks.getJSONObject(i)
                    val pattern = block.getJSONArray("pattern")
                    val repeats = block.getInt("repeat")
                    require(repeats > 0 && pattern.length() > 0)
                    repeat(repeats) {
                        for (j in 0 until pattern.length()) {
                            val axes = pattern.getJSONArray(j)
                            require(axes.length() == 3)
                            add(DoubleArray(3) { axes.getDouble(it) })
                        }
                    }
                }
            }
            require(samples.isNotEmpty()) { "$id has no samples" }
            return DeviceMotionScenario(stepMs, samples, json.getJSONObject("expect").getInt("selfCheckCount"))
        }
    }
}
