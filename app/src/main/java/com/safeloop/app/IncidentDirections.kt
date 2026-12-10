package com.safeloop.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 3-5 방향 화면. 위쪽이 내가 폰을 들고 보는 방향이고, 부채꼴이 그 방향이다. 폰을 돌리면 판이 돌고 걸으면 거리가 줄어든다.
 * 내 위치는 이 폰에서만 쓴다. 이 화면 때문에 서버로 보내지 않는다. 방향과 거리는 시스템 추정이다.
 */
@Composable
fun IncidentDirections(
    call: WorkerCall,
    preview: Boolean,
    locate: ((Location?) -> Unit) -> Unit,
    onMap: (Double, Double) -> Unit,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasLocation(context)) }
    var first by remember(call.id) { mutableStateOf<Location?>(null) }
    var failed by remember(call.id) { mutableStateOf(false) }
    var soundEnabled by rememberSaveable(call.id) { mutableStateOf(true) }
    // 처음 한 번은 앱의 위치 요청(권한 안내 포함)으로 읽고, 그 뒤로는 화면이 보이는 동안 2초마다 다시 읽는다.
    LaunchedEffect(call.id) { locate { first = it; failed = it == null; granted = hasLocation(context) } }
    val live by rememberLiveLocation(granted)
    val here = live ?: first
    val heading by rememberHeading()
    // 체험 모드에는 실제 동료 위치가 없다. 처음 잡은 내 위치에서 북동쪽 25m에 가상으로 두고, 그 뒤로는 옮기지 않는다.
    var anchor by remember(call.id) { mutableStateOf<Location?>(null) }
    LaunchedEffect(here != null) { if (anchor == null) anchor = here }
    val target = remember(call.id, call.latitude, call.longitude, preview, anchor) {
        val lat = call.latitude; val lng = call.longitude
        when {
            lat != null && lng != null -> lat to lng
            // 가상 위치는 처음 수신한 위치의 오차를 고려해 배치한다.
            preview -> anchor?.let { Direction.offset(it.latitude, it.longitude, 45.0, Direction.previewMeters(it.takeIf { l -> l.hasAccuracy() }?.accuracy)) }
            else -> null
        }
    }
    val virtual = preview && (call.latitude == null || call.longitude == null)

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SLPill("시스템이 추정", amber = true, estimate = true)
        if (virtual) SLPill("체험 · 가상 위치", neutral = true)
    }
    if (call.latitude == null && !preview) {
        SmallNote("위치를 확인할 수 없어요. 구역 정보와 직접 연락으로 확인해 주세요.", amber = true)
        return
    }
    if (here == null || target == null) {
        // 한 번 읽기에 실패해도 계속 읽는 중이면 기다린다. 권한이 없을 때만 실패로 보인다.
        if (failed && !granted) SmallNote("내 위치를 확인하지 못했어요. 동료의 작업 구역을 확인해 주세요.", amber = true)
        else SmallNote("내 위치를 찾는 중이에요. 건물 안에서는 오래 걸릴 수 있어요.")
        return
    }
    val result = FloatArray(2)
    Location.distanceBetween(here.latitude, here.longitude, target.first, target.second, result)
    val meters = result[0]
    val bearing = (result[1] + 360) % 360
    val myAccuracy = here.accuracy.takeIf { here.hasAccuracy() }
    val targetAccuracy = if (virtual) 0f else call.accuracy?.toFloat()
    val accuracy = Direction.combinedAccuracy(myAccuracy, targetAccuracy)
    if (!Direction.distanceReliable(meters, accuracy)) {
        SmallNote("위치 오차로 거리와 방향을 안내할 수 없어요. 동료의 작업 구역을 확인하거나 직접 연락해 주세요.", amber = true)
        return
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("추정 직선거리", fontSize = 14.sp, color = Muted)
        Text(Direction.distanceText(meters), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Ink)
    }
    GhostButton(if (soundEnabled) "거리 안내음 끄기" else "거리 안내음 켜기", { soundEnabled = !soundEnabled })
    if (soundEnabled && granted) {
        IncidentProximityCue(call.id, Direction.proximityVolume(meters, checkNotNull(accuracy)), here.elapsedRealtimeNanos)
    }
    if (!Direction.directionReliable(meters, accuracy)) return

    val rel = heading?.let { Direction.relative(bearing, it) }
    DirectionBoard(call.id, heading, here, target, myAccuracy, targetAccuracy.takeUnless { virtual })
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(rel?.let(Direction::turnText) ?: "나침반이 없어요 · 위쪽이 북쪽",
            fontSize = 17.sp, color = if (rel != null && Direction.ahead(rel)) Brand else Muted)
    }
    NoteText("지도 위쪽이 북쪽이에요. 파란 점이 나, 빨간 점이 ${call.subjectName} 님이고, 하늘색 부채꼴이 내가 보는 방향이에요. 위치 오차가 있어요. 실제 길과 위험은 현장에서 확인하세요.")
    if (!virtual) SLButton("지도에서 신고 위치 보기", { onMap(target.first, target.second) }, secondary = true, icon = "pin")
}

