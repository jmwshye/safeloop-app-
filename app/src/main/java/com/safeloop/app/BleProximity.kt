package com.safeloop.app

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * 블루투스 근접 감지(설계: docs/설계-블루투스-근접.md, 방식 B).
 * 근무 중인 폰이 근무별 임시 번호를 저전력 신호로 내고, 움직임 변화가 감지된 폰이 10초 듣는다.
 * 신호 세기는 거리를 정확히 재지 못한다. "들렸는가"가 먼저이고, 세기는 순서를 정하는 데에만 쓴다.
 */
object BleProximity {
    /** 사건 감지 직후 듣는 시간. 실측 전 초기값이다. */
    const val LISTEN_MS = 10_000L

    /** 감시 서비스에서 신호 내기·듣기를 할지. 작업자에게는 Features로 막고, 개발용 빌드에서는 측정 화면의 스위치로 시험한다. */
    fun inService(context: Context) = Features.BLE_PROXIMITY || (BuildConfig.DEBUG && prefs(context).getBoolean(IN_SERVICE, false))
    fun setInService(context: Context, on: Boolean) { if (BuildConfig.DEBUG) prefs(context).edit().putBoolean(IN_SERVICE, on).apply() }

    /**
     * 근무별 임시 번호. 서버가 출근 응답에 bleToken을 주기 전까지는 출근 기록마다 이 폰이 만든다.
     * 출근 기록이 바뀌면 새 번호를 쓴다. 번호만으로는 누구인지 알 수 없다.
     */
    fun shiftToken(prefs: SharedPreferences, attendanceId: String?, random: SecureRandom = SecureRandom()): String {
        val key = attendanceId ?: "none"
        val saved = prefs.getString(TOKEN, null)
        if (saved != null && prefs.getString(TOKEN_FOR, null) == key && BleToken.bytes(saved) != null) return saved
        return BleToken.random(random).also { prefs.edit().putString(TOKEN, it).putString(TOKEN_FOR, key).apply() }
    }

    /** 측정 화면에서 쓰는 번호. 여러 번 열어도 같은 폰을 알아볼 수 있게 이 폰에 고정한다. 개발용 빌드에서만 쓴다. */
    fun measureToken(prefs: SharedPreferences): String =
        prefs.getString(MEASURE_TOKEN, null)?.takeIf { BleToken.bytes(it) != null }
            ?: BleToken.random().also { prefs.edit().putString(MEASURE_TOKEN, it).apply() }

    fun lastNearby(context: Context) = NearbyRecord.decode(prefs(context).getString(LAST_NEARBY, null))
    fun saveNearby(context: Context, record: NearbyRecord) { prefs(context).edit().putString(LAST_NEARBY, record.encode()).apply() }

    private fun prefs(context: Context) = context.getSharedPreferences("safeloop", Context.MODE_PRIVATE)
    private const val IN_SERVICE = "bleInService"
    private const val TOKEN = "bleToken"
    private const val TOKEN_FOR = "bleTokenFor"
    private const val MEASURE_TOKEN = "bleMeasureToken"
    private const val LAST_NEARBY = "lastNearby"
}

/** 신호에 싣는 4바이트 번호. 화면과 기록에는 16진수 8자리로 쓴다. */
object BleToken {
    const val BYTES = 4

    fun random(random: SecureRandom = SecureRandom()): String = hex(ByteArray(BYTES).also(random::nextBytes))
    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun bytes(token: String): ByteArray? =
        if (token.length == BYTES * 2 && token.all { it in '0'..'9' || it in 'a'..'f' }) ByteArray(BYTES) { token.substring(it * 2, it * 2 + 2).toInt(16).toByte() } else null
    /** 받은 신호의 서비스 데이터. 길이가 다르면 안전고리 신호가 아니다. */
    fun fromServiceData(data: ByteArray?): String? = data?.takeIf { it.size == BYTES }?.let(::hex)
}

/** 들린 폰 하나. rssi는 들린 값 중 가장 센 값, last는 마지막 값이다. 시각은 epoch 밀리초. */
data class NearbyPhone(val token: String, val rssi: Int, val last: Int, val seenAt: Long, val count: Int)

/** 들린 신호를 번호별로 모은다. 번호마다 가장 센 값, 마지막 값, 마지막 시각, 횟수만 남긴다. */
class NearbyCollector(private val ownToken: String? = null) {
    private val seen = LinkedHashMap<String, NearbyPhone>()

