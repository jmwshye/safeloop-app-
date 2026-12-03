package com.safeloop.app

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

/**
 * 개발용 빌드의 블루투스 근접 측정. 폰 두 대 이상에서 열어 한 대는 신호를 내고 다른 폰은 들으며,
 * 거리·층·벽을 메모로 붙여 CSV로 내보낸다. 측정 결과를 현장 성능이라고 말하지 않는다.
 */
@Composable fun BleSheet(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("safeloop", Context.MODE_PRIVATE) }
    val token = remember { BleProximity.measureToken(prefs) }
    val advertiser = remember { BleAdvertiser(context) }
    val scanner = remember { BleScanner(context) }
    val collector = remember { NearbyCollector(ownToken = token) }
    val pending = remember { ConcurrentLinkedQueue<String>() }
    val note = remember { AtomicReference("") }
    var noteText by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(BleRadio.status(context)) }
    var advertising by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var phones by remember { mutableStateOf(emptyList<NearbyPhone>()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var rows by remember { mutableIntStateOf(0) }
    var inService by remember { mutableStateOf(BleProximity.inService(context)) }
    var lastNearby by remember { mutableStateOf(BleProximity.lastNearby(context)) }
    var confirmClear by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { status = BleRadio.status(context) }

    suspend fun flush() {
        val batch = generateSequence { pending.poll() }.toList()
        rows = withContext(Dispatchers.IO) { BleMeasureLog.append(context, batch); BleMeasureLog.count(context) }
    }
    LaunchedEffect(Unit) {
        rows = withContext(Dispatchers.IO) { BleMeasureLog.count(context) }
        while (true) {
            status = BleRadio.status(context)
            if (status != BleRadio.Status.READY) { if (advertising) { advertiser.stop(); advertising = false }; if (listening) { scanner.stop(); listening = false } }
            now = System.currentTimeMillis()
            phones = collector.snapshot()
            lastNearby = BleProximity.lastNearby(context)
            if (pending.isNotEmpty()) flush()
            delay(1000)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            advertiser.stop(); scanner.stop()
            val batch = generateSequence { pending.poll() }.toList()
            if (batch.isNotEmpty()) Thread { BleMeasureLog.append(context.applicationContext, batch) }.start()
        }
    }

    ScreenHead("블루투스 근접 측정", "폰 두 대 이상에서 열어요. 한 대는 신호를 내고 다른 폰은 들으면서, 거리·층·벽을 메모에 적어요. 개발용 빌드에만 있어요.")
    SLCard(color = BrandSoft) {
        Text("이 폰 번호 $token", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text("블루투스: ${status.label}", fontSize = 14.sp, color = Muted)
        when (status) {
            BleRadio.Status.NO_PERMISSION -> SLButton("권한 허용하기", { permission.launch(BleRadio.permissions()) })
            BleRadio.Status.OFF -> SLButton("블루투스 설정 열기", { runCatching { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) } }, secondary = true)
            else -> {}
        }
    }
    val ready = status == BleRadio.Status.READY
    BleSwitch("신호 내기", "저전력 · 약 1초 간격 · 기기 이름 없이 번호만", advertising, ready) { on ->
        if (!on) { advertiser.stop(); advertising = false }
        else advertising = advertiser.start(token) { code -> advertising = false; onMessage("신호를 내지 못했어요. (코드 $code)") }.also { if (!it) onMessage("신호를 내지 못했어요. 블루투스 상태를 확인해 주세요.") }
    }
    BleSwitch("듣기", "들릴 때마다 한 줄씩 기록해요", listening, ready) { on ->
        if (!on) { scanner.stop(); listening = false }
        else {
            collector.clear(); phones = emptyList()
            listening = scanner.start(lowLatency = true, onSeen = { t, rssi, at ->
                collector.add(t, rssi, at)
                if (t != token) pending.add(BleMeasureLog.row(at, token, t, rssi, note.get()))
            }) { code -> listening = false; onMessage("듣기를 시작하지 못했어요. (코드 $code) 30초 안에 여러 번 껐다 켜면 막혀요.") }
                .also { if (!it) onMessage("듣기를 시작하지 못했어요. 블루투스 상태를 확인해 주세요.") }
        }
    }
    SLField("측정 메모", noteText, { noteText = it; note.set(it) }, placeholder = "예: 같은 층 10m · 주머니 · 벽 1개")
    if (listening) {
        if (phones.isEmpty()) SmallNote("아직 들린 폰이 없어요.")
        else FlatBox {
            phones.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider(color = Line)
                NearbyRow(p, now)
            }
        }
    }
    Text("세기는 몸·주머니·벽에 따라 크게 흔들려 거리를 정확히 재지 못해요. 팀원이 만든 측정이라 현장 성능이 아니에요.", fontSize = 13.sp, lineHeight = 20.sp, color = Muted)

    SectionHeading("감시와 함께 시험")
    BleSwitch("감시 중에도 켜기", "감시하는 동안 신호를 내고, 움직임 변화가 감지되면 10초 듣고 이 폰에만 남겨요. 체험 모드에서는 켜지지 않아요. 감시를 다시 켜야 적용돼요.", inService, true) { on ->
        BleProximity.setInService(context, on); inService = BleProximity.inService(context)
    }
    lastNearby?.let { record ->
        SLCard {
            Text("마지막 감지 때 들린 폰 · ${clockText(record.detectedAt)}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
            if (record.phones.isEmpty()) Text(if (record.note.isNotBlank()) "듣지 못했어요: ${record.note}" else "들린 폰이 없었어요.", fontSize = 14.sp, color = Muted)
            record.phones.forEach { Text("${it.token} · 가장 셈 ${it.rssi} dBm · ${it.count}회", fontSize = 14.sp, color = Ink) }
        }
    }

    SLButton("기록 내보내기(CSV) · ${rows}줄", {
        scope.launch {
            runCatching {
                flush()
                val file = withContext(Dispatchers.IO) { BleMeasureLog.export(context) }
                val uri = FileProvider.getUriForFile(context, "com.safeloop.app.files", file)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "블루투스 측정 기록 내보내기"))
            }.onFailure { onMessage("기록을 내보내지 못했어요.") }
        }
    }, enabled = rows > 0, secondary = true)
    SLButton(if (confirmClear) "한 번 더 누르면 모두 지워요" else "기록 모두 지우기", {
        if (!confirmClear) confirmClear = true
        else scope.launch { pending.clear(); withContext(Dispatchers.IO) { BleMeasureLog.clear(context) }; rows = 0; confirmClear = false }
    }, enabled = rows > 0, secondary = !confirmClear, color = Danger)
}

@Composable private fun BleSwitch(title: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
            Text(detail, fontSize = 14.sp, lineHeight = 20.sp, color = Muted)
        }
        Switch(on, onChange, enabled = enabled)
    }
}

@Composable private fun NearbyRow(p: NearbyPhone, now: Long) {
    Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("${p.token} · 지금 ${p.last} dBm", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text("가장 셈 ${p.rssi} dBm · ${p.count}회 · ${((now - p.seenAt) / 1000).coerceAtLeast(0)}초 전", fontSize = 14.sp, color = Muted)
    }
}