/**
 * 부지 그림. 위쪽이 북쪽으로 고정되고, 틀(부지)도 움직이지 않는다. 동료(빨강)는 사고가 난 자리에 찍히고,
 * 나(파랑)는 걸은 만큼 움직여 빨강에 다가간다. 파랑에 붙은 하늘색 부채꼴이 폰이 가리키는 방향으로 돈다.
 * 부지 테두리 자료가 아직 서버에 없어서, 지금은 처음 두 점을 담는 틀을 부지 대신 쓴다.
 */
@Composable
private fun DirectionBoard(callId: String, heading: Float?, here: Location, target: Pair<Double, Double>, myAccuracy: Float?, targetAccuracy: Float?) {
    var frame by remember(callId, target) { mutableStateOf<Direction.Frame?>(null) }
    // 틀은 처음 한 번 정한다. 내가 틀 밖으로 나갈 때만 두 점을 다시 담도록 넓힌다.
    LaunchedEffect(here.latitude, here.longitude, target) {
        val now = frame
        if (now == null || !now.holds(here.latitude, here.longitude)) frame = Direction.frameFor(listOf(target, here.latitude to here.longitude))
    }
    val f = frame ?: return
    val (targetE, targetN) = f.local(target.first, target.second)
    val (hereE, hereN) = f.local(here.latitude, here.longitude)
    val east by animateFloatAsState(hereE.toFloat(), tween(1_500), label = "east")
    val north by animateFloatAsState(hereN.toFloat(), tween(1_500), label = "north")
    val span = f.halfSpanM.toFloat()
    // 나침반 값은 이미 부드럽게 했다. 여기서 다시 애니메이션하면 359°→1°에서 한 바퀴 돈다.
    val cone = heading ?: 0f
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val half = with(density) { (minOf(maxWidth, BoardHeight) / 2 - 24.dp).toPx() }
        val px = if (span > 0f) half / span else 1f
        // 격자: 판 크기에 맞는 보기 좋은 간격(5·10·20·50·100·200m)
        val step = Direction.gridStepM(with(density) { 48.dp.toPx() } / px)
        Column {
        Box(Modifier.fillMaxWidth().height(BoardHeight).clip(RoundedCornerShape(14.dp)).background(MapGround, RoundedCornerShape(14.dp)).border(1.dp, Line, RoundedCornerShape(14.dp))) {
        Canvas(Modifier.fillMaxSize()) {
            if (span <= 0f) return@Canvas
            // 격자는 부지 틀에 붙어 있다(틀 가운데 기준).
            // 두 점이 아주 멀면(GPS가 엉뚱한 곳을 잡은 경우) 칸이 1픽셀보다 좁아져 선을 수만 개 그리다 화면이 멈췄다. 그때는 격자를 빼고 두 점만 그린다.
            if (gridVisible(step, px)) {
                var g = center.x % (step * px); while (g < size.width) { drawLine(GridLine, Offset(g, 0f), Offset(g, size.height), 1f); g += step * px }
                g = center.y % (step * px); while (g < size.height) { drawLine(GridLine, Offset(0f, g), Offset(size.width, g), 1f); g += step * px }
            }
            val target = Offset(center.x + targetE.toFloat() * px, center.y - targetN.toFloat() * px)
            val me = Offset(center.x + east * px, center.y - north * px)
            targetAccuracy?.let { drawCircle(Danger.copy(alpha = .10f), (it * px).coerceIn(14.dp.toPx(), size.minDimension / 2), target) }
            myAccuracy?.let { drawCircle(Brand.copy(alpha = .10f), (it * px).coerceIn(14.dp.toPx(), size.minDimension / 2), me) }
            drawLine(Muted, me, target, 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
            // 동료: 사고가 난 자리
            drawCircle(Color.White, 11.dp.toPx(), target)
            drawCircle(Danger, 8.dp.toPx(), target)
            // 내가 보는 방향: 하늘색 부채꼴(내비 앱처럼 점에 붙어 돈다)
            if (heading != null) {
                val reach = 72.dp.toPx()
                drawArc(Brush.radialGradient(listOf(Sky.copy(alpha = .75f), Sky.copy(alpha = 0f)), me, reach), cone - 90f - Direction.CONE_DEG / 2, Direction.CONE_DEG, true,
                    Offset(me.x - reach, me.y - reach), Size(reach * 2, reach * 2))
            }
            drawCircle(Color.White, 10.dp.toPx(), me)
            drawCircle(Brand, 7.dp.toPx(), me)
        }
        Text("N ↑", Modifier.align(Alignment.TopEnd).padding(10.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Muted)
        }
        // 축척은 판 밖에 둔다. 판 안에 두면 점이 모서리에 올 때 가린다.
        if (gridVisible(step, px)) Row(Modifier.padding(top = 6.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(with(density) { (step * px).toDp() }).height(2.dp).background(Muted))
            Text("  격자 한 칸 ${Direction.lengthText(step)}", fontSize = 12.sp, color = Muted)
        }
        }
    }
}

private val BoardHeight = 300.dp
private val MapGround = Color(0xFFF1F3F5)
private val GridLine = Color(0xFFE1E5EA)
private val Sky = Color(0xFF4FA3F7)

private fun hasLocation(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** 화면이 보이는 동안 2초마다 위치를 읽는다. GPS가 10초 안에 잡혔으면 기지국·와이파이 위치로 덮지 않는다. */
@Composable
private fun rememberLiveLocation(granted: Boolean): State<Location?> {
    val context = LocalContext.current
    val location = remember { mutableStateOf<Location?>(null) }
    DisposableEffect(granted) {
        val manager = context.getSystemService(LocationManager::class.java)
        var gpsAt = 0L
        val listener = LocationListener { fix ->
            val now = SystemClock.elapsedRealtime()
            if (fix.provider == LocationManager.GPS_PROVIDER) gpsAt = now else if (now - gpsAt < 10_000) return@LocationListener
            if (fix.latitude.isFinite() && fix.longitude.isFinite()) location.value = fix
        }
        if (granted) runCatching {
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (manager.isProviderEnabled(provider)) manager.requestLocationUpdates(provider, 2_000L, 0f, listener, Looper.getMainLooper())
            }
        }
        onDispose { runCatching { manager.removeUpdates(listener) } }
    }
    return location
}

/** 폰이 가리키는 방향(북쪽 0°). 세워 들면 카메라 쪽 방향으로 바꿔 읽는다. 나침반이 없으면 null */
@Composable
private fun rememberHeading(): State<Float?> {
    val context = LocalContext.current
    val heading = remember { mutableStateOf<Float?>(null) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(SensorManager::class.java)
        val rotation = FloatArray(9); val remapped = FloatArray(9); val orientation = FloatArray(3)
        var lastAt = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastAt < 60) return
                lastAt = now
                SensorManager.getRotationMatrixFromVector(rotation, event.values)
                SensorManager.getOrientation(rotation, orientation)
                // 폰을 거의 세워 들면 눕힌 기준의 방향이 흔들린다. 화면 뒤쪽(카메라) 방향으로 다시 계산한다.
                if (abs(Math.toDegrees(orientation[1].toDouble())) > 60) {
                    SensorManager.remapCoordinateSystem(rotation, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
                    SensorManager.getOrientation(remapped, orientation)
                }
                val next = ((Math.toDegrees(orientation[0].toDouble()) + 360) % 360).toFloat()
                heading.value = Direction.smooth(heading.value, next)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: manager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        sensor?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { manager.unregisterListener(listener) }
    }
    return heading
}

/** 격자 칸이 4픽셀 이상일 때만 격자를 그린다. 더 좁으면 선이 너무 많아 화면이 멈춘다. */
internal fun gridVisible(stepM: Float, pxPerM: Float): Boolean = stepM * pxPerM >= 4f
