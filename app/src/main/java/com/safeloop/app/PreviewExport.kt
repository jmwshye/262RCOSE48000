package com.safeloop.app

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import java.io.File
import java.util.UUID

internal fun previewIncidentLines(call: WorkerCall): List<String> = buildList {
    add("작업자 · ${call.subjectName} / ${call.zone}")
    if (call.createdAt > 0) add("시스템 기록 · ${clockText(call.createdAt)} 감지 또는 체험 호출 생성 · ${impactDetail(call)}")
    call.respondedAt?.let { add("사람이 확인 · ${clockText(it)} 본인 응답") }
    call.arrivedAt?.let { add("사람이 확인 · ${clockText(it)} 현장 도착") }
    call.dialTimes.lastOrNull()?.let { add("기록 · ${clockText(it)} 119 전화 화면 열림. 통화 연결 여부는 별도 확인 필요") }
    add("대응 상태 · ${callStatus(call, call.subject)}")
    add(REPORT_DISCLAIMER)
    add("이 기기의 체험 기록이에요. 실제 사고나 신고를 입증하지 않아요.")
}

/** 서버 보고서(report-formats.ts disclaimer)와 같은 문장. 체험 PDF에도 넣는다(U21). */
internal const val REPORT_DISCLAIMER = "사람이 확인한 사실과 시스템 추정을 구분한 기록입니다. 사고 원인이나 법률상 의무 이행 여부를 확정하지 않습니다."

/** 줄을 쪽 너비에 맞춰 나눈다. 넘치는 글자를 자르지 않고 다음 줄로 보낸다(U21). 단어 중간에서 끊지 않는 것이 먼저다. */
internal fun wrapLine(line: String, width: Float, measure: (String) -> Float): List<String> {
    if (measure(line) <= width) return listOf(line)
    val rows = mutableListOf<String>()
    var rest = line
    while (rest.isNotEmpty() && measure(rest) > width) {
        var end = rest.length
        while (end > 1 && measure(rest.substring(0, end)) > width) end--
        val space = rest.lastIndexOf(' ', end - 1)
        val cut = if (space > 0 && rest.substring(0, space).isNotBlank()) space else end
        rows += rest.substring(0, cut).trimEnd()
        rest = rest.substring(cut).trimStart()
    }
    if (rest.isNotEmpty()) rows += rest
    return rows
}

internal fun createPreviewExport(directory:File, state:WorkerState, from:String, to:String, format:String, callId:String?):File {
    require(state.preview)
    val parent = File(directory,"exports").apply { mkdirs() }
    val file = File(parent, "safeloop-preview-${UUID.randomUUID()}.$format")
    val filtered = state.copy(work=state.work.filter { it.day in from..to })
    if(format=="csv"){
        file.writeText(workCsv(filtered),Charsets.UTF_8)
        return file
    }
    require(format=="pdf")
    val monthly = callId=="monthly"
    val history = callId=="history"
    val lines = if(monthly) monthlyLines(monthlySummary(state,from)) else if(history) historyPreviewLines(filtered,from,to) else if(callId!=null) previewIncidentLines(state.calls.first { it.id==callId }) else buildList {
        add("기간 · $from ~ $to")
        add("예상 일당은 실제 지급액과 다를 수 있어요.")
        for(record in filtered.work.sortedBy{it.day}){
            add("${record.day}   ${clockText(record.start)} ~ ${clockText(record.end)}   ${if(record.wageKnown) moneyText(record.wage)+"원" else "일당 미입력"}")
        }
        if(filtered.work.isEmpty()) add("선택한 기간에 기록이 없어요.")
    }
    val body=Paint(Paint.ANTI_ALIAS_FLAG).apply{ textSize=13f }
    // 595pt 쪽에서 왼쪽·오른쪽 32pt를 비운다.
    val rows=lines.flatMap { wrapLine(it,595f-64f,body::measureText) }
    val document=PdfDocument()
    try {
        for((index,chunk) in rows.chunked(28).withIndex()){
            val page=document.startPage(PdfDocument.PageInfo.Builder(595,842,index+1).create())
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{ textSize=19f }
            page.canvas.drawText("안전고리 · "+(if(monthly)"월간 근로일·안전확인 집계" else if(history)"디지털 근로·안전 이력서" else if(callId==null)"근로 기록" else "사고 경위 보고서")+" · 체험",32f,50f,paint)
            paint.textSize=13f
            chunk.forEachIndexed { row,line -> page.canvas.drawText(line,32f,88f+row*26,paint) }
            document.finishPage(page)
        }
        file.outputStream().use { document.writeTo(it) }
    } finally { document.close() }
    return file
}

/** 12/14 디지털 근로·안전 이력서(체험). 실제 문서는 서버가 만든다(표·근거·지문). 체험은 같은 순서로 줄만 적는다. */
internal val historyUseLines=listOf(
    "산재 요양급여 신청 · 산업재해보상보험법 제41조",
    "산업재해조사표와 대조 · 산업안전보건법 제57조, 시행규칙 제73조",
    "고용보험 일용근로 내역 대조 · 고용보험법 제15조, 제17조",
    "퇴직공제 근로일수 대조 · 건설근로자의 고용개선 등에 관한 법률",
    "임금명세서 근로일수·시간 대조 · 근로기준법 제48조 제2항",
    "내 기록을 받을 권리 · 개인정보 보호법 제35조, 제35조의2",
    "전자 기록의 효력 · 전자문서 및 전자거래 기본법 제4조",
)
internal fun historyPreviewLines(state:WorkerState,from:String,to:String):List<String> = buildList {
    add("체험 문서예요. 실제 현장 기록이 아니에요.")
    add("기간 · $from ~ $to")
    add("")
    add("1. 근로 이력")
    for(record in state.work.sortedBy{it.day}) add("${record.day}   ${clockText(record.start)} ~ ${clockText(record.end)}")
    if(state.work.isEmpty()) add("선택한 기간에 출근 기록이 없어요.")
    add("")
    add("2. 사고·긴급 대응 기록")
    val mine=state.calls.filter{it.isSubject(state.uid)}
    if(mine.isEmpty()) add("이 기간에 기록이 없어요.")
    mine.forEach{ addAll(previewIncidentLines(it)); add("") }
    add("3. 이 문서를 쓰는 곳과 근거")
    historyUseLines.forEach{ add("· "+it) }
    add("앱 기록을 정리한 참고 자료예요. 공적 증명서가 아니고, 받아들일지는 각 기관이 판단해요.")
}
