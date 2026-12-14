package com.safeloop.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val FLOOR_CHOICES = listOf(-1, 1, 2, 3, 4, 5)
private val COMPASS = listOf("북", "북동", "동", "남동", "남", "남서", "서", "북서")
fun compassLabel(heading: Float) = COMPASS[headingSector(heading)]

/** 7-1 현장 탭. 사진과 센서 값은 이 폰에 두고, 지점 배치와 위치 추정만 보여 준다. */
@Composable
fun SitePage(store: SiteScanStore?, actions: WorkerActions, preview: Boolean, defaultZone: String) {
    SecureWhileVisible()
    // 나침반 값은 1초에 여러 번 바뀐다. 여기서 읽지 않고 방향 칸과 버튼을 누를 때만 읽어 탭 전체가 다시 그려지지 않게 한다.
    val poseState = rememberSitePose()
    val pose = { poseState.value }
    var floor by rememberSaveable { mutableIntStateOf(store?.lastFloor ?: 1) }
    var zone by rememberSaveable { mutableStateOf(store?.lastZone?.ifBlank { null } ?: defaultZone.substringAfter("·").trim().ifBlank { defaultZone }) }
    if (store != null) {
        LaunchedEffect(Unit) { store.refreshLocation() }
        LaunchedEffect(store) {
            snapshotFlow { pose().pressure?.let { (it * 20).roundToInt() } to store.shots.size }.collect { store.updateGuess(pose().pressure) }
        }
        OnCameraResult(actions, "site_scan", store.pendingId.orEmpty()) { result -> result.path?.let { store.addShot(result.subject, it) } }
    }
    SiteContent(store?.model ?: SiteModel(emptyList()), store?.guess, pose, floor, zone, { floor = it }, { zone = it }, preview,
        onCapture = { if (store != null) actions.capture("site_scan", store.beginShot(floor, zone, pose())) },
        onDelete = { id -> store?.remove(id) })
}

