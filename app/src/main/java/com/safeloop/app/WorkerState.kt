package com.safeloop.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class NotificationAction { MONITOR, DEMO_SELF, DEMO_PEER }

enum class LocationPurpose { CHECK_IN, CHECK_ONLY, RESPONDER }

data class LocationRequest(val purpose:LocationPurpose,val scope:String) {
 fun forScope(active:String)=purpose.takeIf{scope==active}
 companion object {
  fun restore(purpose:String?,scope:String?):LocationRequest? {
   val known=LocationPurpose.entries.find{it.name==purpose}?:return null
   return scope?.takeIf{it.isNotBlank()}?.let{LocationRequest(known,it)}
  }
 }
}

val koreaZone: ZoneId = ZoneId.of("Asia/Seoul")
fun locationLabel(status:String)=when(status){"inside"->"현장 안";"outside"->"현장 밖";else->"미확인"}
fun todayKey(): String = LocalDate.now(koreaZone).toString()
fun moneyText(value: Int): String = String.format(Locale.KOREA,"%,d",value)
fun clockText(value: Long?): String = value?.let { DateTimeFormatter.ofPattern("HH:mm").withZone(koreaZone).format(Instant.ofEpochMilli(it)) } ?: "—"
/** 알림 목록 시각. 오늘이면 "16:58", 어제면 "어제 16:58", 그 전이면 "12월 8일 16:58"(12/10). 날짜 없이 시각만 쓰면 어제 일이 오늘 일처럼 보인다. */
fun whenText(value: Long, today: LocalDate = LocalDate.now(koreaZone)): String {
    val at = Instant.ofEpochMilli(value).atZone(koreaZone)
    val day = at.toLocalDate()
    val clock = clockText(value)
    return when (day) {
        today -> clock
        today.minusDays(1) -> "어제 $clock"
        else -> "${day.monthValue}월 ${day.dayOfMonth}일 $clock"
    }
}
/** 알림 목록에서 오늘 것인지 */
fun isToday(value: Long, today: LocalDate = LocalDate.now(koreaZone)) = Instant.ofEpochMilli(value).atZone(koreaZone).toLocalDate() == today
fun dayClockText(value: Long?): String = value?.let { DateTimeFormatter.ofPattern("M월 d일 HH:mm",Locale.KOREA).withZone(koreaZone).format(Instant.ofEpochMilli(it)) } ?: "—"
// 서버(PR #41)는 퇴근을 누르지 않은 채 출근 24시간이 지난 근무를 동료 호출·대응 대상에서 뺀다(backend/API.md `calling`).
const val STALE_SHIFT_MS=24*60*60_000L
fun shortDateLabel(): String = LocalDate.now(koreaZone).format(DateTimeFormatter.ofPattern("M월 d일 (E)",Locale.KOREA))
fun dateLabel(): String = LocalDate.now(koreaZone).format(DateTimeFormatter.ofPattern("M월 d일 EEEE",Locale.KOREA))
fun highRiskLabel(task:String?)=when(task){"scaffold"->"비계 위 작업";"ladder"->"사다리 작업";"opening"->"개구부 근처 작업";"aerial_lift"->"고소작업대 작업";else->task.orEmpty()}
fun responseLabel(response:String)=when{response=="safe"->"본인 응답 · 괜찮아요";response=="help"->"본인 응답 · 도움 요청";response=="accepted"->"동료 수락";response=="arrived"->"현장 도착";response=="declined"->"동료 응답 · 지금 갈 수 없음";response=="retry"->"다시 호출";response.startsWith("observe:")->"직접 확인한 상태 기록";response.startsWith("finish:")->"대응 마무리";else->response}
fun parseTime(value: Any?): Long? = runCatching { Instant.parse(value?.toString()).toEpochMilli() }.getOrNull()

