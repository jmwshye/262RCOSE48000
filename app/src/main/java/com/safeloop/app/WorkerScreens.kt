package com.safeloop.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

enum class WorkerPage(val label:String,val icon:String){TODAY("오늘","home"),REPORT("신고","report"),RECORDS("기록","records"),SITE("현장","cube"),PROFILE("내 정보","person");
 /** 꺼 둔 기능의 탭은 아래 탭 줄에서 뺀다. */
 val enabled get()=this!=SITE||Features.SITE_TAB}
data class WorkerActions(
 val dial:()->Unit,val capture:(String,String)->Unit,val attend:()->Unit,val monitor:(Boolean)->Unit,
 val export:(String,String,String,String?)->Unit,val notificationSettings:()->Unit,val notifications:(NotificationAction)->Unit,
 val shareReport:(String,String)->Unit={_,_->},val map:(Double,Double)->Unit={_,_->},val phone:(String)->Unit={},
 val dialIncident:(String)->Unit={},val checkLocation:()->Unit={},val onboardingPermissions:()->Unit={},
 val locate:((android.location.Location?)->Unit)->Unit={it(null)},val cameraResult:CapturedImage?=null,val consumeCamera:()->Unit={},val record:(String)->Unit={},
 val siteScan:SiteScanStore?=null
)

// 오늘 탭은 상태마다 화면이 하나다 (와이어프레임 7장). 호출 카드는 모든 상태에서 맨 위.
@Composable fun HomePage(s:WorkerState,now:()->Long={System.currentTimeMillis()},onSheet:(String)->Unit={},onPage:(WorkerPage)->Unit={},onMonitoring:(Boolean)->Unit={},onLocation:()->Unit={},skippedTasks:Boolean=false,onSkip:()->Unit={},pinned:Boolean=false,highRiskCheck:Boolean=false){
 s.activeCalls.forEach{CallSummary(it,s.uid){onSheet("call:${it.id}")}}
 when{
  s.loadingToday->{PageHeading(dateLabel(),"${s.name} 님의 오늘 기록을 불러오고 있어요");SmallNote("잠시만 기다려 주세요. 연결되지 않으면 이 폰에 먼저 저장하고 출근할 수 있어요.")}
  s.todayShift==null->TodayBeforeWork(s,onSheet,onLocation)
  s.currentShift==null->TodayAfterWork(s,onSheet)
  s.staleShift(now())->TodayStaleShift(s,now)
  showsTasks(s,skippedTasks)->TodayTasks(s,{route->{onSheet(route)}},onSkip,onMonitoring)
  else->TodayWorking(s,now,onSheet,onMonitoring,highRiskCheck)
 }
 if(!pinned)TodayAction(s,skippedTasks,onSheet,onPage,now(),onMonitoring=onMonitoring,inline=true)
}

// 출근하면 감시가 바로 켜지므로 감시 여부와 상관없이 할 일이 남았으면 1-2를 보인다. 감시 상태는 1-2 위쪽에 보인다.
/**
 * 출근 직후 아래 큰 버튼이 여는 할 일("checklist" 또는 "peer"). 감시가 꺼져 있으면 큰 버튼은 "감시 켜기"라 null.
 * 이 할 일의 줄은 누를 수 없게 해서 같은 곳으로 가는 길을 하나로 둔다(12/11 B안).
 */
internal fun todayCurrentTask(s:WorkerState):String?=when{
 !s.monitoring&&!s.preview->null
 s.checkCount<3->"checklist"
 !s.peerChecked&&!s.peerUnavailable()->"peer"
 else->null
}
private fun showsTasks(s:WorkerState,skipped:Boolean)=s.currentShift!=null&&!(s.checkCount==3&&(s.peerChecked||s.peerUnavailable()))&&!skipped

// 오늘 탭의 주 버튼 하나. 글자를 크게 써도 스크롤 없이 보이도록 하단 탭 위에 고정한다.
@Composable fun TodayAction(s:WorkerState,skipped:Boolean,onSheet:(String)->Unit,onPage:(WorkerPage)->Unit,now:Long=System.currentTimeMillis(),savingCheckIn:Boolean=false,onMonitoring:(Boolean)->Unit={},inline:Boolean=false){
 // 아래에 고정할 때만 화면 옆 여백(20dp)을 둔다. 화면 안에 둘 때는 이미 여백이 있어 버튼이 좁아 보였다.
 val side=if(inline)0.dp else 20.dp
 if(s.todayShift==null&&savingCheckIn){Box(Modifier.fillMaxWidth().background(CanvasColor).padding(horizontal=side,vertical=8.dp)){SLButton("출근 저장 중",{},enabled=false)};return}
 val action: Pair<String,()->Unit> = when{
  s.loadingToday->return
  s.todayShift==null->"출근하기" to {onSheet("attendance")}
  s.currentShift==null->"오늘의 기록 보기" to {onPage(WorkerPage.RECORDS)}
  s.staleShift(now)->"퇴근하기" to {onSheet("checkout")}
  // 감시가 꺼져 있으면 큰 버튼은 "감시 켜기" 하나만 둔다(12/10). 같은 크기 버튼 두 개는 무엇이 먼저인지 알 수 없다. 3가지 확인은 할 일 줄에서 연다.
  showsTasks(s,skipped)&&!s.monitoring&&!s.preview->"감시 켜기" to {onMonitoring(true)}
  showsTasks(s,skipped)->if(todayCurrentTask(s)=="peer")"동료 찍기" to {onSheet("peer")} else "3가지 확인하기" to {onSheet("checklist")}
  else->return
 }
 Box(Modifier.fillMaxWidth().background(CanvasColor).padding(horizontal=side,vertical=8.dp)){SLButton(action.first,action.second,icon=if(action.first=="감시 켜기")"activity" else null)}
}

// 1-1 오늘 · 출근 전
@Composable private fun TodayBeforeWork(s:WorkerState,onSheet:(String)->Unit,onLocation:()->Unit){
 val hour=java.time.LocalTime.now(koreaZone).hour
 GreetingRow("${if(hour<11)"좋은 아침이에요" else "안녕하세요"}, ${s.name} 님",shortDateLabel())
 SLCard(Modifier.clickable{onSheet("site")}){
  Text(s.site,fontSize=19.sp,fontWeight=FontWeight.Bold,color=Ink)
  Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){if(s.preview)SLPill("현장 안 · 체험 예시") else when(s.beforeLocation){"inside"->SLPill("현장 안에 있어요");"outside"->SLPill("현장 밖이에요",amber=true);else->SLPill("위치 미확인",neutral=true)}}
 }
 FlatCard(listOfNotNull("오늘 할 일" to s.workOccupation,"작업 위치" to s.workZone,"예상 일당" to if(s.wageKnown)"${moneyText(s.wage)}원" else "미입력",("현장 코드" to s.code).takeIf{s.code.isNotBlank()}))
 Text("예상 일당은 내 기록용이에요. 실제 지급액과 다를 수 있어요. 작업 전 확인은 출근한 뒤에 해도 돼요.",fontSize=14.sp,lineHeight=22.sp,color=Muted)
 if(!s.preview)SLButton("현장 안인지 확인",onLocation,secondary=true,icon="pin")
}