    @Synchronized fun add(token: String, rssi: Int, at: Long) {
        // 안드로이드가 주는 RSSI 범위(-127~126) 밖이거나 0 이상은 잘못 읽힌 값으로 본다.
        if (token == ownToken || BleToken.bytes(token) == null || rssi !in -127..-1) return
        val old = seen[token]
        seen[token] = if (old == null) NearbyPhone(token, rssi, rssi, at, 1)
        else NearbyPhone(token, maxOf(old.rssi, rssi), if (at >= old.seenAt) rssi else old.last, maxOf(old.seenAt, at), old.count + 1)
    }

    /** 센 순서. 같으면 번호 순으로 늘 같은 순서를 준다. */
    @Synchronized fun snapshot(): List<NearbyPhone> = seen.values.sortedWith(compareByDescending<NearbyPhone> { it.rssi }.thenBy { it.token })
    @Synchronized fun clear() = seen.clear()
}

/**
 * 사건 직후 들린 폰 목록. 서버 형식(nearby)을 합의하기 전이라 이 폰에만 남기고 보내지 않는다.
 * 첫 줄은 "알림ID,감지 시각", 이후 줄은 "번호,가장 센 값,마지막 값,마지막 시각,횟수".
 */
data class NearbyRecord(val alertId: String, val detectedAt: Long, val phones: List<NearbyPhone>, val note: String = "") {
    fun encode() = (listOf("$alertId,$detectedAt,${note.replace(Regex("[,\\r\\n]"), " ")}") +
        phones.map { "${it.token},${it.rssi},${it.last},${it.seenAt},${it.count}" }).joinToString("\n")

    companion object {
        fun decode(text: String?): NearbyRecord? {
            val lines = text?.lines()?.filter { it.isNotBlank() } ?: return null
            val head = lines.firstOrNull()?.split(',') ?: return null
            val detectedAt = head.getOrNull(1)?.toLongOrNull() ?: return null
            val phones = lines.drop(1).mapNotNull { line ->
                val p = line.split(',')
                val token = p.getOrNull(0)?.takeIf { BleToken.bytes(it) != null } ?: return@mapNotNull null
                NearbyPhone(token, p.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null, p.getOrNull(2)?.toIntOrNull() ?: return@mapNotNull null,
                    p.getOrNull(3)?.toLongOrNull() ?: return@mapNotNull null, p.getOrNull(4)?.toIntOrNull() ?: return@mapNotNull null)
            }
            return NearbyRecord(head[0], detectedAt, phones, head.getOrNull(2).orEmpty())
        }
    }
}

/** 측정 화면의 기록. 들릴 때마다 한 줄씩 이 폰에만 쌓고, CSV로 내보내 PC에서 층·벽·거리별로 센다. */
object BleMeasureLog {
    val HEADER = listOf("시각", "들은 폰", "신호 낸 폰", "세기(dBm)", "메모")
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

    fun row(at: Long, listener: String, token: String, rssi: Int, note: String) =
        listOf(Instant.ofEpochMilli(at).atZone(koreaZone).format(TIME), listener, token, rssi.toString(), note).joinToString(",", transform = ::csvCell)

    /** 표 계산기에서 수식으로 읽히지 않게 막고, 쉼표·따옴표를 감싼다. */
    fun csvCell(value: String): String {
        val clean = if (value.firstOrNull() in listOf('=', '+', '@', '\t', '\r') || (value.startsWith('-') && value.toIntOrNull() == null)) "'$value" else value
        return "\"" + clean.replace("\"", "\"\"").replace(Regex("[\\r\\n]+"), " ") + "\""
    }

    private fun file(context: Context) = File(File(context.filesDir, "ble").apply { mkdirs() }, "measure.csv")

    @Synchronized fun append(context: Context, rows: List<String>) { if (rows.isNotEmpty()) file(context).appendText(rows.joinToString("\r\n", postfix = "\r\n")) }
    @Synchronized fun count(context: Context): Int = file(context).takeIf { it.exists() }?.useLines { it.count { line -> line.isNotBlank() } } ?: 0
    @Synchronized fun clear(context: Context) { file(context).delete() }

    @Synchronized fun export(context: Context): File {
        val out = File(File(context.cacheDir, "exports").apply { mkdirs() }, "safeloop-ble.csv")
        out.writeText("﻿" + HEADER.joinToString(",", transform = ::csvCell) + "\r\n")
        file(context).takeIf { it.exists() }?.let { src -> out.appendText(src.readText()) }
        return out
    }
}