data class WorkEntry(val id:String,val day:String,val start:Long,val end:Long?=null,val wage:Int=180000,val sample:Boolean=false,val wageKnown:Boolean=true,val site:String="",val zone:String="",val siteId:String="",val occupation:String="")
data class WorkerEvent(val id:String,val title:String,val detail:String,val time:Long=System.currentTimeMillis(),val estimate:Boolean=false,val canCorrect:Boolean=false,val siteId:String="",val hash:String="")
data class WorkerRisk(val id:String,val title:String,val zone:String,val note:String,val category:String="기타",val status:String="open",val photo:String?=null,val time:Long=System.currentTimeMillis(),val anonymous:Boolean=true,val beforePhotoId:String?=null,val afterPhotoId:String?=null,val afterPhoto:String?=null,val fixerName:String?=null,val verifierName:String?=null,val fixedAt:Long?=null,val verifiedAt:Long?=null,val canRecheck:Boolean=false,val assigneeId:String?=null){
 /** 반장이 나에게 조치를 맡겼고 아직 조치하지 않은 위험(8편). 맡은 사람에게만 표시한다. */
 fun askedToFix(uid:String)=status=="open"&&!assigneeId.isNullOrBlank()&&assigneeId==uid
}
data class WorkPrompt(val id:String,val kind:String,val dueAt:Long,val state:String,val response:String?=null)
data class PeerEvidence(val checkerId:String,val subjectAttendanceId:String,val outcome:String,val checkedAt:Long,val photoId:String?=null,val photo:String?=null)
data class CallRecipient(val id:String,val name:String,val role:String,val delivery:String,val receivedAt:Long?=null,val openedAt:Long?=null,val acceptedAt:Long?=null,val declinedAt:Long?=null)
data class SiteChoice(val id:String,val name:String,val code:String,val foreman:String)
internal data class LocalSensorCheck(
 val id:String, val detectedAt:Long, val callId:String?, val reply:String?, val sent:Boolean, val failed:Boolean,
){
 val deadline get()=detectedAt+15_000L
 fun canAnswer(now:Long)=reply==null&&now<deadline
 fun remainingSeconds(now:Long)=secondsUntil(deadline,now)
}

private fun secondsUntil(deadline:Long,now:Long)=((deadline-now+999)/1000).coerceAtLeast(0)