// 1-2 오늘 · 출근 완료
@Composable private fun TodayTasks(s:WorkerState,onOpen:(String)->()->Unit,onSkip:()->Unit,onMonitoring:(Boolean)->Unit={}){
 val checksDone=s.checkCount==3
 val current=todayCurrentTask(s)
 // 12/12 개편(DESIGN.md 13장): 맨 위에 지금 할 일 판 하나. 판에는 버튼이 없고, 시작은 아래 고정 큰 버튼 하나다(F8).
 // 12/12: 출근 시각과 감시 상태는 한 줄 상태 표시로 줄이고 화면은 지금 할 일에 쓴다.
 Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){Text("${clockText(s.todayShift?.start)} 출근",fontSize=15.sp,fontWeight=FontWeight.Bold,color=Muted);Spacer(Modifier.weight(1f));if(s.monitoring)SLPill("움직임 감시 켜짐",fact=true,small=true)}
 val total=if(s.soloForeman())1 else 2
 val done=(if(checksDone)1 else 0)+(if(!s.soloForeman()&&(s.peerChecked||s.peerUnavailable()))1 else 0)
 when{
  // 감시가 꺼져 있으면 그것이 지금 할 일이다. 큰 버튼도 감시 켜기 하나(12/10).
  !s.monitoring&&!s.preview->TodayFocus("움직임 감시가 꺼져 있어요","꺼져 있으면 넘어져도 동료에게 알리지 못해요. 아래 버튼으로 켜요.",total,done,warn=true)
  current=="peer"->TodayFocus("${s.buddyName.ifBlank{"안전 동료"}} 님과 서로 찍어 주세요","안전모와 안전대가 보이게 찍어요. 고칠 게 보이면 고친 뒤 찍어요.",total,done)
  current=="checklist"->TodayFocus("작업 전 3가지를 확인해 주세요","",total,done)
  else->TodayFocus("오늘 할 일이 ${total-done}가지 남았어요","",total,done)
 }
 // 할 일을 하는 동안에도 넘어짐 감지는 돌아야 한다.

 SLCard{
  TaskRow("1. 작업 전 3가지 확인",listOfNotNull("${s.checkCount} / 3 확인",s.checkIssueText()).joinToString(" · "),checksDone,onOpen("checklist"),current=current=="checklist")
  if(!s.soloForeman()){
   HorizontalDivider(color=Line)
   TaskRow("2. 동료와 서로 찍기",peerTaskDetail(s),s.peerChecked,if(s.buddyLeft){{}}else onOpen("peer"),notToday=s.buddyLeft&&!s.peerChecked,current=current=="peer")
  }
 }
 if(s.checks.any{it=="개선 필요"||it=="모름"})SmallNote(if(s.siteForeman)"'개선 필요'·'모름' 항목을 직접 살펴 주세요." else "반장님 확인이 필요한 항목이 있어요.",amber=true)
 if(!s.soloForeman())BuddySummary(s)
 Text("건너뛰어도 근무 기록은 그대로 남아요.",fontSize=14.sp,lineHeight=22.sp,color=Muted)
 GhostButton("건너뛰고 작업 시작",onSkip)
}
// notToday: 동료가 퇴근해 오늘은 할 수 없는 일. 할 일 수에서 빠지므로 남은 일처럼 화살표를 달지 않는다.
// current: 아래 큰 버튼이 여는 일. 같은 곳으로 가는 길이 둘이 되지 않게 누를 수 없고 화살표도 없다(12/11 B안).
@Composable private fun TaskRow(title:String,detail:String,done:Boolean,onClick:()->Unit,notToday:Boolean=false,current:Boolean=false){Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=!notToday&&!current,onClick=onClick),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
 Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){Text(title,fontSize=18.sp,fontWeight=FontWeight.Bold,color=Ink);Text(detail,fontSize=14.sp,color=Muted)}
 if(done)SLPill("완료",fact=true) else if(notToday)SLPill("오늘은 없음",neutral=true) else if(!current)SLIcon("chevron",Modifier.size(20.dp),Muted)
}}
/**
 * 1-2 지금 할 일 판(12/12). 화면에서 가장 먼저 읽히는 것 하나. 파랑은 해야 할 일, 노랑은 주의(DESIGN.md 2.1).
 * 아래 칸 막대는 오늘 할 일 몇 개 중 몇 개를 했는지다. 버튼은 넣지 않는다(F8).
 */
