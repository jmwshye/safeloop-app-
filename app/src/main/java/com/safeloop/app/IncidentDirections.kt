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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 3-5 '가는 중' 화면. 위쪽 판은 위에서 본 부지(북쪽 위 고정), 아래쪽 판은 동료가 있는 동에 들어오면 펼치는 단면이다.
 * 내 위치·기압은 이 폰에서만 쓴다. 이 화면 때문에 서버로 보내지 않는다. 거리·방향·높이는 모두 시스템 추정이다.
 * 체험 모드는 GPS·기압계 없이 EnRouteDemo 대본을 재생한다.
 */
@Composable
fun IncidentDirections(
    call: WorkerCall,
    preview: Boolean,
    plan: SitePlan?,
    checkIn: FloorEstimate.Baseline?,
    locate: ((Location?) -> Unit) -> Unit,
    onMap: (Double, Double) -> Unit,
) {
    if (preview) { DemoDirections(call); return }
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
    val pressure by rememberPressure()
    // 수락한 뒤 처음 읽은 기압. 몇 분 사이의 오르내림은 날씨 영향이 거의 없어 "수락 뒤 몇 m 올라왔는지"를 믿을 만하게 보여 준다.
    var acceptHpa by rememberSaveable(call.id) { mutableStateOf<Double?>(null) }
    LaunchedEffect(pressure != null) { if (acceptHpa == null) acceptHpa = pressure }
    val lat = call.latitude; val lng = call.longitude
    if (lat == null || lng == null) {
        SLPill("시스템이 추정", amber = true, estimate = true)
        SmallNote("위치를 확인할 수 없어요. 구역 정보와 직접 연락으로 확인해 주세요.", amber = true)
        return
    }
    val now = here?.time ?: System.currentTimeMillis()
    EnRouteBody(
        EnRouteModel(
            callId = call.id, subjectName = call.subjectName, plan = plan, target = GeoPoint(lat, lng), targetAccuracyM = call.accuracy,
            me = here?.let { GeoPoint(it.latitude, it.longitude) }, myAccuracyM = here?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble(),
            fixAt = (here?.elapsedRealtimeNanos ?: 0L) / 1_000_000L, heading = heading, zoneText = call.zone,
            targetHeight = call.targetHeight, heightLine = call.heightLine,
            mine = EnRouteHeight.mine(checkIn, pressure, now),
            climbM = EnRouteHeight.climb(acceptHpa?.let { FloorEstimate.Baseline(it, 0L) }, pressure),
            virtual = false,
            waiting = when {
                here != null -> null
                failed && !granted -> "내 위치를 확인하지 못했어요. 동료의 작업 구역을 확인해 주세요."
                else -> "내 위치를 찾는 중이에요. 건물 안에서는 오래 걸릴 수 있어요."
            },
        ),
        sound = { meters, accuracy ->
            GhostButton(if (soundEnabled) "거리 안내음 끄기" else "거리 안내음 켜기", { soundEnabled = !soundEnabled })
            if (soundEnabled && granted) IncidentProximityCue(call.id, Direction.proximityVolume(meters, accuracy), here?.elapsedRealtimeNanos ?: 0L)
        },
    )
    SLButton("지도에서 신고 위치 보기", { onMap(lat, lng) }, secondary = true, icon = "pin")
}

