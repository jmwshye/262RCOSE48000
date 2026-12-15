package com.safeloop.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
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
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.delay
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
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
    weatherDriftHpa: Double? = null,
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
    val compass by rememberHeading(here)
    // 걷는 중이면 GPS 진행 방향을 섞는다. 2초 넘게 지난 위치의 진행 방향은 쓰지 않는다.
    val fresh = here?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 3_000_000_000L }
    val heading = Direction.fuseCourse(compass, fresh?.takeIf { it.hasBearing() }?.bearing, fresh?.takeIf { it.hasSpeed() }?.speed,
        fresh?.takeIf { it.hasAccuracy() }?.accuracy)
    val pressure by rememberPressure()
    val ble by rememberBleRange(call.id)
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
            mine = EnRouteHeight.mine(checkIn, pressure, now, weatherDriftHpa),
            pairDiff = EnRouteHeight.direct(call.targetHeight?.pair, checkIn, pressure, now),
            climbM = EnRouteHeight.climb(acceptHpa?.let { FloorEstimate.Baseline(it, 0L) }, pressure),
            virtual = false, ble = ble,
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
    // 체험: 건물에 들어온 뒤(32초~)에는 가상 블루투스 신호를 넣는다. 실제 신호는 내보내지도 읽지도 않는다.
    val ble = if (t < 32_000L) null else {
        val fr = Direction.frameFor(listOf(EnRouteDemo.target.lat to EnRouteDemo.target.lng))
        val d = kotlin.math.hypot(PlanGeo.local(fr, f.pos).dist(PlanGeo.local(fr, EnRouteDemo.target)), 9.0 - f.climbM).coerceAtLeast(1.0)
        BleRange.Estimate(BleRange.RSSI_AT_1M - 10 * BleRange.PATH_LOSS * kotlin.math.log10(d), if (t < 55_000L) BleRange.Trend.CLOSER else BleRange.Trend.STEADY)
    }
    EnRouteBody(
        EnRouteModel(
            callId = call.id, subjectName = call.subjectName, plan = EnRouteDemo.plan, target = EnRouteDemo.target,
            targetAccuracyM = EnRouteDemo.TARGET_ACCURACY_M, me = f.pos, myAccuracyM = f.accuracyM, fixAt = f.at, heading = f.headingDeg,
            zoneText = "101동", targetHeight = EnRouteDemo.targetHeight,
            heightLine = EnRouteDemo.targetHeight.height?.let { FloorEstimate.heightDiffLabel(it) }?.let { "출근한 곳보다 $it" },
            mine = FloorEstimate.Height(f.climbM, 0.8), climbM = f.climbM, virtual = true, waiting = null, ble = ble,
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
    /** 두 폰 기압을 직접 견준 높이 차이(기상청 없이). 없으면 null */
    val pairDiff: FloorEstimate.Height? = null,
    val climbM: Double?,
    val virtual: Boolean,
    val waiting: String?,
    /** 동료 폰의 블루투스 신호로 본 거리 범위. 신호가 없으면 null */
    val ble: BleRange.Estimate? = null,
)

@Composable
private fun EnRouteBody(m: EnRouteModel, sound: (@Composable (Float, Float) -> Unit)?, extra: @Composable () -> Unit = {}) {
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
        gateOpen = gate.step(zoneShape?.let { shape -> me?.let { PlanGeo.signedDistM(shape, it) } }, m.myAccuracyM, m.climbM)
    }
    val targetPt = PlanGeo.local(f, m.target)
    val mePt = me
    val meters = mePt?.dist(targetPt)?.toFloat()
    val accuracy = Direction.combinedAccuracy(m.myAccuracyM?.toFloat(), if (m.virtual) 0f else m.targetAccuracyM?.toFloat())
    val distanceOk = meters != null && Direction.distanceReliable(meters, accuracy)
    val directionOk = meters != null && Direction.directionReliable(meters, accuracy)
    val bearing = if (mePt != null) ((Math.toDegrees(kotlin.math.atan2(targetPt.e - mePt.e, targetPt.n - mePt.n)) + 360) % 360).toFloat() else null
    val rel = if (directionOk && bearing != null) m.heading?.let { Direction.relative(bearing, it) } else null

    // 두 판이 첫 화면에 함께 보이게 높이를 화면에 맞춘다(12/12 사용자 피드백).
    // 뺄 것: 상태 바·띠·머리 한 줄·아래 고정 줄·내비게이션 바와 여백(약 220dp). 큰 글씨면 판 머리 글줄이 커지므로 그만큼 더 뺀다.
    val screenH = LocalConfiguration.current.screenHeightDp
    val fontScale = LocalDensity.current.fontScale
    val avail = (screenH - 220).coerceAtLeast(360)
    // 블루투스 신호가 가까이 잡히면 같은 건물 안으로 보고 단면을 펼친다. 건물 안에서는 GPS보다 이 신호가 거리를 더 잘 알려 준다.
    val bleText = m.ble?.let { BleRange.rangeText(it) }
    // GPS 보완(12/13): 두 폰 GPS 오차의 합보다 블루투스 범위가 좁으면 거리는 블루투스로, GPS로 낸 방향은 숨긴다(실내에서 틀리기 쉬움).
    val gpsErr = m.myAccuracyM?.let { it + (m.targetAccuracyM ?: 0.0) }
    val bleLeads = BleRange.preferOverGps(m.ble, gpsErr)
    val showDirection = directionOk && !bleLeads
    val open = gateOpen || bleText != null
    val panelText = (if (open) 78f else 58f) * fontScale
    val mapTarget = when {
        targetZone == null -> (avail - 8f)
        open -> (avail - panelText - 40f) * .5f
        else -> avail - panelText - 40f
    }.coerceIn(220f, 560f)
    val sectionH = (avail - panelText - 40f - mapTarget).coerceIn(140f, 360f)
    val mapH by animateDpAsState(mapTarget.dp, tween(if (reduceMotion()) 0 else Motion.SHEET), label = "mapH")

    val distanceLabel = when {
        bleText != null && (bleLeads || !distanceOk) -> bleText
        m.waiting != null -> null
        distanceOk -> Direction.distanceText(meters!!)
        else -> null
    }
    val directionLabel = when {
        m.waiting != null || meters == null -> null
        !showDirection -> null
        rel != null -> Direction.turnText(rel)
        else -> "나침반 없음 · 위쪽이 북쪽"
    }
    TopView(
        f, plan, targetZone?.id, targetPt, m.targetAccuracyM, mePt, m.myAccuracyM, if (showDirection) m.heading else null, trail, showDirection,
        height = mapH, distance = distanceLabel,
        notice = if (BleRange.nearArrival(m.ble)) "아주 가까워요. 도착했으면 아래 '도착했어요'를 눌러 주세요" else if (bleText != null) null else m.waiting ?: if (!distanceOk && meters != null) "오차가 커서 거리·방향을 숨겼어요" else null,
        direction = directionLabel, ahead = rel != null && Direction.ahead(rel), virtual = m.virtual, ble = m.ble,
    )
    if (targetZone != null) SidePanel(targetZone, open, m, sectionH.dp)
    if (distanceOk && sound != null) sound(meters!!, checkNotNull(accuracy))
    extra()
    NoteText("위쪽이 북쪽이에요. 파란 화살표가 나, 빨간 점이 ${m.subjectName} 님 폰이 감지된 자리예요. 위치 오차가 있어요. 실제 길과 장애물을 보고 안전하게 가 주세요.")
}