@Composable internal fun TodayFocus(title:String,detail:String,total:Int,done:Int,warn:Boolean=false){
 // 평소에는 판 없이 제목과 진행 줄만 둔다(먹색 판은 주 버튼과 헷갈렸다). 주의일 때만 노란 판이다.
 val ink=Ink
 Column(Modifier.fillMaxWidth().then(if(warn)Modifier.background(WarningYellow,SignShape).padding(14.dp) else Modifier),verticalArrangement=Arrangement.spacedBy(6.dp)){
  Text(title.oneLine(),fontSize=HeadSize,lineHeight=HeadLine,fontWeight=FontWeight.Bold,color=ink,letterSpacing=(-.4).sp)
  if(detail.isNotBlank())Text(detail,fontSize=15.sp,lineHeight=22.sp,color=ink)
  Row(Modifier.fillMaxWidth().padding(top=4.dp).semantics(mergeDescendants=true){contentDescription="오늘 할 일 ${total}개 중 ${done}개 했어요"},horizontalArrangement=Arrangement.spacedBy(6.dp)){
   repeat(total){i->Box(Modifier.weight(1f).height(8.dp).background(if(i<done)(if(warn)Ink else Ok) else ink.copy(alpha=0.18f),RoundedCornerShape(2.dp)))}
  }
 }
}
@Composable private fun BuddySummary(s:WorkerState){SLCard{
 Text("오늘의 안전 동료",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
 Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){Avatar(s.buddyName,46);Column(Modifier.weight(1f)){Text(s.buddyName,fontSize=18.sp,fontWeight=FontWeight.Bold,color=Ink);Text(s.buddyZone,fontSize=14.sp,color=Muted)};if(s.buddyLeft&&!s.peerChecked)SLPill("퇴근",neutral=true) else SLPill(if(s.waitingForBuddyPhoto())"동료 촬영 대기" else peerLabel(s.peerStatus),amber=!s.peerChecked)}
}}
/** 작업 전 확인에서 '개선 필요'·'모름'을 고른 수. 3가지를 다 골랐다고 모두 괜찮은 것은 아니다. 없으면 null. */
internal fun WorkerState.checkIssueText():String?=listOf("개선 필요","모름").mapNotNull{label->checks.count{it==label}.takeIf{it>0}?.let{"$label $it"}}.joinToString(" · ").ifBlank{null}
/** 서로 찍기 안내. 짝이 아직 없거나 출근 전이면 지금 찍을 수 없다고 쓴다. 출근 전인 반장님과 찍으라고 하거나 '배정 대기 님과'로 보였다. */
internal fun peerTaskDetail(s:WorkerState)=when{s.buddyId==null->"안전 동료가 정해지면 서로 찍어요";s.buddyLeft->"${s.buddyName} 님이 퇴근해 오늘은 서로 찍을 수 없어요";s.buddyAttendanceId==null->"${s.buddyName} 님이 출근하면 서로 찍어요";else->"${s.buddyName} 님과 · 1분이면 끝나요"}
/** 출근과 퇴근이 다른 날이면 날짜를 둘 다 쓴다. 끝 날짜가 없으면 사흘 근무가 6시간처럼 읽혔다. */
internal fun shiftSpanText(start:Long,end:Long)=if(dayText(start)==dayText(end))"${clockText(start)} ~ ${clockText(end)}" else "${dayClockText(start)} ~ ${dayClockText(end)}"
internal fun multiDayShift(start:Long,end:Long)=dayText(start)!=dayText(end)
/** 며칠에 걸친 근무에도 일당은 한 번만 붙는다. 하루치라고 써서 78시간 일한 값으로 읽히지 않게 한다. */
internal fun wageLabel(multiDay:Boolean)=if(multiDay)"예상 일당 · 하루치" else "예상 일당"
private fun dayText(at:Long)=dayClockText(at).substringBeforeLast(' ')
/** 내가 동료를 찍어 저장했고 동료가 나를 찍기를 기다린다. "촬영 전"으로 두면 내 사진이 사라진 것처럼 보인다(U26). */
internal fun WorkerState.waitingForBuddyPhoto()=peerStatus=="pending"&&peerEvidence.any{it.checkerId==uid}
// 서버(PR #41 buddy.callable)가 지금 사건이 나도 이 동료를 부르지 않는다고 하면(출근 전·퇴근·출근 24시간 지남)
// 점검·휴대 상태보다 먼저 알린다. 값이 없는 서버는 예전처럼 본다.
internal fun buddySummary(s:WorkerState)="${s.buddyName} · ${when{!s.buddyCallable->"호출 안 됨";s.peerChecked->peerLabel(s.peerStatus);else->s.buddyState}}"
internal fun peerLabel(status:String)=when(status){"photo_confirmed"->"사진 교차 확인";"statement_only"->"사진 없는 확인";"mismatch"->"불일치";else->"촬영 전"}
// 1초마다 바뀌는 근무 시간은 이 칸에서만 읽어, 오늘 탭 전체가 매초 다시 그려지지 않게 한다.
@Composable private fun WorkSummary(s:WorkerState,next:WorkPrompt?,now:()->Long){FlatCard(listOfNotNull("근무 시간" to durationText(s.currentShift!!.start,now()),if(s.soloForeman())null else "안전 동료" to buddySummary(s),next?.let{"다음 확인" to clockText(it.dueAt)}))}
/** 기록 탭 첫 문장(14.7). 0분이면 "0시간", 분이 남으면 "41시간 20분". */
internal fun hoursText(minutes:Long)=if(minutes%60==0L)"${minutes/60}시간" else "${minutes/60}시간 ${minutes%60}분"
internal fun durationText(start:Long,end:Long):String{val minutes=((end-start)/60000).coerceAtLeast(0);return "${minutes/60}시간 ${minutes%60}분"}

