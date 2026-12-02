package com.safeloop.app

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

class MotionScenarioTest {
    @Test fun normalWalk() = replay("normal-walk")

    @Test fun impactThenStill() = replay("impact-then-still")

    private fun replay(id: String) {
        val input = requireNotNull(javaClass.getResourceAsStream("/scenarios/$id.json")) {
            "Missing scenario: $id"
        }
        val scenario = input.bufferedReader(Charsets.UTF_8).use { JsonParser.parseReader(it).asJsonObject }
        assertEquals(id, 1, scenario["schemaVersion"].asInt)
        assertEquals(id, id, scenario["id"].asString)
        assertEquals(id, "linearAcceleration", scenario["sensor"].asString)
        assertEquals(id, "m/s²", scenario["unit"].asString)
        val stepMs = scenario["stepMs"].asLong
        require(stepMs > 0) { "$id: stepMs must be positive" }
        val highRisk = scenario["highRisk"].asBoolean
        val detector = MotionDetector()
        val detectedAt = mutableListOf<Long>()
        val trackingStartedAt = mutableListOf<Long>()
        var sampleTime = 0L
        var sampleCount = 0

        for (block in scenario.getAsJsonArray("blocks")) {
            val pattern = block.asJsonObject.getAsJsonArray("pattern")
            val repeats = block.asJsonObject["repeat"].asInt
            require(repeats > 0 && pattern.size() > 0) { "$id: empty block at ${sampleTime}ms" }
            repeat(repeats) {
                for (sample in pattern) {
                    val axes = sample.asJsonArray
                    require(axes.size() == 3) { "$id: expected x/y/z at ${sampleTime}ms" }
                    val wasTracking = detector.tracking
                    if (detector.sample(sampleTime, axes[0].asDouble, axes[1].asDouble, axes[2].asDouble, highRisk)) {
                        detectedAt.add(sampleTime)
                    }
                    if (!wasTracking && detector.tracking) trackingStartedAt.add(sampleTime)
                    sampleCount++
                    sampleTime += stepMs
                }
            }
        }
        require(sampleCount > 0) { "$id: no samples" }
        val expected = scenario.getAsJsonObject("expect").getAsJsonArray("detectedAtMs").map { it.asLong }
        val detail = "$id samples=$sampleCount lastSampleMs=${sampleTime - stepMs} " +
            "trackingStartedAtMs=$trackingStartedAt lastWindow=${detector.lastWindow ?: "none"}"
        println("$detail expectedMs=$expected actualMs=$detectedAt")
        assertEquals(detail, expected, detectedAt)
    }
}