/** 위에서 본 부지. 위쪽이 북쪽으로 고정이다. 동료 폰이 감지된 동은 빨간 테두리로 칠한다. */
@Composable
private fun TopView(
    f: Direction.Frame, plan: SitePlan?, targetZoneId: String?, target: Pt, targetAccuracy: Double?,
    me: Pt?, myAccuracy: Double?, heading: Float?, trail: Trail, showLine: Boolean,
    height: Dp, distance: String?, notice: String?, direction: String?, ahead: Boolean, virtual: Boolean, ble: BleRange.Estimate? = null,
) {
    val reduce = reduceMotion()
    val pulse by rememberPulse(reduce)
    val near = remember { booleanArrayOf(false) }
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
        val halfH = with(density) { (height / 2 - 18.dp).toPx() }
        val basePx = if (plan != null && content.isNotEmpty()) minOf(halfW / content.maxOf { kotlin.math.abs(it.e) }.coerceAtLeast(15.0).toFloat(), halfH / content.maxOf { kotlin.math.abs(it.n) }.coerceAtLeast(15.0).toFloat())
            else if (span > 0f) minOf(halfW, halfH) / span else 1f
        // 가까이 가면(40m 안) 나와 동료 폰이 판에 꽉 차게 당겨 보인다. 55m 넘게 멀어지면 부지 전체로 돌아간다.
        val gap = me?.dist(target)
        if (gap != null) { if (!near[0] && gap < 40.0) near[0] = true else if (near[0] && gap > 55.0) near[0] = false }
        val zoomed = near[0] && me != null && gap != null
        val zoomSpec = tween<Float>(if (reduce) 0 else Motion.SHEET)
        val px by animateFloatAsState(if (zoomed) maxOf(basePx, minOf(halfW, halfH) / (gap!! / 2 + 14.0).coerceAtLeast(28.0).toFloat()) else basePx, zoomSpec, label = "zoom")
        val focusE by animateFloatAsState(if (zoomed) ((me!!.e + target.e) / 2).toFloat() else 0f, zoomSpec, label = "focusE")
        val focusN by animateFloatAsState(if (zoomed) ((me!!.n + target.n) / 2).toFloat() else 0f, zoomSpec, label = "focusN")
        val step = Direction.gridStepM(with(density) { 48.dp.toPx() } / px)
        // 부지가 가로로 길면 판도 그만큼만 높인다. 남는 높이를 빈 땅으로 채우지 않는다. 위아래 50dp씩은 판 위 글(거리·방향·축척)이 부지를 가리지 않게 비운다.
        val boardH = if (plan != null && content.isNotEmpty()) minOf(height, with(density) { (2 * content.maxOf { kotlin.math.abs(it.n) }.coerceAtLeast(15.0).toFloat() * basePx).toDp() + 100.dp }) else height
        Column {
            Box(
                Modifier.fillMaxWidth().height(boardH).clip(SignShape).background(MapGround, SignShape).border(1.dp, Line, SignShape)
                    .semantics { contentDescription = "위에서 본 부지 그림. 파란 화살표가 나, 빨간 점이 동료 폰이 감지된 자리" },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    if (span <= 0f) return@Canvas
                    fun at(p: Pt) = Offset(center.x + (p.e.toFloat() - focusE) * px, center.y - (p.n.toFloat() - focusN) * px)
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
                        // 건물이 땅에서 솟은 것처럼 보이게 오른쪽 아래로 옅은 그림자를 둔다.
                        translate(3.dp.toPx(), 3.dp.toPx()) { drawPath(p, Line) }
                        drawPath(p, if (hit) DangerSoft else Color.White)
                        drawPath(p, if (hit) Danger else Line, style = Stroke((if (hit) 2.5 else 1.0).dp.toPx()))
                        val label = measurer.measure(z.name, TextStyle(fontSize = 12.sp, fontWeight = if (hit) FontWeight.Bold else FontWeight.Normal, color = if (hit) Danger else Muted))
                        // 이름은 동 위쪽 테두리 바로 위에 둔다. 가운데 두면 안에 찍힌 점이 가린다.
                        val top = at(Pt(c.e, pts.maxOf { it.n }))
                        drawText(label, topLeft = Offset(top.x - label.size.width / 2f, top.y - label.size.height - 2.dp.toPx()))
                    }
                    if (trail.points.size >= 2) {
                        val t = Path().apply { trail.points.forEachIndexed { i, p -> val o = at(p); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
                        drawPath(t, Me.copy(alpha = .35f), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                    val tgt = at(target)
                    targetAccuracy?.let { drawCircle(Danger.copy(alpha = .10f), (it.toFloat() * px).coerceIn(14.dp.toPx(), size.minDimension / 2), tgt) }
                    drawCircle(Danger.copy(alpha = .35f * (1f - pulse)), (10 + 16 * pulse).dp.toPx(), tgt)
                    drawCircle(Color.White, 11.dp.toPx(), tgt)
                    drawCircle(Danger, 8.dp.toPx(), tgt)
                    if (me == null) return@Canvas
                    val mine = Offset(center.x + (east - focusE) * px, center.y - (north - focusN) * px)
                    myAccuracy?.let { drawCircle(Me.copy(alpha = .10f), (it.toFloat() * px).coerceIn(14.dp.toPx(), size.minDimension / 2), mine) }
                    if (ble != null && !ble.weak) {
                        // 블루투스 거리 띠: 동료 폰은 나에게서 이 띠만큼 떨어진 어딘가에 있다(방향은 모른다).
                        val r0 = ble.fromM.toFloat() * px; val r1 = (ble.toM.toFloat() * px).coerceAtLeast(r0 + 6.dp.toPx())
                        drawCircle(Sky.copy(alpha = .22f), (r0 + r1) / 2, mine, style = Stroke(r1 - r0))
                        drawCircle(Sky, r1, mine, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
                    }
                    if (showLine) {
                        // 나에서 동료 폰까지의 곧은 선(실제 길이 아니다). 점선이 동료 쪽으로 흐른다.
                        drawLine(Color.White, mine, tgt, 7.dp.toPx(), cap = StrokeCap.Round)
                        drawLine(Me.copy(alpha = .6f), mine, tgt, 4.dp.toPx(), cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx(), 10.dp.toPx()), -pulse * 22.dp.toPx()))
                        drawCircle(Color.White, 11.dp.toPx(), tgt)
                        drawCircle(Danger, 8.dp.toPx(), tgt)
                    }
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
                            drawPath(arrow, Me)
                        }
                    } else {
                        drawCircle(Color.White, 10.dp.toPx(), mine)
                        drawCircle(Me, 7.dp.toPx(), mine)
                    }
                }
                // 판 위에 얹는 글(12/12): 거리·방향·오차 안내를 판 밖 줄로 두지 않고 판 안 모서리에 둔다. 판이 화면을 더 차지한다.
                Column(Modifier.align(Alignment.TopStart).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (distance != null) Text(distance, Modifier.background(Color.White.copy(alpha = .92f), TagShape).padding(horizontal = 8.dp, vertical = 2.dp), fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = Ink)
                        SLPill("시스템이 추정", amber = true, estimate = true, small = true)
                    }
                    if (virtual) SLPill("체험 · 가상", neutral = true, small = true)
                    if (notice != null) Text(notice, Modifier.background(PaleAmber.copy(alpha = .95f), TagShape).padding(horizontal = 8.dp, vertical = 3.dp), fontSize = 13.sp, lineHeight = 18.sp, color = WarnInk)
                }
                Column(Modifier.align(Alignment.BottomStart).padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (ble != null) Row(
                        Modifier.background(Color.White.copy(alpha = .92f), TagShape).padding(horizontal = 8.dp, vertical = 3.dp)
                            .semantics { contentDescription = "블루투스 신호 ${ble.bars}칸. ${BleRange.trendText(ble)}. 시스템 추정" },
                        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (i in 1..4) Box(Modifier.width(4.dp).height((4 + i * 3).dp).background(if (i <= ble.bars) Sky else Line))
                        Text(" 블루투스 · ${BleRange.trendText(ble)}", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
                    }
                    if (direction != null) Text(
                        direction,
                        Modifier.background(if (ahead) Me else Color.White.copy(alpha = .92f), TagShape).padding(horizontal = 8.dp, vertical = 3.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (ahead) Color.White else Ink,
                    )
                }
                Row(Modifier.align(Alignment.BottomEnd).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(with(density) { (step * px).toDp() }).height(2.dp).background(Muted))
                    Text(" ${Direction.lengthText(step)}", fontSize = 12.sp, color = Muted)
                }
                Text("N ↑", Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.White.copy(alpha = .9f), TagShape).padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Muted)
            }
        }
    }
}