// 2-1 오늘 · 작업 중. 고위험·미휴대 상태는 맨 위 카드가 바뀐다.
@Composable private fun TodayWorking(s:WorkerState,now:()->Long,onSheet:(String)->Unit,onMonitoring:(Boolean)->Unit,highRiskCheck:Boolean=false){
 // 2-5 고위험 작업을 시작하고 한참 지나면 끝났는지 묻는다. 답하기 전까지 맨 위에 남는다.
 if(highRiskCheck&&s.highRiskTask!=null)SLCard(color=PaleAmber){Text("고위험 작업 끝나셨나요?",fontSize=18.sp,fontWeight=FontWeight.Bold,color=Amber);DetailRow("진행 중",highRiskLabel(s.highRiskTask));DetailRow("시작 시각",clockText(s.highRiskStartedAt));SLButton("답하기",{onSheet("high-risk-check")})}
 s.prompts.filter{it.state=="pending"}.forEach{prompt->SLCard(color=PaleAmber){Text("안전 상태를 확인해 주세요",fontSize=18.sp,fontWeight=FontWeight.Bold,color=Amber);DetailRow("요청 시각",clockText(prompt.dueAt));SLButton("현재 상태 응답",{onSheet("prompt:${prompt.id}")})}}
 if(s.prompts.any{it.state=="unverified"})SmallNote("응답하지 않은 확인 요청 · 안전 미확인",amber=true)
 // [시안] 감시를 켜고 끄면 주의 카드와 초록 표지판이 서로 바뀌는 모습이 보인다(PAGE). 바뀌는 동안에도 누를 수 있다.
 val signKind=when{!s.carried->0;s.monitoring&&s.highRiskTask!=null->1;s.monitoring->2;else->3}
 val reduce=reduceMotion()
 AnimatedContent(signKind,Modifier.fillMaxWidth(),transitionSpec={if(reduce)EnterTransition.None togetherWith ExitTransition.None else (fadeIn(tween(Motion.PAGE,easing=EaseOut))togetherWith fadeOut(tween(Motion.EXIT))).using(SizeTransform(clip=false){_,_->tween(Motion.PAGE,easing=EaseOut)})},label="today-sign"){kind->
 when(kind){
  0->SLCard(color=PaleAmber){Text("기기 미휴대",fontSize=HeadSize,fontWeight=FontWeight.Bold,color=Ink);Text("지금은 움직임을 감지할 수 없어요.",fontSize=16.sp,color=Ink);SLButton("휴대 중이에요",{onSheet("carried")})}
  // [시안] 고위험 작업 중도 같은 초록 안전 표지판. 끝내기는 판 위의 흰 보조 버튼.
  1->SafetySign("고위험 작업 중 · 움직임 감시 켜짐","${highRiskLabel(s.highRiskTask)} 진행 중이에요","${clockText(s.highRiskStartedAt)} 시작"){SLButton("고위험 작업 끝내기",{onSheet("high-risk")},secondary=true)}
  // [시안] 안전 상태 표지판: 초록 판에 흰 글자. 판 색이 이미 "켜짐"을 말하므로 상태 알약은 뺐다.
  2->SafetySign("움직임 감시 켜짐","폰은 주머니에 넣어 두세요","화면이 꺼져 있어도 움직임을 지켜봐요.")
  else->SLCard(color=PaleAmber){Text("움직임 감시가 꺼져 있어요",fontSize=21.sp,fontWeight=FontWeight.Bold,color=Ink);Text("켜면 강한 충격 뒤 움직임이 줄었을 때 본인 확인을 요청해요. 사고로 단정하지 않아요.",fontSize=15.sp,lineHeight=23.sp,color=Ink);SLButton("감시 켜기",{onMonitoring(true)},icon="activity")}
 }}
 val next=s.prompts.firstOrNull{it.state=="scheduled"}
 WorkSummary(s,next,now)
 // 12/12 개편(DESIGN.md 14.1): 카드마다 버튼을 달지 않고 "작업 중에 할 수 있는 일" 한 목록의 줄로 모은다. 맨 위 표지판이 화면의 중심이다.
 val remaining=s.checkCount<3||(!s.peerChecked&&!s.peerUnavailable())
 val more=listOfNotNull(
  if(remaining)Triple("남은 작업 전 확인",listOfNotNull("3가지 확인 ${s.checkCount}/3",s.checkIssueText(),when{s.peerUnavailable()->null;s.waitingForBuddyPhoto()->"동료 촬영 대기";else->"동료 "+peerLabel(s.peerStatus)}).joinToString(" · "),if(s.checkCount<3)"checklist" else "peer") else null,
  // 2-5 비계·사다리·개구부 작업은 종류와 시작 시각을 남긴다.
  if(s.highRiskTask==null)Triple("고위험 작업 시작","비계·사다리·개구부 작업이면 종류와 시작 시각을 남겨요","high-risk") else null,
  // 2-4 지금 하는 작업을 말로 남긴다. 녹음은 이 폰에만 저장한다.
  if(Features.TASK_VOICE)Triple("말로 작업 남기기","녹음은 이 폰에만 저장돼요","task-voice") else null)
 if(more.isNotEmpty()){
  Text("작업 중에 할 수 있는 일",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink,modifier=Modifier.padding(top=6.dp))
  SLCard{more.forEachIndexed{i,(title,detail,route)->if(i>0)HorizontalDivider(color=Line);TaskRow(title,detail,false,{onSheet(route)})}}
 }
 if(s.highRiskTask!=null&&!s.monitoring)SLCard(color=PaleAmber){Text("고위험 작업 중이지만 움직임 감시가 꺼져 있어요.",fontSize=15.sp,color=Amber);SLButton("고위험 작업 끝내기",{onSheet("high-risk")},secondary=true)}
 SLCard{SettingSwitch("움직임 감시",s.monitoring,onMonitoring);HorizontalDivider(color=Line);Row(Modifier.fillMaxWidth().clickable{onSheet("carried")}.heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically){Text("기기 휴대 상태",Modifier.weight(1f),fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=Ink);SLPill(when(s.deviceState){"carried"->"휴대 중";"not_carried"->"미휴대";else->"확인 안 됨"},amber=!s.carried,fact=s.carried)}}
 SLButton("퇴근하기",{onSheet("checkout")},secondary=true,icon="logout")
}

// 퇴근 기록 필요(와이어프레임 7장). 출근 24시간이 지나면 서버가 이 근무를 동료 호출에서 뺀다.
// 지금 일하는 중이면 퇴근한 뒤 다시 출근해야 다시 호출 대상이 된다. 주 버튼은 TodayAction의 퇴근하기.
@Composable private fun TodayStaleShift(s:WorkerState,now:()->Long){
 SLCard(color=PaleAmber){
  Text("퇴근 기록이 필요해요",fontSize=HeadSize,lineHeight=HeadLine,fontWeight=FontWeight.Bold,color=Ink)
  Text("출근한 지 24시간이 지나 동료 호출에서 빠졌어요. 지금 일하는 중이면 퇴근한 뒤 다시 출근해 주세요.",fontSize=15.sp,lineHeight=23.sp,color=Ink)
  DetailRow("출근 시각",dayClockText(s.currentShift?.start))
 }
 WorkSummary(s,null,now)
}

// 퇴근 후
@Composable private fun TodayAfterWork(s:WorkerState,onSheet:(String)->Unit){
 val shift=s.todayShift!!
 val end=shift.end?:shift.start
 val multiDay=multiDayShift(shift.start,end)
 PageHeading(dateLabel(),if(multiDay)"퇴근을 기록했어요" else "오늘도 수고했어요")
 SLCard{
  Text(shiftSpanText(shift.start,end),fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
  Text(durationText(shift.start,end),fontSize=30.sp,fontWeight=FontWeight.Bold,color=Ink)
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Text(wageLabel(multiDay),fontSize=14.sp,color=Muted);Text(if(shift.wageKnown)"${moneyText(shift.wage)}원" else "미입력",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Ink)}
  Text("실제 지급액과 다를 수 있어요.",fontSize=14.sp,color=Muted)
 }
 if(Features.SAFETY_TEMPERATURE)remember(s.work,s.events){safetyTemperature(s.work,s.events)}.todayGain.takeIf{it>0}?.let{SLPill("오늘 안전 온도 +%.1f°C".format(java.util.Locale.ROOT,it),brand=true)}
 s.calls.filter{it.status=="closed"}.take(3).forEach{CallSummary(it,s.uid){onSheet("call:${it.id}")}}
 SLCard{if(s.events.isEmpty())EmptyState("records","오늘 남은 기록이 없어요","출근과 안전 확인이 여기에 쌓여요.")else s.events.take(4).forEach{EventRow(it,s.preview)}}
}