/** 체험 모드: 60초 대본을 1초마다 한 칸씩 재생한다(실제 GPS처럼 띄엄띄엄 오고, 마커가 그 사이를 이어 간다). */
@Composable
private fun DemoDirections(call: WorkerCall) {
    var t by rememberSaveable(call.id) { mutableLongStateOf(0L) }
    LaunchedEffect(call.id) { while (true) { delay(1_000); if (t < EnRouteDemo.LENGTH_MS) t += 1_000 } }
    val f = EnRouteDemo.at(t)
    EnRouteBody(
        EnRouteModel(
            callId = call.id, subjectName = call.subjectName, plan = EnRouteDemo.plan, target = EnRouteDemo.target,
            targetAccuracyM = EnRouteDemo.TARGET_ACCURACY_M, me = f.pos, myAccuracyM = f.accuracyM, fixAt = f.at, heading = f.headingDeg,
            zoneText = "101동", targetHeight = EnRouteDemo.targetHeight,
            heightLine = EnRouteDemo.targetHeight.height?.let { FloorEstimate.heightDiffLabel(it) }?.let { "출근한 곳보다 $it" },
            mine = FloorEstimate.Height(f.climbM, 0.8), climbM = f.climbM, virtual = true, waiting = null,
        ),
        sound = null,
    )
    SLCard {
        Text("체험 대본 ${f.scene + 1}/${EnRouteDemo.scenes.size} · ${EnRouteDemo.sceneText[f.scene]}", fontSize = 15.sp, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { GhostButton("처음부터", { t = 0L }) }
            Box(Modifier.weight(1f)) {
                GhostButton("다음 장면", { t = EnRouteDemo.scenes.firstOrNull { it > t } ?: EnRouteDemo.LENGTH_MS }, enabled = t < EnRouteDemo.LENGTH_MS)
            }
        }
    }
}

/** 화면 한 장을 그리는 데 필요한 값. 실제(센서)와 체험(대본)이 같은 모양으로 넣는다. */
private data class EnRouteModel(
    val callId: String,
    val subjectName: String,
    val plan: SitePlan?,
    val target: GeoPoint,
    val targetAccuracyM: Double?,
    val me: GeoPoint?,
    val myAccuracyM: Double?,
    /** 위치를 받은 순간(같은 위치를 두 번 넣지 않게 하는 열쇠) */
    val fixAt: Long,
    val heading: Float?,
    val zoneText: String,
    val targetHeight: TargetHeight?,
    val heightLine: String?,
    val mine: FloorEstimate.Height?,
    val climbM: Double?,
    val virtual: Boolean,
    val waiting: String?,
)

@Composable
private fun EnRouteBody(m: EnRouteModel, sound: (@Composable (Float, Float) -> Unit)?) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SLPill("시스템이 추정", amber = true, estimate = true)
        if (m.virtual) SLPill("체험 · 가상 위치", neutral = true)
    }
    val plan = m.plan
    // 틀: 도면이 있으면 부지 전체를 담고 고정한다. 내가 틀 밖으로 나가면 나까지 담게 넓힌다. 도면이 없으면 두 점을 담는다.
    var frame by remember(m.callId, plan) { mutableStateOf(plan?.let { PlanGeo.frameFor(it, listOf(m.target)) }) }
    LaunchedEffect(m.me, plan) {
        val me = m.me ?: return@LaunchedEffect
        val now = frame
        if (now == null || !now.holds(me.lat, me.lng)) {
            val pts = (plan?.boundary.orEmpty().ifEmpty { plan?.zones?.flatMap { it.polygon }.orEmpty() }) + m.target + me
            frame = Direction.frameFor(pts.map { it.lat to it.lng }, margin = if (plan != null) .12 else .3)
        }
    }
    val f = frame ?: Direction.frameFor(listOf(m.target.lat to m.target.lng))
    val targetZone = remember(m.callId, plan, f) { plan?.let { PlanGeo.targetZone(it, f, m.zoneText, m.target, m.targetAccuracyM) } }
    val zoneShape = remember(targetZone, f) { targetZone?.polygon?.map { PlanGeo.local(f, it) } }
    // 틀이 바뀌면 좌표가 달라지므로 처음부터 다시 쌓는다.
    val track = remember(m.callId, f) { MarkerTrack() }
    val trail = remember(m.callId, f) { Trail() }
    val gate = remember(m.callId, f) { ZoneGate() }
    var me by remember(m.callId) { mutableStateOf<Pt?>(null) }
    var gateOpen by remember(m.callId) { mutableStateOf(false) }
    LaunchedEffect(m.fixAt, f) {
        val raw = m.me?.let { PlanGeo.local(f, it) } ?: return@LaunchedEffect
        val acc = m.myAccuracyM ?: 50.0
        track.push(raw, acc, m.fixAt)?.let { p -> me = p; if (acc <= 30.0) trail.add(p) }
        gateOpen = gate.step(zoneShape?.let { shape -> me?.let { PlanGeo.signedDistM(shape, it) } }, m.myAccuracyM)
    }
    val targetPt = PlanGeo.local(f, m.target)
    val mePt = me
    val meters = mePt?.dist(targetPt)?.toFloat()
    val accuracy = Direction.combinedAccuracy(m.myAccuracyM?.toFloat(), if (m.virtual) 0f else m.targetAccuracyM?.toFloat())
    val distanceOk = meters != null && Direction.distanceReliable(meters, accuracy)
    val directionOk = meters != null && Direction.directionReliable(meters, accuracy)
    val bearing = if (mePt != null) ((Math.toDegrees(kotlin.math.atan2(targetPt.e - mePt.e, targetPt.n - mePt.n)) + 360) % 360).toFloat() else null
    val rel = if (directionOk && bearing != null) m.heading?.let { Direction.relative(bearing, it) } else null

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            m.waiting != null -> SmallNote(m.waiting, amber = true)
            distanceOk -> {
                Text("추정 직선거리", fontSize = 14.sp, color = Muted)
                Text(Direction.distanceText(meters!!), fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Ink)
            }
            else -> SmallNote("위치 오차가 커서 거리와 방향을 안내하지 않아요. 동료의 작업 구역을 확인하거나 직접 연락해 주세요.", amber = true)
        }
    }
    if (distanceOk && sound != null) sound(meters!!, checkNotNull(accuracy))
    TopView(f, plan, targetZone?.id, targetPt, m.targetAccuracyM, mePt, m.myAccuracyM, if (directionOk) m.heading else null, trail, directionOk)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                !directionOk -> "방향은 위치 오차가 줄면 보여요"
                rel != null -> Direction.turnText(rel)
                else -> "나침반이 없어요 · 위쪽이 북쪽"
            },
            fontSize = 17.sp, color = if (rel != null && Direction.ahead(rel)) Brand else Muted,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (targetZone != null) SidePanel(targetZone, gateOpen, m)
    NoteText("지도 위쪽이 북쪽이에요. 파란 화살표가 나, 빨간 점이 ${m.subjectName} 님 폰이 감지된 자리예요. 위치 오차가 있어요. 실제 길과 장애물을 보고 안전하게 가 주세요.")
}