private fun centroid(points: List<Pt>) = Pt(points.sumOf { it.e } / points.size, points.sumOf { it.n } / points.size)

/**
 * 옆에서 본 동(단면). 동료가 있는 동에 들어오면 펼친다. 들어오기 전에는 동료 폰 높이를 한 줄로만 보인다.
 * 높이는 m로 먼저 쓰고, 층 높이를 입력한 동에서만 괄호로 층을 붙인다.
 */
@Composable
private fun SidePanel(zone: PlanZone, open: Boolean, m: EnRouteModel, sectionHeight: Dp) {
    // 기상청 추정이 없으면 두 폰 직접 비교로 동료 폰 높이를 놓는다(내 높이 + 차이).
    val target = m.targetHeight?.height ?: m.pairDiff?.let { p -> m.mine?.let { FloorEstimate.Height(it.centerM + p.centerM, p.errorM) } }
    if (!open) {
        // 동에 들어가기 전: 두 줄. 단면은 들어가면 펼친다.
        SLCard {
            PanelHead("옆에서 본 ${zone.name}", "들어가면 펼쳐져요")
            Text(m.heightLine?.let { "동료 폰: $it" } ?: "동료 폰 높이는 아직 알 수 없어요", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
        }
        return
    }
    val mine = m.mine
    // 기상청 기준 차이와 두 폰 직접 차이를 함께 쓴다(12/13). 둘 다 있으면 오차가 작은 쪽에 무게를 둔다.
    val viaKma = m.targetHeight?.height?.let { t -> mine?.let { EnRouteHeight.diff(t, it) } }
    val diff = EnRouteHeight.fuse(listOfNotNull(viaKma, m.pairDiff))
    val instruction = diff?.let(EnRouteHeight::instruction)
    SLCard {
        PanelHead("옆에서 본 ${zone.name}", null)
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            when {
                instruction != null -> {
                    Text(instruction, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = Ink)
                    EnRouteHeight.floorNote(diff, zone)?.let { Text(it, fontSize = 15.sp, lineHeight = 20.sp, color = Ink) }
                }
                target != null -> Text(m.heightLine?.let { "동료 폰: $it" } ?: "동료 폰 높이를 확인하는 중이에요", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
                else -> Text("동료 폰 높이는 아직 몰라요", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
            }
            // 수락한 곳과 같은 높이(0m)는 알릴 것이 없어 숨긴다(12/14).
            val sub = listOfNotNull(m.climbM?.takeIf { kotlin.math.abs(it) >= 1.0 }?.let { EnRouteHeight.climbText(it) }, "내 높이는 알 수 없어요".takeIf { instruction == null && mine == null && target != null })
            if (sub.isNotEmpty()) Text(sub.joinToString(" · "), fontSize = 13.sp, color = Muted)
        }
        Section(zone, target, mine, sectionHeight, diff?.takeIf { instruction != null && instruction != "비슷한 높이예요" }?.let { "약 ${kotlin.math.abs(it.centerM).roundToInt()}m" })
    }
}

/** 판 머리 한 줄: 이름 왼쪽, 작은 `시스템이 추정` 표지와 보조 글 오른쪽. 줄 높이를 맞춰 삐뚤어지지 않게 한다(12/12). */
@Composable
private fun PanelHead(title: String, note: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = Ink, maxLines = 1)
        if (note != null) Text(note, fontSize = 13.sp, color = Muted, maxLines = 1)
        SLPill("추정", amber = true, estimate = true, small = true)
    }
}