fun callStatus(c:WorkerCall,uid:String)=if(c.serverStatus=="unanswered")"수락자 없음" else if(c.status=="closed")(if(c.closedWithoutResponder)"반장 확인 종료" else "안전 확인 완료") else if(c.status=="accepted")"현장 확인 진행 중" else if(c.stage=="self")"본인 응답 대기" else if(c.isSubject(uid))"동료 응답 대기" else "동료 확인 요청"
@Composable fun CallSummary(c:WorkerCall,uid:String,onClick:()->Unit){Surface(Modifier.fillMaxWidth().clickable(onClick=onClick),color=if(c.status=="closed")Color.White else PaleAmber,shape=SignShape,border=if(c.status=="closed")BorderStroke(1.dp,Line) else null){
 Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
  SLIcon(if(c.status=="closed")"shield" else "bell",tint=if(c.status=="closed")Ok else Amber)
  Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){Text(callStatus(c,uid),fontSize=15.sp,fontWeight=FontWeight.Bold,color=if(c.status=="closed")Ok else Amber);Text(listOf(c.createdAt.takeIf{it>0}?.let{whenText(it)},if(c.isSubject(uid))"내 호출" else "${c.subjectName} 님",c.zone).filterNotNull().filter{it.isNotBlank()}.joinToString(" · "),fontSize=13.sp,color=Muted)};SLIcon("chevron",Modifier.size(17.dp),Muted)
 }
}}

@Composable fun EventRow(e:WorkerEvent,preview:Boolean){Row(Modifier.fillMaxWidth().padding(vertical=5.dp),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(12.dp)){
 EvidenceMark(e.estimate)
 Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){Text(e.title,fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);if(e.detail.isNotBlank())Text(e.detail,fontSize=14.sp,lineHeight=21.sp,color=Muted);SLPill(if(e.estimate)"시스템이 추정" else "사람이 확인",amber=e.estimate,fact=!e.estimate,estimate=e.estimate)};Text(clockText(e.time),fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
}}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun ReportPage(s:WorkerState,busy:Boolean,actions:WorkerActions,onSubmit:(String,String,String,String,Boolean,String?,()->Unit)->Unit,onSheet:(String)->Unit,onMore:()->Unit={},d:ReportDraft=rememberReportDraft(s.zone),pinned:Boolean=false){
 // 신고가 하나도 없으면 빈 현황판 대신 신고 화면부터 보인다(12/10). 사람이 탭을 고르면 그 뒤로는 그 탭을 지킨다.
 val tab=d.tab(s);val setTab={t:Int->d.picked=t}
 OnCameraResult(actions,"risk_before","new"){d.photo=it.path}
 // 4-1 위험 신고(12/12 개편, DESIGN.md 14.1): 종류 → 사진 → 위치를 한 화면에 하나씩 묻는다. 고른 값은 단계를 오가고 탭을 옮겨도 남는다.
 val step=d.step
 // 폰의 뒤로 버튼은 앞 단계로 간다. 첫 단계에서는 탭 이동 규칙을 따른다.
 BackHandler(enabled=tab==0&&step>0){d.step--}
 if(tab==1)ScreenTitle("현장 위험 현황")
 if(tab==0){
  StepProgress(3,step,listOf("종류","사진","위치")[step])
  val reduce=reduceMotion()
  AnimatedContent(step,Modifier.fillMaxWidth(),transitionSpec={if(reduce)EnterTransition.None togetherWith ExitTransition.None else{val dir=if(targetState>initialState)1 else -1;(slideInHorizontally(tween(Motion.PAGE,easing=EaseOut)){dir*it/10}+fadeIn(tween(Motion.PAGE,easing=EaseOut)))togetherWith(slideOutHorizontally(tween(Motion.EXIT)){-dir*it/10}+fadeOut(tween(Motion.EXIT)))}},label="report-step"){i->
   Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)){when(i){
    0->{ScreenHead("발견한 위험을 알려 주세요")
     val kinds=listOf("추락","넘어짐","충돌","감전","기타")
     Column(Modifier.selectableGroup(),verticalArrangement=Arrangement.spacedBy(8.dp)){kinds.chunked(2).forEach{pair->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){pair.forEach{k->KindTile(k,d.category==k,Modifier.weight(1f)){d.category=k}};if(pair.size==1)Spacer(Modifier.weight(1f))}}}
     VoiceReportButton{spoken->val heard=parseRiskSpeech(spoken);d.category=heard.category;heard.zone?.let{d.zone=it};d.note=heard.note}}
    1->{ScreenHead("위험한 곳을 찍어 주세요")
     PhotoCapture(d.photo,"위험 요소를 찍어요","사람이 아니라 위험한 곳만 찍어요"){actions.capture("risk_before","new")}
     if(d.photo==null)Text("찍기 어려우면 사진 없이 보내도 돼요.",fontSize=15.sp,lineHeight=22.sp,color=Muted)}
    else->{ScreenHead("어디인지 알려 주세요")
     SLField("위치",d.zone,{d.zone=it},"예: 101동 1층 동측 개구부")
     if(d.note.isNotBlank())SLField("들은 내용 · 고칠 게 있으면 고쳐 주세요",d.note,{d.note=it},singleLine=false)
     SLCard{SettingSwitch("이름 숨기기",d.anonymous,{d.anonymous=it},detail="사업주에게 신고자가 보이지 않아요")}}
   }}}
  // 앱에서는 다음·보내기 버튼을 화면 아래에 고정한다(WorkerApp). 미리보기·시험에서는 여기 그린다.
  if(!pinned)ReportActions(d,busy,onSubmit)
  GhostButton(if(s.risks.isEmpty())"현장 위험 현황 보기" else "현장 위험 현황으로 돌아가기",{setTab(1)})
 }else{
  FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){val count={status:String->s.riskCounts[status]?:s.risks.count{it.status==status}};// [시안] 개수는 요약이라 색판 대신 숫자로만 보인다. 색판은 각 신고의 상태에만 쓴다.
   listOf("미조치" to count("open"),"재확인 대기" to count("resolved"),"완료" to count("verified")).forEach{(label,n)->Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)){Text(label,fontSize=15.sp,color=Muted);Text("$n",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink)}}}
  if(s.risks.isEmpty())SLCard{EmptyState("shield","아직 등록된 위험이 없어요","발견한 위험을 사진으로 알려 주세요.")}
  s.risks.forEach{risk->SLCard(modifier=Modifier.clickable{onSheet("risk:${risk.id}")}){// [시안] 제목에 이미 있는 종류·위치는 다시 쓰지 않는다.
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){SLPill(riskStatusLabel(risk),amber=risk.status=="open",brand=risk.status=="resolved");if(!risk.title.contains(risk.category))Text(risk.category,fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)};if(risk.askedToFix(s.uid))SLPill("나에게 조치 요청",brand=true);Text(risk.title,fontSize=18.sp,fontWeight=FontWeight.Bold,color=Ink);Text(listOfNotNull(risk.zone.takeIf{!risk.title.contains(it)},"${clockText(risk.time)} 신고").joinToString(" · "),fontSize=14.sp,color=Muted)}}
  if(s.nextRisks!=null)SLButton("신고 더 보기",onMore,enabled=!busy,secondary=true)
  Text("신고한 사람 이름은 보이지 않아요.",fontSize=14.sp,color=Muted)
  SLButton("새 신고",{setTab(0)},icon="plus")
 }
}