/** 이 호출에 반장으로 불린 사람인지. 반장님이 직접 갔을 때 "반장에게 연락·알림" 말을 빼는 데 쓴다. */
internal fun WorkerCall.foremanIs(uid:String)=recipients.any{it.role=="foreman"&&it.id==uid}
data class WorkerCall(
 val id:String,val subject:String="preview-self",val subjectName:String="김민수",val zone:String="101동 1층 · 설비 작업",
 val stage:String="self",val status:String="pending",val deadline:Long=System.currentTimeMillis()+15000,
 val acceptedBy:String?=null,val arrivedAt:Long?=null,val photo:String?=null,val resolution:String?=null,val overdue:Boolean=false,
 val serverStatus:String="",val observation:String?=null,val photoId:String?=null,val recipients:List<CallRecipient> = emptyList(),
 val detailLoaded:Boolean=true,val latitude:Double?=null,val longitude:Double?=null,val accuracy:Double?=null,val workerResponse:String?=null,val createdAt:Long=0,val respondedAt:Long?=null,val acceptedAt:Long?=null,val dialTimes:List<Long> = emptyList(),val observationNotice:String?=null,val peakG:Double?=null,val dropMeters:Double?=null,
 /** 기상청 기압으로 본 사고 폰 높이 한 줄(시스템 추정). 찾아가는 동료에게만 받아 온다. */
 val heightLine:String?=null,
 /** 같은 높이 추정의 숫자(출근한 곳보다 m). 3-5 단면 그림에 쓴다. 층과 맞지 않아 믿기 어려우면 null */
 val targetHeight:TargetHeight?=null,
 /** 충격 앞뒤 센서로 본 v1 판정(시스템 추정). 이 폰에서만 계산하고 아직 서버로 보내지 않는다. */
 val assessment:String?=null,
 /** 작업자가 직접 도움을 요청해 시작된 호출(서버 source=manual_help). 충격 감지가 아니다. */
 val manual:Boolean=false,
 /** 본인 응답을 이 폰에만 저장했고 아직 서버에 보내지 못했다(U6). */
 val responsePending:Boolean=false
) {
 fun isSubject(uid:String)=subject==uid
 fun remainingSeconds(now:Long)=secondsUntil(deadline,now)
 // 응답 없음 뒤 반장이 대응자 없이 확인하고 닫았다. 현장에 간 사람이 없으니 "대응을 마쳤어요"와 구분한다.
 // 본인이 괜찮다고 답해 닫힌 경우는 빼고, 대응자(responderId)가 없는 채로 닫힌 것만 본다.
 val closedWithoutResponder get()=status=="closed"&&acceptedBy==null&&resolution!=null&&resolution!="worker_confirmed_okay"
 fun accept(uid:String):WorkerCall {require(!isSubject(uid)&&stage=="peer"&&status=="pending"){"이미 수락했거나 끝난 요청이에요."};return copy(status="accepted",acceptedBy=uid,recipients=recipients.map{if(it.id==uid)it.copy(declinedAt=null) else it})}
 fun arrive(uid:String):WorkerCall {require(status=="accepted"&&acceptedBy==uid){"수락한 동료만 현장 도착을 기록할 수 있어요."};return copy(arrivedAt=System.currentTimeMillis())}
 fun observe(uid:String,condition:String):WorkerCall {require(status=="accepted"&&acceptedBy==uid&&arrivedAt!=null){"현장 도착을 먼저 기록해 주세요."};require(condition in listOf("unconscious","immobile","conscious","appears_safe"));return copy(observation=condition)}
 fun verify(uid:String,localPhoto:String?,reason:String="onsite_action_completed"):WorkerCall {require(status=="accepted"&&acceptedBy==uid&&arrivedAt!=null&&observation!=null){"현장 도착과 상태 확인을 먼저 기록해 주세요."};require(reason in listOf("no_help_needed","onsite_action_completed","handoff_confirmed"));return copy(status="closed",photo=localPhoto,resolution=reason)}
}
data class WorkerState(
 val preview:Boolean=true,val uid:String="preview-self",val name:String="김민수",val job:String="설비 작업자",
 val site:String="성수동 근린생활시설 신축",val code:String="SL2026",val zone:String="101동 1층 · 설비 작업",val wage:Int=180000,
 val reportCallIds:Set<String> = emptySet(),val selectedRisk:WorkerRisk?=null,val buddyName:String="박철수",val buddyZone:String="101동 1층 · 설비 작업",val buddyState:String="확인 대기",val buddyCallable:Boolean=true,
 val carried:Boolean=true,val monitoring:Boolean=false,val checks:List<String> = listOf("","",""),val peerChecked:Boolean=false,
 val work:List<WorkEntry> = emptyList(),val risks:List<WorkerRisk> = emptyList(),val events:List<WorkerEvent> = emptyList(),val calls:List<WorkerCall> = emptyList(),
 val deviceState:String="carried",val wageKnown:Boolean=true,val siteId:String="",val locationStatus:String="unverified",val buddyId:String?=null,val buddyAttendanceId:String?=null,val liveAttendanceId:String?=null,
 val peerEvidence:List<PeerEvidence> = emptyList(),val peerStatus:String="pending",val highRiskTask:String?=null,val highRiskStartedAt:Long?=null,val prompts:List<WorkPrompt> = emptyList(),
 val emergencyPush:Boolean=true,val sitePush:Boolean=true,val connectionProblem:String?=null,val lastSyncedAt:Long?=null,
 val foremanPhone:String?=null,val corrections:List<String> = emptyList(),
 /** 이 현장의 반장이다. 반장은 정해진 짝 없이 짝 없는 작업자들을 맡는다. */
 val siteForeman:Boolean=false,
 /** 짝이 오늘 근무를 이미 퇴근했다. 반장이 먼저 퇴근하면 짝이 바뀌지 않아 "반장님과 서로 찍기"가 남았다. */
 val buddyLeft:Boolean=false,
 /** 기록 줄마다 보낸 정정 요청. 다시 열면 보낸 요청을 보인다(U27). */
 val correctionsByEvent:Map<String,List<String>> = emptyMap(),val nextTimeline:Int?=null,val nextRisks:Int?=null,val nextIncidents:Int?=null,val beforeLocation:String="unverified",val riskCounts:Map<String,Int> = emptyMap(),
 /** 관리자가 그린 부지 도면(3-5 위에서 본 화면). 없으면 null */
 val sitePlan:SitePlan?=null,
 /** 오늘 출근할 때 이 폰에서 읽은 기압(3-5 내 높이). 이 폰에만 있다. */
 val checkInBaseline:FloorEstimate.Baseline?=null,
 /** 출근 뒤 기상청 관측소 기압 변화(지금 - 출근 때, hPa). 내 높이에서 날씨 변화를 뺄 때 쓴다. 모르면 null */
 val weatherDriftHpa:Double?=null
) {
 fun riskDetail(id:String):WorkerRisk? {
  val detail=selectedRisk?.takeIf{it.id==id}
  val row=risks.firstOrNull{it.id==id} ?: return detail
  if(detail==null)return row
  return row.copy(photo=row.photo ?: detail.photo.takeIf{row.beforePhotoId==detail.beforePhotoId},
   afterPhoto=row.afterPhoto ?: detail.afterPhoto.takeIf{row.afterPhotoId==detail.afterPhotoId})
 }
 fun verifiedBuddyTarget(id:String?):String {
  require(!id.isNullOrBlank() && id==buddyAttendanceId){"동료가 바뀌었어요. 새 동료의 보호구를 다시 확인해 주세요."}
  return id
 }
 fun hasSiteObligation()=currentShift!=null||activeCalls.any{it.isSubject(uid)||it.acceptedBy==uid}
 val todayShift get()=if(preview)work.firstOrNull{!it.sample&&(it.end==null||it.day==todayKey())}
  else work.firstOrNull{it.id==liveAttendanceId&&it.siteId==siteId}
 val currentShift get()=todayShift?.takeIf{it.end==null}
 // 체험은 서버 호출이 없어 보지 않는다. 출근 시각은 서버 시각이라 폰 시계를 서버 기준으로 바꿔 잰다.
 /** 앱을 연 뒤 첫 동기화 전. 이미 출근한 사람에게 `출근 전 · 출근하기`가 잠깐 보이지 않게 한다. 연결 문제가 생기면 출근 전 화면으로 넘어간다. */
 val loadingToday get()=!preview&&lastSyncedAt==null&&connectionProblem==null
 /** 짝 없는 반장. 서로 찍기·안전 동료 안내가 맞지 않는다("배정 대기 님과 서로 찍기"). */
 fun soloForeman()=siteForeman&&buddyId==null
 /** 오늘은 서로 찍을 수 없다. 할 일로 세지 않고 "동료 찍기"를 권하지 않는다. */
 fun peerUnavailable()=soloForeman()||buddyLeft
 fun staleShift(now:Long)=!preview&&currentShift?.let{ServerClock.toServer(now)-it.start>=STALE_SHIFT_MS}==true
 val workZone get()=todayShift?.zone?.ifBlank { "미입력" } ?: zone
 val workOccupation get()=todayShift?.occupation?.ifBlank { "미입력" } ?: job
 val checkCount get()=checks.count{it.isNotBlank()}
 val activeCalls get()=calls.filter{it.status!="closed"}
 // 이미 답한 호출은 본인 확인 화면을 다시 열지 않는다. 연결이 끊겨 이 폰에만 저장한 응답도 답한 것이다(U6).
 val selfCall get()=activeCalls.firstOrNull{it.isSubject(uid)&&it.stage=="self"&&it.workerResponse==null}
 val monthWork get()=work.filter{it.day.startsWith(todayKey().take(7))}
 val monthWage get()=monthWork.sumOf{it.wage}
 fun attend(now:Long=System.currentTimeMillis()):WorkerState {require(todayShift==null){"오늘 출근 기록이 이미 있어요."};return copy(checks=listOf("","",""),peerEvidence=emptyList(),peerStatus="pending",peerChecked=false,prompts=emptyList(),highRiskTask=null,highRiskStartedAt=null,work=listOf(WorkEntry("work-$now",todayKey(),now,wage=wage,wageKnown=wageKnown,site=site,zone=zone,occupation=job))+work)}
 fun checkout(now:Long=System.currentTimeMillis()):WorkerState {val shift=currentShift?:error("출근 기록이 없어요.");return copy(work=work.map{if(it.id==shift.id)it.copy(end=now)else it},monitoring=false,highRiskTask=null,highRiskStartedAt=null)}
 companion object {
  fun live(uid:String,name:String)=WorkerState(preview=false,uid=uid,name=name,job="",site="현장 정보 불러오는 중",code="",zone="",wage=0,wageKnown=false,carried=false,deviceState="unverified",buddyName="배정 대기",buddyZone="",buddyState="연결 미확인")
  fun preview():WorkerState {
   val today=LocalDate.now(koreaZone)
   val work=(1L..7L).map{today.minusDays(it)}.filter{it.dayOfWeek.value<6}.map{d->WorkEntry("sample-$d",d.toString(),d.atTime(8,0).atZone(koreaZone).toInstant().toEpochMilli(),d.atTime(17,0).atZone(koreaZone).toInstant().toEpochMilli(),sample=true)}
   return WorkerState(work=work,risks=listOf(WorkerRisk("sample-risk-1","개구부 덮개 미설치","101동 1층 동측","작업 동선 옆 개구부에 덮개를 덮어야 해요.","추락",time=System.currentTimeMillis()-3*3600000),WorkerRisk("sample-risk-2","통로 적치 자재 정리","102동 1층 출입구","이동 통로를 치웠고 동료가 다시 확인했어요.","넘어짐","verified")))
  }
 }
}

