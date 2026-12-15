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
import java.io.File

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
    HorizontalDivider(color = Line)
    PressureTestSection(onMessage)
}

@Composable private fun TraceRow(entry: TraceStore.Entry, onLabel: (TraceSituation, TracePosition) -> Unit) {
    var situation by remember(entry.name, entry.situation) { mutableStateOf(entry.situation) }
    var position by remember(entry.name, entry.position) { mutableStateOf(entry.position) }
    fun save() { val s = situation; val p = position; if (s != null && p != null && (s != entry.situation || p != entry.position)) onLabel(s, p) }
    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val time = TraceStore.clock(entry.savedAt)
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

/**
 * 기압 높이 시험(docs/시험-기압-높이.md). 감시를 켠 동안 10초마다 기압을 이 폰에 남기고, 지금 몇 층에 있는지를 사람이 바꿔 둔다.
 * 내보낼 때 서버에서 기상청 현지기압을 받아 붙인다. 팀원이 만든 시험 기록이다. 현장 성능이 아니다.
 */
@Composable private fun PressureTestSection(onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var role by remember { mutableStateOf(PressureLog.role(context)) }
    var label by remember { mutableStateOf(PressureLog.label(context)) }
    var floorHeight by remember { mutableStateOf(label.floorHeightM?.let { String.format(java.util.Locale.ROOT, "%.2f", it) }.orEmpty()) }
    var version by remember { mutableIntStateOf(0) }
    var exporting by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    // 감시가 10초마다 줄을 더하므로 시트가 열린 동안 같은 주기로 다시 읽는다.
    val rows by produceState(emptyList<PressureLog.Row>(), version, role) {
        while (true) { value = withContext(Dispatchers.IO) { PressureLog.rows(context) }; kotlinx.coroutines.delay(PressureLog.INTERVAL_MS) }
    }
    val hasBarometer = remember { Barometer.available(context) }
    fun saveLabel(next: PressureLog.Label) { label = next; PressureLog.setLabel(context, next) }

    Text("기압 높이 시험", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
    Text(if (hasBarometer) "감시를 켠 동안 10초마다 기압을 이 폰에만 남겨요. 출근 때 읽은 값도 남아요. 내보낼 때 기상청 기압을 붙여요."
        else "이 폰에는 기압계가 없어요. 기록할 수 없어요.", fontSize = 14.sp, lineHeight = 21.sp, color = Muted)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(role == null, { role = null; PressureLog.setRole(context, null) }, { Text("끔", fontSize = 13.sp) })
        PressureLog.Role.entries.forEach { r ->
            FilterChip(role == r, { role = r; PressureLog.setRole(context, r) }, { Text(r.label, fontSize = 13.sp) }, enabled = hasBarometer)
        }
    }
    if (role != null) {
        Text("지금 위치(정답): ${label.text}${label.heightM?.let { " · 1층 바닥에서 %.1fm".format(java.util.Locale.ROOT, it) }.orEmpty()}", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(false, { saveLabel(label.down()) }, { Text("한 층 아래", fontSize = 13.sp) })
            FilterChip(false, { saveLabel(label.up()) }, { Text("한 층 위", fontSize = 13.sp) })
            FilterChip(label.moving, { saveLabel(label.toggleMoving()) }, { Text("이동 중", fontSize = 13.sp) })
        }
        SLField("층 높이(m, 이 건물에서 잰 값)", floorHeight, { v ->
            floorHeight = v
            saveLabel(label.copy(floorHeightM = v.toDoubleOrNull()?.takeIf { it in 2.0..10.0 }))
        }, placeholder = "예: 3.6", keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)
        Text("층을 옮길 때는 \"이동 중\"을 누르고, 도착하면 \"한 층 위·아래\"로 층을 맞추세요. 같은 층으로 돌아왔으면 \"이동 중\"을 다시 누르세요. 계단에서 잰 줄은 분석에서 빼요.", fontSize = 13.sp, lineHeight = 20.sp, color = Muted)
    }
    Text("기록 ${rows.size}줄", fontSize = 14.sp, color = Muted)
    SLButton(if (exporting) "기상청 기압을 받는 중…" else "기압 시험 CSV 내보내기", {
        exporting = true
        scope.launch {
            runCatching {
                var kmaMissing = false
                val file = withContext(Dispatchers.IO) {
                    val all = PressureLog.rows(context)
                    val repo = Repository(context)
                    var station: PressureLog.Station? = null
                    val readings = mutableListOf<PressureLog.Kma>()
                    // 기상청 값을 받지 못해도 폰 기록은 내보낸다(기상청 칸만 빈다). 구간마다 따로 받아 한 구간 실패가 전체를 비우지 않게 한다.
                    PressureLog.chunks(all.minOf { it.at } - 5 * 60_000, all.maxOf { it.at } + 5 * 60_000).forEach { (from, to) ->
                        runCatching {
                            val (s, r) = PressureLog.parseSeries(repo.get("/sites/${repo.siteId}/weather/pressure?from=${java.time.Instant.ofEpochMilli(from)}&to=${java.time.Instant.ofEpochMilli(to)}"))
                            station = station ?: s; readings += r
                        }.onFailure { kmaMissing = true; android.util.Log.w("PressureLog", "기상청 기압 조회 실패: ${it.javaClass.simpleName} ${it.message}") }
                    }
                    if (station == null) kmaMissing = true
                    File(File(context.cacheDir, "exports").apply { mkdirs() }, "safeloop-pressure.csv").apply { writeText(PressureLog.merge(all, station, readings)) }
                }
                // 기상청 칸이 빈 파일은 B 방식을 계산할 수 없다. 모르고 넘기지 않게 알린다.
                if (kmaMissing) onMessage("기상청 기압을 다 받지 못해 일부 칸이 비어 있어요. 서버 연결을 확인하고 다시 내보내세요.")
                val uri = FileProvider.getUriForFile(context, "com.safeloop.app.files", file)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "기압 시험 기록 내보내기"))
            }.onFailure { onMessage("기압 기록을 내보내지 못했어요.") }
            exporting = false
        }
    }, enabled = rows.isNotEmpty() && !exporting, secondary = true)
    SLButton(if (confirmClear) "한 번 더 누르면 기압 기록을 지워요" else "기압 기록 지우기", {
        if (!confirmClear) confirmClear = true
        else scope.launch { withContext(Dispatchers.IO) { PressureLog.clear(context) }; confirmClear = false; version++ }
    }, enabled = rows.isNotEmpty(), secondary = !confirmClear, color = Danger)
}
