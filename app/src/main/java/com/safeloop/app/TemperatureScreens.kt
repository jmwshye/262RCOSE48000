package com.safeloop.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

private fun degreesText(value: Double) = "%.1f°C".format(Locale.ROOT, value)

/** 온도 막대. 빨강은 긴급에만 쓰므로 파랑에서 초록으로만 바뀐다. */
@Composable private fun TemperatureBar(degrees: Double) {
    Box(Modifier.fillMaxWidth().height(12.dp).background(NeutralFill, TagShape)) {
        Box(Modifier.fillMaxWidth(temperatureFill(degrees)).fillMaxHeight().background(if (degrees >= TemperatureLevel.STEADY.from) Ok else Brand, TagShape))
    }
}

/** 6-1 내 정보 프로필 카드 안의 요약 */
@Composable fun TemperatureSummary(t: SafetyTemperature, onOpen: () -> Unit) {
    HorizontalDivider(color = Line)
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("나의 안전 온도", Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Muted)
            Text(degreesText(t.degrees), fontSize = 21.sp, fontWeight = FontWeight.Bold, color = if (t.degrees >= TemperatureLevel.STEADY.from) Ok else Brand)
            SLIcon("chevron", Modifier.size(18.dp), Muted)
        }
        TemperatureBar(t.degrees)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SLPill(temperatureLevel(t.degrees).title, fact = true)
            Text(if (t.monthGain > 0) "이번 달 +${degreesText(t.monthGain)}" else "기록을 남기면 올라가요", Modifier.weight(1f), fontSize = 14.sp, color = Muted)
        }
    }
}

/** 나의 안전 온도 상세. 순위나 다른 사람과의 비교는 보여 주지 않는다. */
@Composable fun TemperatureSheet(t: SafetyTemperature, preview: Boolean, today: LocalDate = LocalDate.now(koreaZone)) {
    ScreenHead("나의 안전 온도", "꾸준히 기록하고 동료를 챙길수록 올라가요.")
    SLCard /* 12/14: 파랑은 "해야 할 일"이라 정보 카드는 흰 판(2.2) */ {
        SLPill(temperatureLevel(t.degrees).title, fact = true)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(degreesText(t.degrees), fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold, color = if (t.degrees >= TemperatureLevel.STEADY.from) Ok else Brand)
            if (t.todayGain > 0) SLPill("오늘 +${degreesText(t.todayGain)}", brand = true)
        }
        TemperatureBar(t.degrees)
        Text("처음엔 모두 ${degreesText(START_DEGREES)}에서 시작해요. 이번 달 +${degreesText(t.monthGain)}", fontSize = 14.sp, lineHeight = 22.sp, color = Ink)
        nextTemperatureLevel(t.degrees)?.let { Text("'${it.title}'까지 +${degreesText(it.from - t.degrees)}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Brand) }
    }
    SLCard {
        Text("동료를 챙긴 기록", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
        Row(verticalAlignment = Alignment.Bottom) { Text("${t.peerCare}", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Ok); Text(" 회 · 이번 달", fontSize = 14.sp, color = Muted, modifier = Modifier.padding(bottom = 5.dp)) }
        Text("서로 확인 ${t.monthCounts[TemperatureStep.PEER] ?: 0}회 · 동료 돕기 ${t.monthCounts[TemperatureStep.HELP] ?: 0}회. 동료를 챙긴 기록이 온도를 가장 많이 올려요.", fontSize = 14.sp, lineHeight = 22.sp, color = Muted)
    }
    SectionHeading("${YearMonth.from(today).monthValue}월 기록한 날")
    SLCard { MonthDots(t.activeDays, today) }
    SectionHeading("이번 달 남긴 기록")
    FlatCard(TemperatureStep.entries.map { it.label to "${t.monthCounts[it] ?: 0}회" })
    SectionHeading("이렇게 올라가요")
    FlatBox {
        TemperatureStep.entries.forEachIndexed { i, step ->
            if (i > 0) HorizontalDivider(color = Line)
            StepRow(step.label + if (step.perDay > 1) " · 하루 ${step.perDay}번까지" else "") { SLPill("+${degreesText(step.degrees)}", brand = true) }
        }
    }
    NoteText("하루에 최대 +${degreesText(DAILY_LIMIT)}까지 올라가요.")
    SectionHeading("이름표")
    FlatBox {
        TemperatureLevel.entries.forEachIndexed { i, level ->
            if (i > 0) HorizontalDivider(color = Line)
            StepRow(level.title) { if (level == temperatureLevel(t.degrees)) SLPill("지금", fact = true) else SLPill(degreesText(level.from), neutral = true) }
        }
    }
    SLCard(color = OkSoft) {
        Text("평가에 쓰지 않아요", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text("· 온도와 이름표는 나만 볼 수 있어요. 반장·사업주에게 보내지 않아요\n· 사고, 호출, 결근으로 내려가지 않아요\n· '모름', '개선 필요'도 '확인'과 똑같이 올라가요", fontSize = 14.sp, lineHeight = 22.sp, color = Ink)
    }
    if (preview) NoteText("체험 기록으로 계산했어요.")
}

/** 이번 달 달력에 기록한 날만 점으로 표시한다. */
@Composable private fun MonthDots(active: Set<String>, today: LocalDate) {
    val month = YearMonth.from(today)
    val offset = month.atDay(1).dayOfWeek.value % 7
    val cells = ((offset + month.lengthOfMonth() + 6) / 7) * 7
    Row(Modifier.fillMaxWidth()) { listOf("일", "월", "화", "수", "목", "금", "토").forEach { Text(it, Modifier.weight(1f), fontSize = 13.sp, color = Muted, textAlign = TextAlign.Center) } }
    repeat(cells / 7) { week ->
        Row(Modifier.fillMaxWidth()) {
            repeat(7) { dow ->
                val day = week * 7 + dow - offset + 1
                Box(Modifier.weight(1f).height(36.dp), contentAlignment = Alignment.Center) {
                    if (day in 1..month.lengthOfMonth()) {
                        val on = month.atDay(day).toString() in active
                        Box(Modifier.size(30.dp).background(if (on) OkSoft else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                            Text("$day", fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = if (on) Ok else Muted)
                        }
                    }
                }
            }
        }
    }
}
