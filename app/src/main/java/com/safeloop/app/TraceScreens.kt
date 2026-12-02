package com.safeloop.app

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 개발용 빌드의 감지 시험 기록. 정답을 붙여 지금 기준의 놓침·오탐을 바로 센다. 시연 기록을 현장 성능이라고 말하지 않는다. */
@Composable fun TraceSheet(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(TraceStore.enabled(context)) }
    var version by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    val entries by produceState(emptyList<TraceStore.Entry>(), version) { value = withContext(Dispatchers.IO) { TraceStore.list(context) } }
    val summary by produceState<TraceReplay.Summary?>(null, version) { value = withContext(Dispatchers.IO) { TraceStore.evaluate(context) } }

    ScreenHead("감지 시험 기록", "감시를 켠 동안 3G 넘는 충격마다 앞 10초·뒤 관찰 구간의 센서 값을 이 폰에만 남겨요. 개발용 빌드에만 있어요.")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("충격마다 기록", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
            Text("기록 ${entries.size}건 · 감지된 것과 안 된 것 모두", fontSize = 14.sp, color = Muted)
        }
        Switch(on, { on = it; TraceStore.setEnabled(context, it) })
    }
    summary?.let { s ->
        SLCard(color = BrandSoft) {
            Text("지금 기준으로 다시 돌린 결과", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
            Text(s.text, fontSize = 14.sp, lineHeight = 22.sp, color = Ink)
            if (s.byKind.isNotEmpty()) Text("v1 판정: " + s.byKind.entries.joinToString(" · ") { "${it.key.label} ${it.value}" }, fontSize = 13.sp, lineHeight = 20.sp, color = Muted)
            Text("팀원이 일부러 만든 동작 기록이에요. 현장 성능이 아니에요.", fontSize = 13.sp, color = Muted)
        }
    }
    if (entries.isNotEmpty()) FlatBox {
        entries.take(30).forEachIndexed { i, entry ->
            if (i > 0) HorizontalDivider(color = Line)
            TraceRow(entry) { situation, position -> scope.launch { withContext(Dispatchers.IO) { TraceStore.label(context, entry.name, situation, position) }; version++ } }
        }
    }
    SLButton("기록 내보내기(zip)", {
        scope.launch {
            runCatching {
                val file = withContext(Dispatchers.IO) { TraceStore.export(context) }
                val uri = FileProvider.getUriForFile(context, "com.safeloop.app.files", file)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "감지 시험 기록 내보내기"))
            }.onFailure { onMessage("기록을 내보내지 못했어요.") }
        }
    }, enabled = entries.isNotEmpty(), secondary = true)
    SLButton(if (confirmClear) "한 번 더 누르면 모두 지워요" else "기록 모두 지우기", {
        if (!confirmClear) confirmClear = true
        else scope.launch { withContext(Dispatchers.IO) { TraceStore.clear(context) }; confirmClear = false; version++ }
    }, enabled = entries.isNotEmpty(), secondary = !confirmClear, color = Danger)
}

@Composable private fun TraceRow(entry: TraceStore.Entry, onLabel: (TraceSituation, TracePosition) -> Unit) {
    var situation by remember(entry.name, entry.situation) { mutableStateOf(entry.situation) }
    var position by remember(entry.name, entry.position) { mutableStateOf(entry.position) }
    fun save() { val s = situation; val p = position; if (s != null && p != null && (s != entry.situation || p != entry.position)) onLabel(s, p) }
    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val time = entry.name.removePrefix("trace-").removeSuffix(".csv").let { "${it.substring(4, 6)}/${it.substring(6, 8)} ${it.substring(9, 11)}:${it.substring(11, 13)}:${it.substring(13, 15)}" }
        Text("$time · ${if (entry.detectedLive) "감지됨" else "감지 안 됨"}${entry.kind?.let { " · ${it.label}" }.orEmpty()}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TraceSituation.entries.forEach { s -> FilterChip(situation == s, { situation = s; save() }, { Text(s.label, fontSize = 13.sp) }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TracePosition.entries.forEach { p -> FilterChip(position == p, { position = p; save() }, { Text(p.label, fontSize = 13.sp) }) }
        }
        if (situation == null || position == null) Text("상황과 휴대 위치를 모두 골라야 계산에 들어가요.", fontSize = 13.sp, color = Muted)
    }
}