/** 4-1 신고 단계의 값. 본문과 아래 고정 버튼이 같이 본다. 탭을 옮겨도 남는다(DESIGN.md 14.1). */
class ReportDraft(zone:String){
 var picked by mutableStateOf<Int?>(null)
 var step by mutableIntStateOf(0)
 // 종류는 처음에 고르지 않는다(12/10). "추락"이 미리 골라져 있으면 사진만 찍고 보낸 감전·충돌도 추락으로 쌓인다.
 var title by mutableStateOf("");var zone by mutableStateOf(zone);var category by mutableStateOf("");var note by mutableStateOf("");var anonymous by mutableStateOf(true);var photo by mutableStateOf<String?>(null)
 fun tab(s:WorkerState)=picked?:reportStartTab(s)
}
@Composable fun rememberReportDraft(zone:String)=remember{ReportDraft(zone)}
/** 4-1 아래 버튼 줄. 고르기 전에는 이유를 쓰고, 둘째 단계부터 왼쪽에 이전. */
@Composable fun ReportActions(d:ReportDraft,busy:Boolean,onSubmit:(String,String,String,String,Boolean,String?,()->Unit)->Unit){
 val step=d.step;val last=step==2
 val label=when{busy->"신고를 저장하고 있어요…";step==0&&d.category.isBlank()->"종류를 골라 주세요";step==1&&d.photo==null->"사진 없이 다음";!last->"다음";d.zone.isBlank()->"위치를 적어 주세요";else->"신고 보내기"}
 Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
  if(step>0)SLButton("이전",{d.step--},Modifier.weight(0.34f),secondary=true)
  SLButton(label,{if(last)onSubmit(d.title,d.zone,d.category,d.note,d.anonymous,d.photo){d.title="";d.note="";d.photo=null;d.category="";d.step=0;d.picked=1} else d.step++},Modifier.weight(1f),enabled=!busy&&d.category.isNotBlank()&&(!last||d.zone.isNotBlank()),icon=if(last&&d.zone.isNotBlank())"arrow" else null,secondary=step==1&&d.photo==null)}
}
/** 단계 화면 위 진행 막대와 "n / 전체 · 이름"(DESIGN.md 14.1). 이름이 바뀌면 TalkBack이 읽어 준다. */
@Composable internal fun StepProgress(total:Int,step:Int,name:String){Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
 Row(Modifier.fillMaxWidth().semantics{contentDescription="${total}단계 중 ${step+1}단계"},horizontalArrangement=Arrangement.spacedBy(6.dp)){repeat(total){i->Box(Modifier.weight(1f).height(4.dp).background(tone(if(i<=step)Brand else Line),RoundedCornerShape(2.dp)))}}
 Text("${step+1} / $total · $name",Modifier.semantics{liveRegion=LiveRegionMode.Polite},fontSize=15.sp,fontWeight=FontWeight.Bold,color=Brand)}}
/** 신고 종류 칸. 장갑 낀 손으로 누르게 64dp, 두 칸씩. 고르면 대표색 판 + 체크. */
@Composable private fun KindTile(label:String,on:Boolean,modifier:Modifier,onPick:()->Unit){Row(modifier.heightIn(min=64.dp).background(tone(if(on)Brand else Color.White),SignShape).border(1.5.dp,tone(if(on)Brand else OptionLine),SignShape).selectable(on,role=Role.RadioButton,onClick=onPick).padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
 SLIcon("check",Modifier.size(20.dp),if(on)Color.White else Color.Transparent);Text(label,fontSize=18.sp,fontWeight=FontWeight.Bold,color=tone(if(on)Color.White else Ink))}}
private fun riskStatusLabel(risk:WorkerRisk)=when(risk.status){"verified"->"재확인 완료";"resolved"->"재확인 대기";else->{val minutes=((System.currentTimeMillis()-risk.time)/60000).coerceAtLeast(0);"미조치 · ${if(minutes<60)"${minutes}분" else if(minutes<1440)"${minutes/60}시간" else "${minutes/1440}일"}째"}}