fun peerVerificationStatus(attendanceId:String,uid:String,buddyId:String?,buddyAttendanceId:String?,foremanId:String,pairs:List<PeerEvidence>):String {
 if(attendanceId.isBlank()||buddyId==null)return "pending"
 val incoming=pairs.firstOrNull{it.subjectAttendanceId==attendanceId&&it.checkerId==buddyId}
 val required=if(buddyId==foremanId)listOf(incoming)else listOf(incoming,pairs.firstOrNull{it.checkerId==uid&&it.subjectAttendanceId==buddyAttendanceId})
 return when{required.any{it?.outcome=="mismatch"}->"mismatch";required.any{it==null}->"pending";required.all{it?.photoId!=null}->"photo_confirmed";else->"statement_only"}
}

internal fun pushBelongsTo(recipient: String?, site: String?, uid: String?, selectedSite: String?) =
 !recipient.isNullOrBlank() && recipient == uid && !site.isNullOrBlank() && site == selectedSite

internal fun ppeReportLabel(outcome:Any?,evidence:Any?):String = when {
 outcome=="mismatch" -> "불일치"
 evidence=="photo" -> "사진 기록"
 evidence=="statement" -> "사진 없는 진술"
 evidence=="missing_check" -> "확인 기록 없음"
 evidence=="missing_photo" -> "사진 미확인"
 else -> "증거 미확인"
}

internal fun pushDeviceId(installation: String, uid: String): String =
 java.util.UUID.nameUUIDFromBytes("$installation:$uid".toByteArray(Charsets.UTF_8)).toString()


internal fun mergeIncidentResults(active: List<WorkerCall>, opened: WorkerCall?, month: List<WorkerCall>): List<WorkerCall> =
 (active + listOfNotNull(opened) + month).distinctBy { it.id }.sortedByDescending { it.createdAt }