/** 깜빡임 0→1(1.6초). 움직임 줄이기를 켰으면 0에 멈춘다. */
@Composable
private fun rememberPulse(reduce: Boolean): State<Float> =
    if (reduce) remember { mutableStateOf(0f) }
    else rememberInfiniteTransition(label = "pulse").animateFloat(0f, 1f, infiniteRepeatable(tween(1_600, easing = LinearEasing)), label = "pulse")

/**
 * 단면 그림. 0m는 1층 바닥(출근한 곳). 층 높이를 입력한 동만 층 선과 층 이름을 그린다.
 * 동료 폰 높이 범위에 걸친 층은 빨갛게, 내 높이 범위에 걸친 층은 파랗게 칠한다(범위라서 두 층이 칠해질 수 있다).
 * diffLabel이 있으면 나와 동료 폰 사이에 높이 차 화살표를 그린다.
 */
@Composable
private fun Section(zone: PlanZone, target: FloorEstimate.Height?, mine: FloorEstimate.Height?, height: Dp, diffLabel: String? = null) {
    val measurer = rememberTextMeasurer()
    val reduce = reduceMotion()
    val pulse by rememberPulse(reduce)
    val floorM = zone.floorHeightM
    val lift = FloorEstimate.BASELINE_PHONE_M
    val t = target?.let { FloorEstimate.Height(it.centerM + lift, it.errorM) }
    val meRaw = mine?.let { FloorEstimate.Height(it.centerM + lift, it.errorM) }
    // 내 높이는 값이 바뀌면 사이를 이어 움직인다(계단을 오르는 모습).
    val meCenter by animateFloatAsState((meRaw?.centerM ?: 0.0).toFloat(), tween(if (reduce) 0 else 1_000, easing = LinearEasing), label = "myHeight")
    val me = meRaw?.let { FloorEstimate.Height(meCenter.toDouble(), it.errorM) }
    val topBuilding = if (floorM != null && zone.floorsAbove != null) zone.floorsAbove * floorM else 0.0
    val bottomBuilding = if (floorM != null && zone.floorsBelow != null) -zone.floorsBelow * floorM else 0.0
    val top = listOfNotNull(topBuilding + 1.5, t?.toM?.plus(1.5), meRaw?.toM?.plus(1.5), 6.0).max()
    val bottom = listOfNotNull(bottomBuilding - 1.0, t?.fromM?.minus(1.0), meRaw?.fromM?.minus(1.0), -1.5).min()
    Box(
        Modifier.fillMaxWidth().height(height).clip(SignShape).background(MapGround, SignShape).border(1.dp, Line, SignShape)
            .semantics { contentDescription = "옆에서 본 ${zone.name} 단면. 빨간 점이 동료 폰 높이, 파란 점이 내 높이" },
    ) {
        Canvas(Modifier.fillMaxSize().padding(vertical = 8.dp)) {
            val h = size.height; val w = size.width; val u = 1.dp.toPx()
            fun y(m: Double) = (h * (top - m) / (top - bottom)).toFloat()
            val left = w * .22f; val right = w * .72f; val bw = right - left
            fun overlaps(x: FloorEstimate.Height?, f0: Double, f1: Double) = x != null && x.fromM < f1 && x.toM > f0
            // 땅
            drawRect(NeutralFill.copy(alpha = .55f), Offset(0f, y(0.0)), Size(w, h - y(0.0)))
            if (topBuilding > 0 || bottomBuilding < 0) drawRect(Color.White, Offset(left, y(topBuilding)), Size(bw, y(bottomBuilding) - y(topBuilding)))
            val label = { text: String, x: Float, yy: Float, color: Color, bold: Boolean ->
                val l = measurer.measure(text, TextStyle(fontSize = 11.sp, color = color, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
                drawText(l, topLeft = Offset(x, yy - l.size.height / 2f))
            }
            if (floorM != null) {
                val from = zone.floorsBelow?.let { -it } ?: 0
                val to = zone.floorsAbove ?: kotlin.math.ceil(top / floorM).toInt()
                for (i in from until to) {
                    val f0 = i * floorM; val f1 = f0 + floorM
                    val hitT = overlaps(t, f0, f1); val hitMe = overlaps(me, f0, f1)
                    val fill = when { hitT && hitMe -> null; hitT -> DangerSoft; hitMe -> MeSoft; else -> null }
                    if (fill != null) drawRect(fill, Offset(left, y(f1)), Size(bw, y(f0) - y(f1)))
                    if (hitT && hitMe) {
                        drawRect(MeSoft, Offset(left, y(f1)), Size(bw / 2, y(f0) - y(f1)))
                        drawRect(DangerSoft, Offset(left + bw / 2, y(f1)), Size(bw / 2, y(f0) - y(f1)))
                    }
                    drawLine(Line, Offset(left, y(f0)), Offset(right, y(f0)), u)
                    label(floorLabel(if (i >= 0) i + 1 else i), 4 * u, y((i + .5) * floorM), if (hitT) Danger else if (hitMe) Me else Muted, hitT || hitMe)
                }
                drawLine(Line, Offset(left, y(to * floorM)), Offset(right, y(to * floorM)), u)
            } else {
                // 층 높이를 모르면 미터 눈금만
                var mm = 0.0
                while (mm <= top) { label("${mm.toInt()}m", 4 * u, y(mm), Muted, false); drawLine(GridLine, Offset(left, y(mm)), Offset(right, y(mm)), 1f); mm += 5.0 }
            }
            drawLine(Ink, Offset(0f, y(0.0)), Offset(w, y(0.0)), 2 * u)
            if (topBuilding > 0) drawRect(Muted, Offset(left, y(topBuilding)), Size(bw, y(bottomBuilding) - y(topBuilding)), style = Stroke(1.5f * u))
            val xMe = left + bw * .28f; val xT = left + bw * .72f
            t?.let {
                // 세로 막대가 높이 범위, 점이 가운데 값
                drawLine(Danger.copy(alpha = .45f), Offset(xT, y(it.toM)), Offset(xT, y(it.fromM)), 4 * u, cap = StrokeCap.Round)
                val c = Offset(xT, y(it.centerM))
                drawCircle(Danger.copy(alpha = .35f * (1f - pulse)), (8 + 12 * pulse) * u, c)
                drawCircle(Color.White, 9 * u, c); drawCircle(Danger, 7 * u, c)
                label("동료 폰", right + 6 * u, y(it.centerM), Danger, true)
            }
            me?.let {
                drawLine(Me.copy(alpha = .45f), Offset(xMe, y(it.toM)), Offset(xMe, y(it.fromM)), 4 * u, cap = StrokeCap.Round)
                val c = Offset(xMe, y(it.centerM))
                drawCircle(Color.White, 9 * u, c); drawCircle(Me, 7 * u, c)
                label("나", right + 6 * u, y(it.centerM).let { yy -> if (t != null && kotlin.math.abs(yy - y(t.centerM)) < 14 * u) yy + 14 * u else yy }, Me, true)
            }
            // 높이 차 화살표: 내 높이에서 동료 폰 높이까지
            if (diffLabel != null && t != null && me != null) {
                val yT = y(t.centerM); val yM = y(me.centerM)
                if (kotlin.math.abs(yT - yM) > 26 * u) {
                    val x = left + bw * .5f; val dir = if (yT < yM) 1f else -1f
                    drawLine(Ink, Offset(x, yM), Offset(x, yT + dir * 6 * u), 2 * u)
                    drawLine(Ink, Offset(x - 8 * u, yM), Offset(x + 8 * u, yM), 2 * u)
                    drawPath(Path().apply { moveTo(x, yT); lineTo(x - 6 * u, yT + dir * 10 * u); lineTo(x + 6 * u, yT + dir * 10 * u); close() }, Ink)
                    val l = measurer.measure(diffLabel, TextStyle(fontSize = 13.sp, color = Ink, fontWeight = FontWeight.Bold))
                    val mid = Offset(x - l.size.width / 2f, (yT + yM) / 2 - l.size.height / 2f)
                    drawRect(Color.White, Offset(mid.x - 4 * u, mid.y - 1 * u), Size(l.size.width + 8 * u, l.size.height + 2 * u))
                    drawText(l, topLeft = mid)
                }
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

/**
 * 폰이 가리키는 방향(진북 0°). 세워 들면 카메라 쪽 방향으로 바꿔 읽는다.
 * 내 위치를 알면 자북을 진북으로 고친다(지도는 진북 기준). 나침반이 없으면 null
 */
@Composable
private fun rememberHeading(here: Location?): State<Float?> {
    val context = LocalContext.current
    val heading = remember { mutableStateOf<Float?>(null) }
    // 편각은 수 km 안에서 거의 같아 첫 위치로 한 번만 구한다.
    val declination = remember(here != null) {
        here?.let { GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination } ?: 0f
    }
    val currentDeclination by rememberUpdatedState(declination)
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
                val next = Direction.trueHeading(Math.toDegrees(orientation[0].toDouble()).toFloat(), currentDeclination)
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