@Composable fun ChoiceTabs(labels:List<String>,selected:Int,onSelect:(Int)->Unit){Row(Modifier.fillMaxWidth().background(NeutralFill,SignShape).padding(4.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){labels.forEachIndexed{i,label->Box(Modifier.weight(1f).background(tone(if(selected==i)Color.White else NeutralFill),SignShape).selectable(selected==i,role=Role.Tab){onSelect(i)}.padding(vertical=12.dp),contentAlignment=Alignment.Center){Text(label,fontSize=15.sp,fontWeight=FontWeight.Bold,color=tone(if(selected==i)Ink else Muted))}}}}

// 안전 타임라인은 고른 날의 기록만 불러온다. 어제 기록을 오늘 것으로 읽지 않게 제목에 그 날짜를 쓴다.
internal fun timelineTitle(day:String,today:String=todayKey()):String{
 if(day==today)return "오늘의 기록"
 val d=LocalDate.parse(day)
 return (if(d.year!=LocalDate.parse(today).year)"${d.year}년 " else "")+"${d.monthValue}월 ${d.dayOfMonth}일의 기록"
}

@Composable fun RecordsPage(s:WorkerState,onExport:()->Unit,onSheet:(String)->Unit,onMonth:(String)->Unit={},onDay:(String)->Unit={},onMore:()->Unit={},openTimeline:Boolean=false){
 var tab by rememberSaveable(openTimeline){mutableIntStateOf(if(openTimeline)1 else 0)};var month by rememberSaveable{mutableStateOf(todayKey().take(7))};var selectedDay by rememberSaveable{mutableStateOf(todayKey())}
 LaunchedEffect(month){onMonth(month)}
 LaunchedEffect(selectedDay){onDay(selectedDay)}
 val yearMonth=YearMonth.parse(month);val entries=s.work.filter{it.day.startsWith(month)};val noWage=entries.isNotEmpty()&&entries.none{it.wageKnown}
 ScreenTitle(if(tab==0)"내 근로 기록" else timelineTitle(selectedDay))
 ChoiceTabs(listOf("근로 기록","안전 타임라인"),tab){tab=it}
 if(tab==0){
  // 12/12 개편(DESIGN.md 14.1): 숫자 칸 두 개 대신 이달을 한 문장으로 말한다. 화면에서 가장 먼저 읽히는 것.
  val days=entries.distinctBy{it.day}.size;val minutes=entries.sumOf{e->e.end?.let{((it-e.start)/60000).coerceAtLeast(0)}?:0L}
  SLCard{
   if(s.preview)Row{SLPill("체험 기록 포함",amber=true)}
   Text(if(days==0)"${yearMonth.monthValue}월에는 아직 일한 기록이 없어요" else "${yearMonth.monthValue}월에 ${days}일, ${hoursText(minutes)} 일했어요",fontSize=HeadSize,lineHeight=HeadLine,fontWeight=FontWeight.Bold,color=Ink,letterSpacing=(-.4).sp)
   HorizontalDivider(color=Line)
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("예상 일당 합계",Modifier.weight(1f),fontSize=15.sp,color=Muted)
    // 일당을 한 번도 적지 않았으면 "0원"이 받을 돈이 없다는 말로 읽힌다. 숫자 대신 바로 적을 수 있게 한다(12/10).
    if(noWage)Text("일당 적기 ›",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Brand,modifier=Modifier.clickable{onSheet("profile")}.padding(vertical=12.dp))
    else Text("${moneyText(entries.sumOf{it.wage})}원",fontSize=20.sp,fontWeight=FontWeight.Bold,color=Ink)}
   if(noWage)Text("일당은 출근할 때 기록돼요. 지금 적으면 다음 출근부터 합계에 들어가요.",fontSize=14.sp,lineHeight=21.sp,color=Muted) else if(entries.any{!it.wageKnown})Text("일당 미입력 ${entries.count{!it.wageKnown}}건은 합계에서 제외",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Amber)
   Text("예상 금액은 실제 지급액·법정 수당과 다를 수 있어요.",fontSize=14.sp,lineHeight=21.sp,color=Muted)}
  SLCard {
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("${yearMonth.year}년 ${yearMonth.monthValue}월",Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink);IconButton({month=yearMonth.minusMonths(1).toString();selectedDay=YearMonth.parse(month).atDay(1).toString()}){SLIcon("back",Modifier.size(17.dp),Muted,description="이전 달")};IconButton({month=yearMonth.plusMonths(1).toString();selectedDay=YearMonth.parse(month).atDay(1).toString()}){SLIcon("chevron",Modifier.size(17.dp),Muted,description="다음 달")}}
   Row(Modifier.fillMaxWidth()){listOf("일","월","화","수","목","금","토").forEachIndexed{i,label->Text(label,Modifier.weight(1f),fontSize=13.sp,textAlign=TextAlign.Center,color=Muted)}}
   val offset=yearMonth.atDay(1).dayOfWeek.value%7;val cells=((offset+yearMonth.lengthOfMonth()+6)/7)*7
   repeat(cells/7){week->Row(Modifier.fillMaxWidth()){repeat(7){dow->val day=week*7+dow-offset+1;val date=if(day in 1..yearMonth.lengthOfMonth())yearMonth.atDay(day).toString()else null;val worked=entries.any{it.day==date};Box(Modifier.weight(1f).height(42.dp),contentAlignment=Alignment.Center){if(date!=null)Box(Modifier.size(38.dp).background(if(date==selectedDay)Brand else if(worked)OkSoft else Color.Transparent,TagShape).clickable{selectedDay=date},contentAlignment=Alignment.Center){Text("$day",fontSize=14.sp,fontWeight=if(worked||date==selectedDay)FontWeight.Bold else FontWeight.Normal,color=if(date==selectedDay)Color.White else if(worked)Ok else Ink)}}}}}
   HorizontalDivider(color=Line);Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){Box(Modifier.size(12.dp).background(OkSoft,TagShape).border(1.5.dp,Ok,TagShape));Text("근로 기록이 있는 날",fontSize=13.sp,color=Muted)}
  }
  SectionHeading("${LocalDate.parse(selectedDay).monthValue}월 ${LocalDate.parse(selectedDay).dayOfMonth}일의 기록")
  val day=entries.firstOrNull{it.day==selectedDay}
  SLCard {if(day==null)EmptyState("calendar","이 날짜의 근로 기록이 없어요","출근과 퇴근을 기록하면 여기에서 확인할 수 있어요.")else{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(day.site.ifBlank{s.site},Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.Bold,color=Ink);SLPill(if(day.sample)"체험 자료" else if(day.end==null)"근무 중" else "기록 완료",neutral=day.sample)};DetailRow("작업 구역",day.zone.ifBlank{"미입력"});DetailRow("출근 / 퇴근","${clockText(day.start)}  /  ${clockText(day.end)}");DetailRow("예상 일당",if(day.wageKnown)"${moneyText(day.wage)}원" else "미입력")}}
  if(day!=null)SLButton("선택한 날의 안전 기록",{tab=1},secondary=true)
  SLButton("기록 내보내기",onExport,icon="download")
 }else{
  TimelineLegend()
  // 위가 이른 기록이므로 더 이른 기록을 불러오는 버튼도 위에 둔다(8편).
  if(s.nextTimeline!=null)SLButton("이전 기록 더 보기",onMore,secondary=true)
  val rows=s.events.filter{!s.preview||java.time.Instant.ofEpochMilli(it.time).atZone(koreaZone).toLocalDate().toString()==selectedDay}.sortedBy{it.time}
  if(rows.isEmpty())SLCard{EmptyState("records","아직 확인 기록이 없어요","출근과 점검, 동료 확인부터 시작해 보세요.")}
  else FlatBox{rows.forEach{entry->TimelineRow(clockText(entry.time),entry.title,entry.detail.ifBlank{null},estimate=entry.estimate,onClick={onSheet("event:${entry.id}")})}}
  if(s.preview&&s.events.size>1&&s.events.all{it.hash.isNotBlank()})Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){Text("기록 변경 탐지",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted);if(chainIntact(s.events))SLPill("변경 없음",fact=true)else SLPill("변경 의심",amber=true)}
  Text("기록은 사업주가 지울 수 없어요. 잘못된 내용은 정정 기록으로만 고칠 수 있어요.",fontSize=14.sp,lineHeight=22.sp,color=Muted)
  SLButton("내 근로 기록 보기",{tab=0})
  GhostButton("정정 요청 확인",{onSheet("corrections")})
 }
}