@Composable
fun SiteContent(model: SiteModel, guess: LocationGuess?, pose: () -> SitePose, floor: Int, zone: String, onFloor: (Int) -> Unit, onZone: (String) -> Unit,
                preview: Boolean, onCapture: () -> Unit, onDelete: (String) -> Unit) {
    ScreenTitle("현장 지도")
    NoteText("여러 각도에서 찍을수록 현장 모형이 또렷해져요. 사람이 아니라 구조물과 통로를 찍어요.")
    SLCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("현장 모형 완성도", Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Muted)
            SLPill("시스템이 추정", amber = true, estimate = true)
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${model.detail}", fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, color = if (model.detail >= 60) Ok else Brand)
            Text("%", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Muted, modifier = Modifier.padding(bottom = 5.dp))
        }
        Box(Modifier.fillMaxWidth().height(10.dp).background(NeutralFill, TagShape)) {
            Box(Modifier.fillMaxWidth((model.detail / 100f).coerceIn(0.02f, 1f)).fillMaxHeight().background(if (model.detail >= 60) Ok else Brand, TagShape))
        }
        Text("사진 ${model.shots.size}장 · 구역 ${model.zones.size}곳 · ${model.floors.size}개 층", fontSize = 14.sp, color = Muted)
        SiteView(model, guess)
        Text("손가락으로 돌려 볼 수 있어요. 점은 촬영 지점, 짧은 선은 찍은 방향이에요. 배치는 추정이라 실제 거리와 달라요.", fontSize = 13.sp, lineHeight = 20.sp, color = Muted)
    }
    SLCard /* 12/14: 파랑은 "해야 할 일"이라 정보 카드는 흰 판(2.2) */ {
        Text("지금 위치 추정", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Muted)
        val g = guess
        if (g != null && (g.floor != null || g.zone != null)) {
            Text(listOfNotNull(g.floor?.let(::floorLabel), g.zone).joinToString(" "), fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Ink)
            Row { SLPill("믿을 만함 · ${g.confidence}", amber = g.confidence == "낮음", estimate = true, brand = g.confidence != "낮음") }
            Text(g.basis, fontSize = 13.sp, lineHeight = 20.sp, color = Muted)
        } else Text(guess?.basis ?: "센서를 읽고 있어요", fontSize = 16.sp, color = Ink)
        Text("확인 요청이 가면 이 추정 위치가 동료에게 함께 보여요. 사진이 쌓일수록 더 맞아요.", fontSize = 13.sp, lineHeight = 20.sp, color = Muted)
    }
    SectionHeading("현장 사진 찍기")
    Text("층", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Muted)
    PickRow(FLOOR_CHOICES.map(::floorLabel), FLOOR_CHOICES.indexOf(floor).coerceAtLeast(0)) { onFloor(FLOOR_CHOICES[it]) }
    Text("구역", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Muted)
    val known = (model.zones + zone).filter { it.isNotBlank() }.distinct()
    var custom by rememberSaveable { mutableStateOf(false) }
    PickRow(known + "직접 입력", if (custom) known.size else known.indexOf(zone).coerceAtLeast(0)) { if (it == known.size) custom = true else { custom = false; onZone(known[it]) } }
    if (custom) SLField("구역 이름", zone, onZone, "예: 동측 계단")
    PoseCard(pose)
    SLButton("현장 사진 찍기", onCapture, enabled = zone.isNotBlank(), icon = "camera")
    NoteText("한 자리에서 네 방향으로 한 장씩 찍고, 다음 자리로 옮겨요. 얼굴은 자동으로 가려요.")
    if (model.shots.isNotEmpty()) {
        SectionHeading("최근 사진")
        FlatBox {
            model.shots.takeLast(6).reversed().forEachIndexed { i, shot ->
                if (i > 0) HorizontalDivider(color = Line)
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SiteThumb(shot.path)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${floorLabel(shot.floor)} ${shot.zone}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                        Text(listOfNotNull(shot.heading?.let(::compassLabel), clockText(shot.time), if (shot.latitude != null) "GPS" else null).joinToString(" · "), fontSize = 13.sp, color = Muted)
                    }
                    TextButton({ onDelete(shot.id) }) { Text("지우기", fontSize = 14.sp, color = Muted) }
                }
            }
        }
    }
    SLCard {
        Text("이 폰에만 저장돼요", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text("· 현장 사진과 센서 값은 이 폰 밖으로 보내지 않아요. 관리자가 현장별로 켜고 내가 동의한 뒤에만 보내요\n· 얼굴은 찍는 즉시 가리고, 가리지 않은 원본은 남기지 않아요\n· ${SITE_SHOT_KEEP_DAYS}일이 지난 사진과 다른 계정·현장의 사진은 자동으로 지워요\n· 입체 모형을 만드는 외부 서비스에 보낼 때는 무엇을 보내는지 먼저 보여 드려요", fontSize = 14.sp, lineHeight = 22.sp, color = Ink)
        if (preview) NoteText("체험 기록을 초기화하면 체험 모드의 사진도 함께 지워져요. 위에서 한 장씩 지울 수도 있어요.")
    }
}

/** 지금 방향과 기압. 센서 값이 바뀌면 이 칸만 다시 그린다. */
@Composable
private fun PoseCard(pose: () -> SitePose) {
    val p = pose()
    FlatCard(listOf("지금 방향" to (p.heading?.let { "${compassLabel(it)} ${it.roundToInt()}°" } ?: "읽는 중"), "기압" to (p.pressure?.let { "%.1f hPa".format(java.util.Locale.ROOT, it) } ?: "센서 없음")))
}