/** 위에서 본 부지. 위쪽이 북쪽으로 고정이다. 동료 폰이 감지된 동은 빨간 테두리로 칠한다. */
@Composable
private fun TopView(
    f: Direction.Frame, plan: SitePlan?, targetZoneId: String?, target: Pt, targetAccuracy: Double?,
    me: Pt?, myAccuracy: Double?, heading: Float?, trail: Trail, showLine: Boolean,
) {
    val reduce = reduceMotion()
    val spec = tween<Float>(if (reduce) 0 else 2_000, easing = LinearEasing)
    val east by animateFloatAsState((me?.e ?: 0.0).toFloat(), spec, label = "east")
    val north by animateFloatAsState((me?.n ?: 0.0).toFloat(), spec, label = "north")
    val shapes = remember(plan, f) {
        plan?.zones?.map { z -> Triple(z, z.polygon.map { PlanGeo.local(f, it) }, centroid(z.polygon.map { PlanGeo.local(f, it) })) }.orEmpty()
    }
    val boundary = remember(plan, f) { plan?.boundary?.map { PlanGeo.local(f, it) }.orEmpty() }
    val measurer = rememberTextMeasurer()
    val span = f.halfSpanM.toFloat()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        // 도면이 있으면 부지(와 나·동료)가 판을 가로세로로 꽉 채우게 맞춘다. 없으면 틀(정사각형)을 판의 짧은 변에 맞춘다.
        val content = boundary.ifEmpty { shapes.flatMap { it.second } } + listOfNotNull(target, me)
        val halfW = with(density) { (maxWidth / 2 - 18.dp).toPx() }
        val halfH = with(density) { (BoardHeight / 2 - 18.dp).toPx() }
        val px = if (plan != null && content.isNotEmpty()) minOf(halfW / content.maxOf { kotlin.math.abs(it.e) }.coerceAtLeast(15.0).toFloat(), halfH / content.maxOf { kotlin.math.abs(it.n) }.coerceAtLeast(15.0).toFloat())
            else if (span > 0f) minOf(halfW, halfH) / span else 1f
        val step = Direction.gridStepM(with(density) { 48.dp.toPx() } / px)
        Column {
            Box(
                Modifier.fillMaxWidth().height(BoardHeight).clip(SignShape).background(MapGround, SignShape).border(1.dp, Line, SignShape)
                    .semantics { contentDescription = "위에서 본 부지 그림. 파란 화살표가 나, 빨간 점이 동료 폰이 감지된 자리" },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    if (span <= 0f) return@Canvas
                    fun at(p: Pt) = Offset(center.x + p.e.toFloat() * px, center.y - p.n.toFloat() * px)
                    fun path(points: List<Pt>) = Path().apply { points.forEachIndexed { i, p -> val o = at(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }; close() }
                    if (plan == null && gridVisible(step, px)) {
                        var g = center.x % (step * px); while (g < size.width) { drawLine(GridLine, Offset(g, 0f), Offset(g, size.height), 1f); g += step * px }
                        g = center.y % (step * px); while (g < size.height) { drawLine(GridLine, Offset(0f, g), Offset(size.width, g), 1f); g += step * px }
                    }
                    if (boundary.size >= 3) {
                        val b = path(boundary)
                        drawPath(b, SiteFill)
                        drawPath(b, Muted, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))))
                    }
                    for ((z, pts, c) in shapes) {
                        val hit = z.id == targetZoneId
                        val p = path(pts)
                        drawPath(p, if (hit) DangerSoft else NeutralFill)
                        drawPath(p, if (hit) Danger else Line, style = Stroke((if (hit) 2.5 else 1.0).dp.toPx()))
                        val label = measurer.measure(z.name, TextStyle(fontSize = 12.sp, fontWeight = if (hit) FontWeight.Bold else FontWeight.Normal, color = if (hit) Danger else Muted))
                        // 이름은 동 위쪽 테두리 바로 위에 둔다. 가운데 두면 안에 찍힌 점이 가린다.
                        val top = at(Pt(c.e, pts.maxOf { it.n }))
                        drawText(label, topLeft = Offset(top.x - label.size.width / 2f, top.y - label.size.height - 2.dp.toPx()))
                    }
                    if (trail.points.size >= 2) {
                        val t = Path().apply { trail.points.forEachIndexed { i, p -> val o = at(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
                        drawPath(t, Brand.copy(alpha = .35f), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    val tgt = at(target)
                    targetAccuracy?.let { drawCircle(Danger.copy(alpha = .10f), (it.toFloat() * px).coerceIn(14.dp.toPx(), size.minDimension / 2), tgt) }
                    drawCircle(Color.White, 11.dp.toPx(), tgt)
                    drawCircle(Danger, 8.dp.toPx(), tgt)
                    if (me == null) return@Canvas
                    val mine = Offset(center.x + east * px, center.y - north * px)
                    myAccuracy?.let { drawCircle(Brand.copy(alpha = .10f), (it.toFloat() * px).coerceIn(14.dp.toPx(), size.minDimension / 2), mine) }
                    if (showLine) drawLine(Muted, mine, tgt, 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
                    if (heading != null) {
                        val reach = 64.dp.toPx()
                        drawArc(Brush.radialGradient(listOf(Sky.copy(alpha = .6f), Sky.copy(alpha = 0f)), mine, reach), heading - 90f - Direction.CONE_DEG / 2, Direction.CONE_DEG, true,
                            Offset(mine.x - reach, mine.y - reach), Size(reach * 2, reach * 2))
                        // 내비 화살표. 폰이 가리키는 방향으로 돈다.
                        val u = 1.dp.toPx()
                        val arrow = Path().apply {
                            moveTo(mine.x, mine.y - 13 * u); lineTo(mine.x + 9 * u, mine.y + 10 * u); lineTo(mine.x, mine.y + 5 * u); lineTo(mine.x - 9 * u, mine.y + 10 * u); close()
                        }
                        rotate(heading, mine) {
                            drawPath(arrow, Color.White, style = Stroke(4 * u, join = StrokeJoin.Round))
                            drawPath(arrow, Brand)
                        }
                    } else {
                        drawCircle(Color.White, 10.dp.toPx(), mine)
                        drawCircle(Brand, 7.dp.toPx(), mine)
                    }
                }
                Text("N ↑", Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.White.copy(alpha = .9f), TagShape).padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Muted)
            }
            Row(Modifier.padding(top = 6.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(with(density) { (step * px).toDp() }).height(2.dp).background(Muted))
                Text("  ${Direction.lengthText(step)}", fontSize = 12.sp, color = Muted)
            }
        }
    }
}

private fun centroid(points: List<Pt>) = Pt(points.sumOf { it.e } / points.size, points.sumOf { it.n } / points.size)

/**
 * 옆에서 본 동(단면). 동료가 있는 동에 들어오면 펼친다. 들어오기 전에는 동료 폰 높이를 한 줄로만 보인다.
 * 높이는 m로 먼저 쓰고, 층 높이를 입력한 동에서만 괄호로 층을 붙인다.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SidePanel(zone: PlanZone, open: Boolean, m: EnRouteModel) {
    val target = m.targetHeight?.height
    if (!open) {
        SLCard {
            Text("옆에서 본 ${zone.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink)
            Text(m.heightLine?.let { "동료 폰 높이: $it" } ?: "동료 폰 높이는 아직 알 수 없어요", fontSize = 15.sp, color = Ink)
            Text("${zone.name}에 들어가면 단면이 펼쳐져요", fontSize = 13.sp, color = Muted)
        }
        return
    }
    val mine = m.mine
    val diff = if (target != null && mine != null) EnRouteHeight.diff(target, mine) else null
    val instruction = diff?.let(EnRouteHeight::instruction)
    SLCard {
        // 큰 글씨(1.5배)에서 칩이 잘리지 않게 줄을 넘긴다.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("옆에서 본 ${zone.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink)
            SLPill("시스템이 추정", amber = true, estimate = true)
        }
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            when {
                instruction != null -> {
                    Text(instruction, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Ink)
                    EnRouteHeight.floorNote(diff, zone)?.let { Text(it, fontSize = 17.sp, color = Ink) }
                }
                target != null -> Text(m.heightLine?.let { "동료 폰: $it" } ?: "동료 폰 높이를 확인하는 중이에요", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
                else -> Text("높이를 추정할 수 없어요 · 신고 구역: ${m.zoneText}", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
            }
            if (instruction == null && mine == null && target != null) Text("내 높이는 알 수 없어요", fontSize = 14.sp, color = Muted)
            m.climbM?.let { Text(EnRouteHeight.climbText(it), fontSize = 14.sp, color = Muted) }
        }
        Section(zone, target, mine)
        Text("출근한 곳 높이 기준 · 실제와 다를 수 있어요", fontSize = 12.sp, color = Muted)
    }
}

/** 단면 그림. 0m는 1층 바닥(출근한 곳). 층 높이를 입력한 동만 층 선과 층 이름을 그린다. */
@Composable
private fun Section(zone: PlanZone, target: FloorEstimate.Height?, mine: FloorEstimate.Height?) {
    val measurer = rememberTextMeasurer()
    val floorM = zone.floorHeightM
    val lift = FloorEstimate.BASELINE_PHONE_M
    val t = target?.let { FloorEstimate.Height(it.centerM + lift, it.errorM) }
    val me = mine?.let { FloorEstimate.Height(it.centerM + lift, it.errorM) }
    val topBuilding = if (floorM != null && zone.floorsAbove != null) zone.floorsAbove * floorM else 0.0
    val bottomBuilding = if (floorM != null && zone.floorsBelow != null) -zone.floorsBelow * floorM else 0.0
    val top = listOfNotNull(topBuilding + 1.5, t?.toM?.plus(1.5), me?.toM?.plus(1.5), 6.0).max()
    val bottom = listOfNotNull(bottomBuilding - 1.0, t?.fromM?.minus(1.0), me?.fromM?.minus(1.0), -1.5).min()
    Box(
        Modifier.fillMaxWidth().height(SectionHeight).clip(SignShape).background(MapGround, SignShape).border(1.dp, Line, SignShape)
            .semantics { contentDescription = "옆에서 본 ${zone.name} 단면. 빨간 띠가 동료 폰 높이, 파란 띠가 내 높이" },
    ) {
        Canvas(Modifier.fillMaxSize().padding(vertical = 8.dp)) {
            val h = size.height; val w = size.width
            fun y(m: Double) = (h * (top - m) / (top - bottom)).toFloat()
            val left = w * .26f; val right = w * .70f
            // 건물 몸통
            if (topBuilding > 0 || bottomBuilding < 0) drawRect(Color.White, Offset(left, y(topBuilding)), Size(right - left, y(bottomBuilding) - y(topBuilding)))
            val label = { text: String, x: Float, yy: Float, color: Color, bold: Boolean ->
                val l = measurer.measure(text, TextStyle(fontSize = 11.sp, color = color, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
                drawText(l, topLeft = Offset(x, yy - l.size.height / 2f))
            }
            if (floorM != null) {
                val from = zone.floorsBelow?.let { -it } ?: 0
                val to = zone.floorsAbove ?: kotlin.math.ceil(top / floorM).toInt()
                for (i in from until to) {
                    val y0 = y(i * floorM)
                    drawLine(Line, Offset(left, y0), Offset(right, y0), 1.dp.toPx())
                    val name = floorLabel(if (i >= 0) i + 1 else i)
                    label(name, 4.dp.toPx(), y((i + .5) * floorM), Muted, false)
                }
                drawLine(Line, Offset(left, y(to * floorM)), Offset(right, y(to * floorM)), 1.dp.toPx())
            } else {
                // 층 높이를 모르면 미터 눈금만
                var mm = 0.0
                while (mm <= top) { label("${mm.toInt()}m", 4.dp.toPx(), y(mm), Muted, false); drawLine(GridLine, Offset(left, y(mm)), Offset(right, y(mm)), 1f); mm += 5.0 }
            }
            drawLine(Ink, Offset(0f, y(0.0)), Offset(w, y(0.0)), 2.dp.toPx())
            if (topBuilding > 0) drawRect(Muted, Offset(left, y(topBuilding)), Size(right - left, y(bottomBuilding) - y(topBuilding)), style = Stroke(1.5.dp.toPx()))
            t?.let {
                drawRect(Danger.copy(alpha = .18f), Offset(left + (right - left) * .52f, y(it.toM)), Size((right - left) * .4f, y(it.fromM) - y(it.toM)))
                val c = Offset(left + (right - left) * .72f, y(it.centerM))
                drawCircle(Color.White, 8.dp.toPx(), c); drawCircle(Danger, 6.dp.toPx(), c)
                label("동료 폰", right + 6.dp.toPx(), y(it.centerM), Danger, true)
            }
            me?.let {
                drawRect(Brand.copy(alpha = .18f), Offset(left + (right - left) * .08f, y(it.toM)), Size((right - left) * .4f, y(it.fromM) - y(it.toM)))
                val c = Offset(left + (right - left) * .28f, y(it.centerM))
                drawCircle(Color.White, 8.dp.toPx(), c); drawCircle(Brand, 6.dp.toPx(), c)
                label("나", right + 6.dp.toPx(), y(it.centerM).let { yy -> if (t != null && kotlin.math.abs(yy - y(t.centerM)) < 14.dp.toPx()) yy + 14.dp.toPx() else yy }, Brand, true)
            }
        }
    }
}

/** 화면이 보이는 동안 1초마다 기압(hPa)을 읽고 최근 5개의 가운데 값을 낸다. 문 여닫음·바람으로 튀는 값을 줄인다. 기압계가 없으면 null */
@Composable
private fun rememberPressure(): State<Double?> {
    val context = LocalContext.current
    val value = remember { mutableStateOf<Double?>(null) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(SensorManager::class.java)
        val recent = ArrayDeque<Float>()
        var lastAt = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastAt < 1_000) return
                lastAt = now
                val hpa = event.values.firstOrNull()?.takeIf { it in 300f..1100f } ?: return
                recent.addLast(hpa); if (recent.size > 5) recent.removeFirst()
                value.value = recent.sorted()[recent.size / 2].toDouble()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        manager.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
        onDispose { manager.unregisterListener(listener) }
    }
    return value
}

private val BoardHeight = 260.dp
private val SectionHeight = 190.dp
private val SiteFill = Color(0xFFFAFAF7)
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
