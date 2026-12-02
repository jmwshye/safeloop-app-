package com.safeloop.app

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.hardware.*
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.math.sqrt

open class SafetyService : Service(), SensorEventListener {
    private lateinit var sensors: SensorManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val detector = MotionDetector()
    private val gravity = DoubleArray(3)
    private val samples = ArrayDeque<Pair<Long, Double>>()
    private val pressure = ArrayDeque<Pair<Long, Float>>()
    private var raw = false
    private var settlingUntil = 0L
    private var lastSampleAt = 0L
    private var lastPeakLogAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var monitorSession: String? = null
    private var monitorSite = ""
    private var monitorUid: String? = null
    protected val locations = LocationOutbox()
    private var locationListener: LocationListener? = null
    private var locationShared = false
    private val prefs by lazy { getSharedPreferences("safeloop", MODE_PRIVATE) }
    /** 충격 앞뒤를 다시 보기 위한 센서 값. v1 판정과 감지 시험 기록에 쓴다. */
    private val trace = SensorTrace()
    private var screenWatched = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trace.add(SystemClock.elapsedRealtime(), SensorTrace.SCREEN, if (intent.action == Intent.ACTION_SCREEN_ON) 1.0 else 0.0)
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("monitor", "안전 감시 상태", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("alerts", "안전 확인 요청", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 2, Intent(this, javaClass).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, "monitor").setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("안전고리 · 움직임 감시 중").setContentText("휴대폰을 몸에 휴대하세요.")
            .setOngoing(true).setContentIntent(open).addAction(0, "감시 종료", stop).build()
        startMonitorForeground(notification)
        val repo = Repository(this)
        monitorSession = repo.sessionId
        monitorSite = repo.siteId
        monitorUid = repo.currentUser?.uid
        if (!prefs.getBoolean("previewMonitoring", false) && (monitorSession == null || monitorSite.isBlank())) {
            notifySelf(null, "현장에 로그인한 뒤 감시를 시작해 주세요."); stopSelf(); return
        }
        if (!startMotionInput()) { stopSelf(); return }
        trace.add(SystemClock.elapsedRealtime(), SensorTrace.SCREEN, if (getSystemService(PowerManager::class.java).isInteractive) 1.0 else 0.0)
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenWatched = true
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SafeLoop:MotionMonitoring").apply { acquire() }
        prefs.edit().putBoolean("monitoring", true).apply()
        prefs.registerOnSharedPreferenceChangeListener(safeAnswer)
        if (!prefs.getBoolean("previewMonitoring", false)) {
            scope.launch { heartbeat() }
            // 위치를 얻지 못해도 움직임 감시는 그대로 계속한다.
            startLocationInput()
            scope.launch { shareLocation() }
        }
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startMonitorForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT < 34) { startForeground(101, notification); return }
        val special = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        // 화면이 잠긴 뒤에도 위치를 갱신하려면 위치 유형이 필요하다. 권한이 없으면 감시만 시작한다.
        if (hasLocationPermission()) {
            try { startForeground(101, notification, special or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION); return }
            catch (_: SecurityException) { } catch (_: IllegalArgumentException) { }
        }
        startForeground(101, notification, special)
    }

    private fun fixOf(location: Location): LocationFix? {
        if (!location.hasAccuracy()) return null
        val ageMs = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
        if (ageMs < 0) return null
        return LocationFix(location.latitude, location.longitude, location.accuracy.toDouble(), System.currentTimeMillis() - ageMs).takeIf { it.valid }
    }

    /** 측정 설정은 고정한다. 비교 실험에서 바꾸는 값은 서버 전송 간격뿐이다. */
    protected open fun startLocationInput() {
        if (!hasLocationPermission()) return
        try {
            val manager = getSystemService(LOCATION_SERVICE) as LocationManager
            val listener = LocationListener { location -> fixOf(location)?.let(locations::offer) }
            val providers = manager.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
            for (provider in providers) manager.requestLocationUpdates(provider, 2000L, 0f, listener, Looper.getMainLooper())
            if (providers.isNotEmpty()) locationListener = listener
        } catch (_: SecurityException) { } catch (_: IllegalArgumentException) { }
    }

    private suspend fun shareLocation() {
        val repo = Repository(this)
        while (scope.isActive) {
            if (repo.sessionId != monitorSession || repo.siteId != monitorSite) return
            val id = prefs.getString("attendanceId", null)
            val fix = locations.next()
            if (id != null && fix != null) {
                try { repo.request("PUT", "/attendances/$id/location", fix.body()); locations.sent(fix); locationShared = true }
                catch (error: ApiException) {
                    // 위치를 받지 않는 서버에서는 전송을 멈춘다. 서버는 지정 동료·같은 구역 순으로 대체 호출한다.
                    if (error.status == 404) return
                    if (!error.retryable) locations.sent(fix)
                } catch (_: IOException) { /* 다음 주기에 그때의 최신 측정값을 보낸다. */ }
            }
            delay(locationSendSeconds(prefs.getInt("locationSendSeconds", DEFAULT_LOCATION_SEND_SECONDS)) * 1000L)
        }
    }

    protected open fun startMotionInput(): Boolean {
        sensors = getSystemService(SENSOR_SERVICE) as SensorManager
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) { notifySelf(null, "가속도 센서가 없어 감시를 시작할 수 없습니다."); return false }
        raw = sensor.type == Sensor.TYPE_ACCELEROMETER
        settlingUntil = SystemClock.elapsedRealtime() + 2000
        if (!sensors.registerListener(this, sensor, 20000)) { notifySelf(null, "센서 등록에 실패했습니다."); return false }
        sensors.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        // v1 판정: 자유낙하는 중력 포함 가속도로, 주머니 속은 근접·밝기로, 손에 들고 있었는지는 화면 켜짐으로 본다.
        if (!raw) sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, 20000) }
        sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { trace.proximityMaxCm = it.maximumRange.toDouble(); sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        sensors.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        return true
    }

    private suspend fun heartbeat() {
        val repo = Repository(this)
        while (scope.isActive) {
            if (repo.sessionId != monitorSession || repo.siteId != monitorSite) { stopSelf(); return }
            try {
                val attendance = repo.get("/attendances/today?siteId=$monitorSite")["attendance"] as? Map<*, *>
                if (attendance == null || attendance["checkedOutAt"] != null) { notifySelf(null, "출근 중인 기록이 없어 감시를 종료했어요."); stopSelf(); return }
                val id = attendance["id"] as String
                val observed = prefs.getString("deviceState", null)
                if (id == prefs.getString("attendanceId", null) && observed in setOf("carried", "not_carried")) {
                    repo.request("PUT", "/attendances/$id/device-status", mapOf("state" to observed, "observedAt" to Instant.now().toString()))
                }
            } catch (error: ApiException) {
                if (error.status == 401 || error.status == 403 || error.code == "SHIFT_NOT_ACTIVE") { stopSelf(); return }
            } catch (_: IOException) { /* A missed heartbeat expires on the server; it is never replayed as a fresh reading. */ }
            delay(30_000)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") stopSelf()
        return START_NOT_STICKY
    }
    override fun onSensorChanged(event: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        // 센서가 잰 시각. 화면 작업으로 값이 몰려 와도 이 시각으로 판단한다.
        val at = event.timestamp / 1_000_000
        when (event.sensor.type) {
            Sensor.TYPE_PRESSURE -> {
                pressure.addLast(now to event.values[0])
                while (pressure.isNotEmpty() && now - pressure.first().first > 20_000) pressure.removeFirst()
                trace.add(at, SensorTrace.PRESSURE, event.values[0].toDouble())
                return
            }
            Sensor.TYPE_PROXIMITY -> { trace.add(at, SensorTrace.PROXIMITY, event.values[0].toDouble()); return }
            Sensor.TYPE_LIGHT -> { trace.add(at, SensorTrace.LIGHT, event.values[0].toDouble()); return }
            Sensor.TYPE_ACCELEROMETER -> {
                trace.add(at, SensorTrace.RAW, event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
                if (!raw) return
            }
        }
        val v = DoubleArray(3) { i -> val value = event.values[i].toDouble(); if (raw) { gravity[i] = 0.8 * gravity[i] + 0.2 * value; value - gravity[i] } else value }
        if (now >= settlingUntil) processLinearAcceleration(at, v, now)
    }

    protected fun processLinearAcceleration(at: Long, v: DoubleArray, now: Long) {
        if (v.any { !it.isFinite() }) return
        trace.add(at, SensorTrace.LINEAR, v[0], v[1], v[2])
        val accelerationG = sqrt(v.sumOf { it * it }) / 9.80665
        if (now - lastSampleAt >= 50) { samples.addLast(now to accelerationG); lastSampleAt = now }
        while (samples.isNotEmpty() && (now - samples.first().first > 15000 || samples.size > 300)) samples.removeFirst()
        val wasTracking = detector.tracking
        val lastWindow = detector.lastWindow
        // 화면 작업으로 센서 값이 몰려 와도 측정된 시각으로 판단한다.
        val lastImpact = detector.lastImpactAt
        val highRisk = prefs.getString("highRiskTask", null) != null
        val detected = detector.sample(at, v[0], v[1], v[2], highRisk = highRisk)
        // 충격 관찰이 끝났다(감지 여부와 무관). 3G 넘는 충격에서만 생기므로 드물다.
        val assessment = if (detector.lastImpactAt != lastImpact) FallAssessment.of(trace, detector.lastImpactAt, at) else null
        if (assessment != null && TraceStore.enabled(this)) saveTrace(detected, highRisk, at, assessment)
        if (BuildConfig.DEBUG) {
            if (accelerationG >= 1.5 && now - lastPeakLogAt >= 300) { lastPeakLogAt = now; android.util.Log.d("SafetyMotion", "peak %.1fG".format(java.util.Locale.ROOT, accelerationG)) }
            if (!wasTracking && detector.tracking) android.util.Log.d("SafetyMotion", "impact %.1fG, watching %dms".format(java.util.Locale.ROOT, accelerationG, MotionDetector.WATCH_MS))
            if (detector.lastWindow != lastWindow) android.util.Log.d("SafetyMotion", detector.lastWindow.orEmpty())
            if (assessment != null) android.util.Log.d("SafetyMotion", "v1 ${assessment.toJson()}")
        }
        if (!detected) return
        if (prefs.getString("pendingSignal", null) != null && prefs.getString("signalSession", null) == monitorSession &&
            prefs.getString("signalSite", null) == monitorSite && prefs.getString("signalAttendance", null) == prefs.getString("attendanceId", null)) return
        val detectedAt = Instant.now()
        val localId = UUID.randomUUID().toString()
        SafetyAlarm.start(this, voice = SafetySpeech.SELF_CHECK)
        // v1 판정은 이 폰에만 남긴다. 서버 요청 형식에 판정 칸이 생기기 전에는 보내지 않는다.
        prefs.edit().putString("localAlert", localId).remove("localCallId").remove("signalFailed")
            .putString("lastAssessment", assessment?.toJson()?.put("alert", localId)?.toString()).apply()
        if (prefs.getBoolean("previewMonitoring", false)) {
            prefs.edit().putLong("previewSignalAt", System.currentTimeMillis()).putString("previewSignalId", localId)
                .putFloat("previewSignalPeak", detector.lastDetectedPeakG.toFloat()).putFloat("previewSignalDrop", altitudeDropMeters(pressure.toList(), now)?.toFloat() ?: 0f)
                .putString("previewSignalAssessment", assessment?.detail).apply()
            notifySelf(null, "움직임 변화가 감지되었습니다. 15초 안에 확인해 주세요. · 체험 모드", localId)
            scope.launch { delay(15000); if (prefs.getString("ackAlert", null) != localId) { notifySelf(null, "체험: 동료 확인 대기 단계입니다. 실제 알림은 전송하지 않습니다.", localId); SafetyAlarm.beacon(this@SafetyService, voice = SafetySpeech.CALLING) } }
            return
        }
        val window = samples.map { (at, g) -> mapOf("offsetMs" to (at - now).toInt(), "accelerationG" to g.coerceIn(0.0, 1000.0)) }
        val peakG = detector.lastDetectedPeakG.coerceIn(0.0, 1000.0)
        notifySelf(null, "움직임 변화가 감지되었습니다. 괜찮으세요? 서버 연결 중…", localId)
        scope.launch { reportSignal(localId, detectedAt, peakG, window) }
    }

    private suspend fun reportSignal(requestId: String, detectedAt: Instant, peakG: Double?, window: List<Map<String, Any>>) {
        val repo = Repository(this)
        if (repo.sessionId != monitorSession || repo.siteId != monitorSite) return
        val body = mutableMapOf<String, Any?>("siteId" to monitorSite, "requestId" to requestId, "source" to "abnormal_movement", "detectedAt" to detectedAt.toString(), "sensorWindow" to window)
        prefs.getString("attendanceId", null)?.let { body["attendanceId"] = it }
        peakG?.let { body["peakG"] = it }
        (locations.recent(System.currentTimeMillis())?.body() ?: lastLocation())?.let { body["location"] = it }
        prefs.edit().putString("pendingSignal", org.json.JSONObject(body).toString()).putString("signalSession", monitorSession)
            .putString("signalSite", monitorSite).putString("signalAttendance",body["attendanceId"] as? String)
            .putLong("signalAt", detectedAt.toEpochMilli()).commit()
        repo.scheduleSignalRecovery(requestId)
        var incident: Map<*, *>? = null
        // Network retry reuses this exact requestId/body. Server owns the 15/30 second timers.
        for (attempt in 0..1) {
            if (repo.sessionId != monitorSession || repo.siteId != monitorSite) return
            try { incident = repo.request("POST", "/incidents", body)["incident"] as? Map<*, *>; break }
            catch (error: ApiException) { if (!error.retryable) break }
            catch (_: IOException) { }
            if (attempt == 0) delay(1000)
        }
        val id = incident?.get("id") as? String
        if (id != null) {
            if (prefs.getString("localAlert", null) == requestId) prefs.edit().remove("pendingSignal").apply()
            if (prefs.getString("ackAlert", null) == requestId) repo.queueRequest("PUT", "/incidents/$id/worker-response", mapOf("requestId" to UUID.randomUUID().toString(), "response" to "okay"), monitorSite)
            else {
                prefs.edit().putString("localCallId", id).apply()
                notifySelf(id, if (incident?.get("status") == "awaiting_worker") "앱에서 안전 상태를 확인해 주세요." else "동료의 현장 확인이 진행 중입니다.", requestId)
            }
        } else if (prefs.getString("pendingSignal", null) != null && prefs.getString("ackAlert", null) != requestId && repo.sessionId == monitorSession && repo.siteId == monitorSite) {
            prefs.edit().putBoolean("signalFailed", true).apply()
            notifySelf(null, "서버 연결 실패 · 동료 호출 여부를 확인할 수 없습니다. 119 또는 반장에게 직접 연락하세요.", requestId)
        }
    }

    /** 감지 시험 기록: 충격 10초 전부터 관찰이 끝난 지금까지. 파일 쓰기는 화면 스레드 밖에서 한다. */
    private fun saveTrace(detected: Boolean, highRisk: Boolean, at: Long, assessment: FallAssessment) {
        val impact = detector.lastImpactAt
        val samples = trace.window(impact - 10_000, at)
        val meta = linkedMapOf("detected" to detected.toString(), "highRisk" to highRisk.toString(), "proximityMaxCm" to (trace.proximityMaxCm?.toString() ?: ""),
            "window" to detector.lastWindow.orEmpty(), "kind" to assessment.kind.name, "assessment" to assessment.toJson().toString(), "device" to Build.MODEL)
        scope.launch { runCatching { TraceStore.save(this@SafetyService, TraceFile.encode(meta, samples, impact)) } }
    }

    private fun lastLocation(): Map<String, Any>? {
        if (!hasLocationPermission()) return null
        return try {
            val manager = getSystemService(LOCATION_SERVICE) as LocationManager
            val location = manager.getProviders(true).mapNotNull { manager.getLastKnownLocation(it) }.filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos in 0..120_000_000_000L }.maxByOrNull { it.elapsedRealtimeNanos } ?: return null
            fixOf(location)?.body()
        } catch (_: SecurityException) { null }
    }
    private fun notifySelf(call: String?, body: String, localId: String? = null) {
        val intent = Intent(this, MainActivity::class.java).putExtra("alert", true).putExtra("callId", call).putExtra("localAlert", localId).putExtra("siteId", monitorSite).putExtra("recipientId", monitorUid)
        val open = PendingIntent.getActivity(this, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dial = PendingIntent.getActivity(this, 119, Intent(this, MainActivity::class.java).putExtra("dial119", true)
            .putExtra("siteId", monitorSite).putExtra("recipientId", monitorUid).putExtra("callId", call), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching { getSystemService(NotificationManager::class.java).notify(103, NotificationCompat.Builder(this, "alerts").setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("안전 확인이 필요합니다").setContentText(body).setStyle(NotificationCompat.BigTextStyle().bigText(body)).setContentIntent(open)
            .addAction(0, "상태 확인", open).addAction(0, "119 전화 화면", dial).setFullScreenIntent(open, true).setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_ALARM).setAutoCancel(true).build()) }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    /** 본인이 "괜찮아"라고 답하면 20초를 다 기다리지 않고 5초 뒤부터 다시 감지한다. 센서 값과 같은 화면 스레드에서 불린다. */
    private val safeAnswer = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "safeAnswerAt") detector.answeredSafe() }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(safeAnswer)
        if (screenWatched) runCatching { unregisterReceiver(screenReceiver) }
        if (::sensors.isInitialized) sensors.unregisterListener(this)
        locationListener?.let { listener -> runCatching { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(listener) } }
        // 감시를 끄면 마지막 위치가 다음 호출 선정에 쓰이지 않게 지운다. 실패해도 서버에서 15초 뒤 만료된다.
        val shift = prefs.getString("attendanceId", null)
        if (locationShared && shift != null) {
            val app = applicationContext
            CoroutineScope(Dispatchers.IO).launch { runCatching { Repository(app).request("DELETE", "/attendances/$shift/location") } }
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        prefs.edit().putBoolean("monitoring", false).apply()
        scope.cancel(); super.onDestroy()
    }
}