/** 현장 탭이 보이는 동안 화면 캡처·녹화와 최근 앱 미리보기를 막는다. 현장 사진이 모이면 도면이 되기 때문이다. */
@Composable
private fun SecureWhileVisible() {
    val context = androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(context) {
        val window = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

@Composable
private fun SiteThumb(path: String) {
    val photo = rememberPhoto(path, 8)
    Box(Modifier.size(52.dp).clip(SignShape).background(NeutralFill), contentAlignment = Alignment.Center) {
        when (photo) { is androidx.compose.ui.graphics.ImageBitmap -> Image(photo, "현장 사진", Modifier.fillMaxSize(), contentScale = ContentScale.Crop); PhotoLoading -> Unit; else -> SLIcon("camera", Modifier.size(20.dp), Muted) }
    }
}

/** 층을 판으로, 촬영 지점을 점으로 그린 3D 보기. 끌어서 돌린다. */
@Composable
fun SiteView(model: SiteModel, guess: LocationGuess?, modifier: Modifier = Modifier) {
    var yaw by rememberSaveable { mutableFloatStateOf(35f) }
    val floors = model.floors.ifEmpty { listOf(1) }
    val base = floors.first()
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    // 끌어서 돌릴 때는 그리기만 다시 한다. 글자 배치와 판 크기는 모형이 바뀔 때만 계산한다.
    val labels = remember(floors, measurer) { floors.associateWith { measurer.measure(floorLabel(it), androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = Muted, fontWeight = FontWeight.SemiBold)) } }
    val hint = remember(measurer) { measurer.measure("사진을 찍으면 이 판 위에 지점이 쌓여요", androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = Muted)) }
    val half = remember(model) { (model.stations.maxOfOrNull { maxOf(kotlin.math.abs(it.x), kotlin.math.abs(it.y)) } ?: 0.0).coerceAtLeast(6.0) + 4 }
    val stationsByFloor = remember(model) { model.stations.groupBy { it.shot.floor } }
    Canvas(modifier.fillMaxWidth().height(230.dp).background(Color(0xFFF7F7F4), SignShape)
        .pointerInput(Unit) { detectDragGestures { change, drag -> change.consume(); yaw = (yaw + drag.x / 4f) % 360f }}) {
        // 판 크기(half): 그 층 지점들이 들어가는 정사각형. 최소 10m
        val corners = floors.flatMap { f -> val z = (f - base) * FLOOR_METERS; listOf(-half to -half, half to -half, half to half, -half to half).map { (x, y) -> projectPoint(x, y, z, yaw.toDouble()) } }
        val minX = corners.minOf { it.first }; val maxX = corners.maxOf { it.first }
        val minY = corners.minOf { it.second }; val maxY = corners.maxOf { it.second }
        val pad = 22.dp.toPx()
        val scale = minOf((size.width - 2 * pad) / (maxX - minX).coerceAtLeast(1.0), (size.height - 2 * pad) / (maxY - minY).coerceAtLeast(1.0)).toFloat()
        fun at(x: Double, y: Double, z: Double): Offset { val (px, py) = projectPoint(x, y, z, yaw.toDouble()); return Offset(((px - minX) * scale + pad).toFloat(), (size.height - ((py - minY) * scale + pad)).toFloat()) }
        floors.forEach { f ->
            val z = (f - base) * FLOOR_METERS
            val plate = listOf(-half to -half, half to -half, half to half, -half to half).map { (x, y) -> at(x, y, z) }
            val path = Path().apply { moveTo(plate[0].x, plate[0].y); plate.drop(1).forEach { lineTo(it.x, it.y) }; close() }
            val mine = guess?.floor == f
            drawPath(path, if (mine) BrandSoft else Color.White.copy(alpha = .85f))
            drawPath(path, if (mine) Brand else Color(0xFFC9CBC4), style = Stroke(width = (if (mine) 2 else 1).dp.toPx()))
            val label = labels.getValue(f)
            val corner = plate[3]
            drawText(label, topLeft = Offset(corner.x - label.size.width - 4.dp.toPx(), corner.y - label.size.height / 2))
            stationsByFloor[f].orEmpty().forEach { station ->
                val center = at(station.x, station.y, z)
                station.shot.heading?.let { h -> val rad = Math.toRadians(h.toDouble()); val tip = at(station.x + 2.6 * sin(rad), station.y + 2.6 * cos(rad), z); drawLine(Muted, center, tip, 1.5.dp.toPx()) }
                val highlighted = mine && guess?.zone == station.shot.zone
                drawCircle(Color.White, 5.5.dp.toPx(), center)
                drawCircle(if (highlighted) Ok else Brand, 4.dp.toPx(), center)
            }
        }
        if (model.shots.isEmpty()) {
            drawText(hint, topLeft = Offset((size.width - hint.size.width) / 2, size.height * .42f))
        }
    }
}