@Composable fun ProfilePage(s:WorkerState,onSheet:(String)->Unit,onSettings:()->Unit){
 ScreenTitle("내 정보")
 SLCard {Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){Avatar(s.name,52);Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){Text(s.name,fontSize=21.sp,fontWeight=FontWeight.Bold,color=Ink);Text(listOf(s.job,s.zone).filter{it.isNotBlank()}.joinToString(" · "),fontSize=14.sp,lineHeight=20.sp,color=Muted);if(s.preview)Row{SLPill("체험 모드",amber=true)}}};if(Features.SAFETY_TEMPERATURE)TemperatureSummary(remember(s.work,s.events){safetyTemperature(s.work,s.events)}){onSheet("temperature")}}
 SLCard {MenuRow("person","내 작업 정보","직종 · 작업 구역 · 예상 일당"){onSheet("profile")};HorizontalDivider(color=Line);MenuRow("link",if(s.preview)"실제 현장 연결하기" else "나의 현장",if(s.preview)"관리자의 참여 코드로 시작하세요" else "${s.site} · ${s.code}"){onSheet(if(s.preview)"connect" else "site")};HorizontalDivider(color=Line);MenuRow("bell","알림 설정","긴급 호출을 놓치지 않도록"){onSettings()};HorizontalDivider(color=Line);MenuRow("shield","기록과 개인정보","수집하는 정보와 내 열람 권한"){onSheet("privacy")};if(Features.TASK_VOICE){HorizontalDivider(color=Line);MenuRow("mic","내 작업 음성 기록","이 폰에만 있는 녹음 · 나만 들을 수 있어요"){onSheet("task-voices")}};HorizontalDivider(color=Line);MenuRow("info","안전 감지 이용 안내","휴대 위치 · 감지의 한계"){onSheet("guide")}}
 if(s.preview){SectionHeading("앱 체험 도구");SLCard {Text("실제 센서 감시와 앱의 확인 흐름을 시험할 수 있어요. 아래 시험 신호는 다른 사람에게 알리지 않아요.",fontSize=14.sp,lineHeight=22.sp,color=Muted);MenuRow("activity","본인 확인 알림 체험","15초 응답 대기와 무응답 흐름"){onSheet("simulate-self")};HorizontalDivider(color=Line);MenuRow("people","동료 현장 확인 체험","수락 → 도착 → 상태 확인 → 마무리"){onSheet("simulate-peer")};if(Features.BREAK_CHECK_INS){HorizontalDivider(color=Line);MenuRow("clock","작업 중 안전 확인 체험","휴식 복귀 때 한 번 묻는 화면"){onSheet("simulate-checkin")}};TextButton({onSheet("reset")}){Text("체험 기록 초기화",fontSize=14.sp,color=Muted)}}}
 else SLCard {MenuRow("logout","연결을 종료하고 체험 모드로","지금까지의 기록은 지워지지 않아요"){onSheet("disconnect")}}
 if(BuildConfig.DEBUG){SectionHeading("개발용");SLCard {MenuRow("activity","감지 시험 기록","충격 앞뒤 센서 기록 · 정답 붙이기 · 내보내기"){onSheet("traces")}}}
 Text("내 기록의 주인은 나예요.",Modifier.fillMaxWidth(),fontSize=14.sp,color=Muted,textAlign=TextAlign.Center)
}

@Preview(name="작업자 · 오늘",showBackground=true,widthDp=411,heightDp=1000)
@Composable fun HomeDesignPreview(){WorkerTheme{Column(Modifier.background(CanvasColor).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){HomePage(WorkerState.preview())}}}

@Preview(name="작업자 · 근로 기록",showBackground=true,widthDp=411,heightDp=1000)
@Composable fun RecordsDesignPreview(){WorkerTheme{Column(Modifier.background(CanvasColor).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){RecordsPage(WorkerState.preview(),{}, {})}}}

/** 위험 신고 탭의 첫 화면. 현장에 신고가 하나도 없으면 0/0/0 현황판 대신 신고 화면부터(12/10). */
internal fun reportStartTab(s:WorkerState)=if(s.risks.isEmpty()&&s.riskCounts.values.sum()==0)0 else 1

/** 종 알림 목록 한 줄. 시간순으로 섞어 오늘·이전으로 나누려고 요청과 호출을 같은 모양으로 둔다. */
internal sealed interface RequestItem{val time:Long}
internal data class PromptItem(val prompt:WorkPrompt):RequestItem{override val time get()=prompt.dueAt}
internal data class CallItem(val call:WorkerCall):RequestItem{override val time get()=call.createdAt}
internal data class RequestGroups(val now:List<RequestItem>,val today:List<RequestItem>,val earlier:List<RequestItem>){val empty get()=now.isEmpty()&&today.isEmpty()&&earlier.isEmpty()}

/**
 * 종 알림 목록 묶음(12/10). 지금 답해야 할 것(대기 중인 확인 요청, 끝나지 않은 호출)을 맨 위에 두고,
 * 끝난 호출과 응답 없이 만료된 요청은 오늘·이전으로 나눠 최근 것부터 보인다.
 */
internal fun requestGroups(prompts:List<WorkPrompt>,calls:List<WorkerCall>,today:java.time.LocalDate=java.time.LocalDate.now(koreaZone)):RequestGroups{
 val now=prompts.filter{it.state=="pending"}.map(::PromptItem)+calls.filter{it.status!="closed"}.map(::CallItem)
 val past=(calls.filter{it.status=="closed"}.map(::CallItem)+prompts.filter{it.state=="unverified"}.map(::PromptItem)).sortedByDescending{it.time}
 val (todays,earlier)=past.partition{isToday(it.time,today)}
 return RequestGroups(now,todays,earlier)
}

@Composable fun RequestsList(s:WorkerState,onPrompt:(String)->Unit,onCall:(WorkerCall)->Unit){
 val groups=requestGroups(s.prompts,s.calls)
 if(groups.empty){EmptyState("bell","새로운 안전 확인 요청이 없어요","요청이 오면 휴대폰 알림과 이 화면에 표시돼요.");return}
 @Composable fun item(i:RequestItem)=when(i){
  is PromptItem->MenuRow("shield",if(i.prompt.state=="pending")"안전 상태 확인 요청" else "응답 없이 만료된 요청",whenText(i.prompt.dueAt)){onPrompt(i.prompt.id)}
  is CallItem->CallSummary(i.call,s.uid){onCall(i.call)}
 }
 groups.now.forEach{item(it)}
 if(groups.today.isNotEmpty()){Text("오늘",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted);groups.today.forEach{item(it)}}
 if(groups.earlier.isNotEmpty()){Text("이전",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted);groups.earlier.forEach{item(it)}}
}
