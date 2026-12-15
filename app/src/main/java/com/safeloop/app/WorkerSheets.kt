package com.safeloop.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val WarnInk=Color(0xFF5E3A00)

// 1-3 작업 전 3가지(12/12 개편, DESIGN.md 13장). 한 화면에 질문 하나만 묻는다.
// 세 답은 마지막 질문에서 한 번에 저장한다. 서버 요청 형식은 바뀌지 않는다.
// 고른 값과 지금 질문은 아래 고정 버튼과 함께 쓰므로 WorkerApp에서 가진다.
class ChecklistDraft(initial:List<String>){
 var values by mutableStateOf(initial)
 /** 지금 보이는 질문(0~2). 다시 열면 아직 답하지 않은 첫 질문부터 보인다. */
 var step by mutableIntStateOf(initial.indexOfFirst{it.isBlank()}.coerceAtLeast(0))
 fun pick(index:Int,value:String){values=values.mapIndexed{i,old->if(i==index)value else old}}
}
@Composable fun rememberChecklist(checks:List<String>)=remember(checks){ChecklistDraft(checks)}
internal class CheckQuestion(val short:String,val title:String,val look:String)
internal val checkQuestions=listOf(
 CheckQuestion("추락 위험 구역","오늘 일하는 곳의 추락 위험 구역을 확인했나요?","안전대 걸 곳과 출입 금지 표시를 봐 주세요."),
 CheckQuestion("바닥·개구부·난간","바닥과 개구부, 안전난간은 괜찮은가요?","덮개 없는 구멍, 빠진 난간, 걸려 넘어질 자재가 있는지 봐 주세요."),
 CheckQuestion("보호구","안전모·턱끈·안전대를 제대로 착용했나요?","턱끈을 채우고 안전대 고리를 걸 수 있는지 봐 주세요."))
/** 기록에 남는 값 to 화면에 보이는 답. 기록 값(확인·개선 필요·모름)은 서버·관리자 화면과 같다. */
internal val checkAnswers=listOf("확인" to "확인했어요","개선 필요" to "고쳐야 해요","모름" to "잘 모르겠어요")

@Composable fun ChecklistSheet(draft:ChecklistDraft){
 val reduce=reduceMotion()
 val step=draft.step
 // 폰의 뒤로 버튼은 이전 질문으로 간다. 첫 질문에서만 시트를 닫는다(DESIGN.md 14.1).
 BackHandler(enabled=step>0){draft.step--}
 Row(Modifier.fillMaxWidth().semantics{contentDescription="3개 중 ${step+1}번째 질문"},horizontalArrangement=Arrangement.spacedBy(4.dp)){repeat(3){i->Box(Modifier.weight(1f).height(4.dp).background(tone(if(i<=step)Brand else Line)))}}
 // 다음 질문은 오른쪽에서, 이전 질문은 왼쪽에서 들어온다(DESIGN.md 7장). 움직임 줄이기를 켜면 바로 바뀐다.
 AnimatedContent(step,Modifier.fillMaxWidth(),transitionSpec={
  if(reduce)EnterTransition.None togetherWith ExitTransition.None
  else{val dir=if(targetState>initialState)1 else -1
   (slideInHorizontally(tween(Motion.PAGE,easing=EaseOut)){dir*it/10}+fadeIn(tween(Motion.PAGE,easing=EaseOut))) togetherWith (slideOutHorizontally(tween(Motion.EXIT)){-dir*it/10}+fadeOut(tween(Motion.EXIT)))}
 },label="check-step"){i->
  val q=checkQuestions[i]
  Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
   // 질문이 바뀌면 TalkBack이 번호와 이름을 읽어 준다(14.3).
   Text("${i+1} / 3 · ${q.short}",Modifier.semantics{liveRegion=LiveRegionMode.Polite},fontSize=15.sp,fontWeight=FontWeight.Bold,color=Brand)
   Text(q.title,fontSize=23.sp,lineHeight=31.sp,fontWeight=FontWeight.Bold,color=Ink,letterSpacing=(-.4).sp)
   Text(q.look,fontSize=15.sp,lineHeight=22.sp,color=Muted)
   // 작은 폰(360x640)에서도 스크롤 없이 세 답이 다 보이게 한 줄에 나란히 둔다.
   Row(Modifier.fillMaxWidth().padding(top=4.dp).height(IntrinsicSize.Min).selectableGroup(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
    checkAnswers.forEach{(value,label)->CheckAnswer(label,value,draft.values[i]==value,Modifier.weight(1f).fillMaxHeight()){draft.pick(i,value)}}
   }
   // '모름'을 편하게 고르게 하는 안내(12/10)는 첫 질문에만, 답 바로 아래에 둔다. 위에 두면 360x640 폰에서 답이 아래 버튼에 가려졌다(12/12).
   if(i==0&&draft.values[i]!="개선 필요")SmallNote("잘 모르면 '잘 모르겠어요'를 고르세요. 반장님께 확인 요청이 가고, 불이익은 없어요.")
   if(draft.values[i]=="개선 필요")SmallNote("고친 뒤에 일을 시작해 주세요.",amber=true)
  }
 }
}
// 장갑 낀 손으로 누르므로 칸을 크게(높이 72 이상) 둔다. 답마다 색에 뜻이 있다(확인=초록, 나머지=노랑).
// 12/14: 답마다 고유 표시(확인=체크, 개선 필요=렌치, 모름=물음표)를 늘 보인다. 글을 읽기 전에 모양으로 고른다.
// 고르면 칸 전체가 뜻 색으로 채워진다(빈 칸 → 채운 칸). 글은 한 줄에 맞추고, 넘치면 낱말 단위로 바꾼다.
@Composable private fun CheckAnswer(label:String,value:String,on:Boolean,modifier:Modifier,onPick:()->Unit){
 val ink=tone(if(on&&value=="확인")Color.White else Ink)
 val mark=when(value){"확인"->"check";"개선 필요"->"wrench";else->"question"}
 val markTint=tone(when{on->ink;value=="확인"->Ok;value=="개선 필요"->Amber;else->Muted})
 Column(modifier.heightIn(min=72.dp).background(tone(if(!on)Color.White else if(value=="확인")Ok else WarningYellow),SignShape).border(if(on)0.dp else 1.5.dp,OptionLine,SignShape).selectable(on,role=Role.RadioButton,onClick=onPick).padding(horizontal=8.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(4.dp,Alignment.CenterVertically),horizontalAlignment=Alignment.CenterHorizontally){
  SLIcon(mark,Modifier.size(26.dp),markTint)
  FitText(label,16f,13f,ink,lineHeight=21f)
 }
}
/** 1-3 아래 고정. 꺼진 동안은 왜 못 누르는지 말한다. 둘째 질문부터 왼쪽에 이전 버튼을 나란히 둔다(높이를 늘리지 않게). */
@Composable fun ChecklistActions(draft:ChecklistDraft,busy:Boolean,onSave:(List<String>)->Unit){
 val last=draft.step==checkQuestions.lastIndex
 Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
  if(draft.step>0)SLButton("이전",{draft.step--},Modifier.weight(0.34f),secondary=true)
  SLButton(checklistNextLabel(draft.values,draft.step),{if(last)onSave(draft.values) else draft.step++},Modifier.weight(1f),enabled=!busy&&draft.values[draft.step].isNotBlank()&&(!last||checklistDone(draft.values)==3))
 }
}
internal fun checklistDone(values:List<String>)=values.count{it.isNotBlank()}
internal fun checklistNextLabel(values:List<String>,step:Int)=when{
 values[step].isBlank()->"하나를 골라 주세요"
 step<checkQuestions.lastIndex->"다음"
 checklistDone(values)<3->"앞 질문에 ${3-checklistDone(values)}개 더 답해 주세요"
 else->"저장"
}

// 1-4 안전 동료, 1-6 불일치, 1-7 교차 인증 완료. 촬영은 1-5 앱 카메라에서 한다.
@Composable fun PeerSheet(s:WorkerState,busy:Boolean,actions:WorkerActions,discardPhoto:(String?)->Unit,onDone:()->Unit,onSave:(String,String?,()->Unit)->Unit){var observed by rememberSaveable{mutableStateOf("")};var photo by rememberSaveable{mutableStateOf<String?>(null)}
 val subject=s.buddyAttendanceId ?: if(s.preview)"preview-buddy" else ""
 val ready=!busy&&(s.preview||s.buddyAttendanceId!=null)
 OnCameraResult(actions,"peer_check",subject){result->
  discardPhoto(photo)
  observed=if(result.mismatch)"미착용" else "착용"
  photo=result.path
 }
 val capture={actions.capture("peer_check",subject)}
 val myCheck=s.peerEvidence.firstOrNull{it.checkerId==s.uid}
 // 저장되면 찍은 사진의 저장 화면을 닫고 진행 상태(1-4)로 돌아간다. 같은 화면에 남으면 저장이 안 된 것처럼 보인다(U26).
 val saved={observed="";photo=null}
 when{
  s.peerChecked->PeerDone(s,onDone)
  observed=="착용"&&photo!=null->{
   ScreenHead("이 사진으로 저장할까요?",s.buddyName+" 님의 안전모·턱끈·안전대가 보이면 충분해요.")
   PhotoPreview(reviewPathOf(photo!!))
   NoteText("기록에 저장할 때 얼굴은 자동으로 가려요.")
   PinnedAction{SLButton("사진과 확인 저장",{onSave("착용",photo,saved)},enabled=ready,icon="check");SLButton("다시 찍기",capture,enabled=ready,secondary=true,icon="camera")}
  }
  observed=="미착용"&&s.peerStatus!="mismatch"->{
   ScreenHead("말한 것과 달라 보여요","불일치로 기록하고 고친 뒤 다시 찍어요. 달라 보이는 모습은 사진으로 남기지 않아요.")
   PinnedAction{SLButton("불일치 기록",{onSave("미착용",null){};observed=""},enabled=ready,icon="check");GhostButton("취소",{observed=""})}
  }
  s.peerStatus=="mismatch"->{
   SLPill("불일치 · 개선 필요",amber=true)
   ScreenHead("말한 것과 달라 보여요","고친 뒤에 다시 찍으면 확인이 끝나요.")
   FlatBox{StepRow("1. 보호구를 고쳐요"){SLPill("지금",amber=true)};HorizontalDivider(color=Line);StepRow("2. 다시 찍어요"){SLPill("대기",neutral=true)}}
   NoteText("달라 보이는 모습은 사진으로 남기지 않아요. 기록에는 '불일치 → 조치 완료'만 남아요.")
   PinnedAction{SLButton("고쳤어요, 다시 찍기",capture,enabled=ready,icon="camera")}
  }
  else->{
   val mine=myCheck!=null;val theirs=s.peerEvidence.any{it.checkerId!=s.uid}
   ScreenHead("서로 한 장씩 찍어요","내가 찍고, 동료가 나를 찍으면 확인이 끝나요.")
   SLCard{Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){Avatar(s.buddyName,46);Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){Text(s.buddyName,fontSize=19.sp,fontWeight=FontWeight.Bold,color=Ink);Text("오늘의 안전 동료 · ${s.buddyZone}",fontSize=14.sp,lineHeight=20.sp,color=Muted);Row{SLPill(if(s.waitingForBuddyPhoto())"동료 촬영 대기" else peerLabel(s.peerStatus),amber=true)}}}}
   FlatBox{StepRow("1. 내가 ${s.buddyName} 님을 찍어요"){if(mine)SLPill("완료",fact=true)else SLPill("대기",neutral=true)};HorizontalDivider(color=Line);StepRow("2. ${s.buddyName} 님이 나를 찍어요"){if(theirs)SLPill("완료",fact=true)else SLPill("대기",neutral=true)}}
   NoteText("얼굴은 안 나와도 돼요. 안전모, 턱끈, 안전대가 보이면 충분해요.")
   if(!s.preview&&s.buddyAttendanceId==null)SmallNote("동료가 출근하면 찍을 수 있어요.",amber=true)
   myCheck?.let{SmallNote((if(it.photoId!=null)"${s.buddyName} 님 사진을 저장했어요. " else "${s.buddyName} 님 확인을 저장했어요. ")+if(theirs)"" else "${s.buddyName} 님이 나를 찍으면 확인이 끝나요.")}
   if(mine)PinnedAction{SLButton("작업 화면으로",onDone,secondary=true)}
   else{
    // 12/14: 찍기·사진 없이 확인은 아래 고정 줄. 드문 경우인 "달라 보여요"는 본문 끝에 둔다.
    GhostButton("보호구가 달라 보여요",{observed="미착용"},enabled=ready)
    PinnedAction{SLButton("${s.buddyName} 님 찍기",capture,enabled=ready,icon="camera");SLButton("사진 없이 확인하기",{onSave("착용",null){}},enabled=ready,secondary=true)}
   }
  }
 }
}
@Composable private fun PeerDone(s:WorkerState,onDone:()->Unit){
 SLPill("사람이 확인",fact=true)
 Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){DoneMark();Text("서로 확인했어요",fontSize=HeadSize,fontWeight=FontWeight.Bold,color=Ink);Text("오늘도 안전하게 시작해요.",fontSize=16.sp,color=Muted)}
 FlatCard(buildList{
  s.peerEvidence.forEach{check->add((if(check.checkerId==s.uid)"${s.name} → ${s.buddyName}" else "${s.buddyName} → ${s.name}") to (if(s.preview&&check.checkerId!=s.uid)"체험 예시" else if(check.photoId!=null)"사진" else "진술"))}
  s.peerEvidence.maxOfOrNull{it.checkedAt}?.let{add("확인 시각" to clockText(it))}
  add("위치" to if(s.preview)"현장 안 · 체험 예시" else locationLabel(s.locationStatus))
  add("사진" to if(s.peerStatus=="photo_confirmed")"저장됨" else "없음")
 })
 s.peerEvidence.firstNotNullOfOrNull{it.photo}?.let{PhotoPreview(it)}
 NoteText("사진 없이 확인하면 '진술만 있는 확인'으로 표시돼요. 불이익은 없어요.")
 PinnedAction{SLButton("작업 시작",onDone)}
}

// 2-2 고위험 작업
@Composable fun HighRiskSheet(s:WorkerState,busy:Boolean,onSave:(String?)->Unit){
 var task by remember{mutableStateOf(s.highRiskTask.orEmpty())}
 if(s.highRiskTask==null){
  ScreenHead("고위험 작업을 시작해요")
  Text("어떤 작업이에요?",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
  listOf("scaffold","ladder","opening","aerial_lift").forEach{value->RadioRow(highRiskLabel(value),task==value){task=value}}
  SLCard{Text("고위험 작업 기록",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Text("작업 종류와 시작 시각을 기록하고, 현장에 연결돼 있으면 안전 동료에게 시작과 종료를 알려요.",fontSize=14.sp,lineHeight=22.sp,color=Ink)}
  // 시작·끝 때 "안전하신가요?"를 묻지 않으므로(12월 9일) "확인 요청은 작업 전후에만 와요"는 지웠다.
  NoteText("작업 중에는 폰을 보지 않아도 돼요.")
  PinnedAction{SLButton(if(task.isEmpty())"작업을 골라 주세요" else "고위험 작업 시작",{onSave(task)},enabled=!busy&&task.isNotEmpty())}
 }else{
  ScreenHead("고위험 작업을 끝낼까요?")
  FlatCard(listOf("진행 중" to highRiskLabel(s.highRiskTask),"시작 시각" to clockText(s.highRiskStartedAt)))
  PinnedAction{SLButton("고위험 작업 끝내기",{onSave(null)},enabled=!busy)}
 }
}

// 2-3 체크인 요청
@Composable fun PromptSheet(prompt:WorkPrompt?,busy:Boolean,onAnswer:(String)->Unit){
 if(prompt==null){SmallNote("현재 출근의 확인 요청을 찾을 수 없어요. 이미 끝났거나 연결 중일 수 있어요.");return}
 val reason=when(prompt.kind){"high_risk_start"->"고위험 작업 시작";"high_risk_end"->"고위험 작업 종료";"break_return"->"휴식 복귀";"shift_change"->"교대";else->"작업 중 확인"}
 SLPill("${clockText(prompt.dueAt)} $reason",brand=true)
 SLCard{Text("안전하신가요?",fontSize=30.sp,fontWeight=FontWeight.Bold,color=Ink);Text("$reason 때라 한 번만 물어요.",fontSize=16.sp,lineHeight=25.sp,color=Ink)}
 if(prompt.state=="pending")PinnedAction{SLButton("괜찮아요",{onAnswer("okay")},enabled=!busy,color=Ok,large=true);SLButton("도움이 필요해요",{onAnswer("help_needed")},enabled=!busy,color=Danger)}
 else SmallNote("응답이 없어서 안전 미확인으로 남았어요.",amber=true)
 NoteText("답하지 않으면 사고가 아니라 '안전 미확인'으로 기록돼요.",center=true)
}

// 6-1 알림 설정. 긴급 안전 확인은 끄기 전에 한 번 더 묻고, 꺼져 있으면 계속 알린다(U17).
@Composable fun NotificationSwitches(emergency:Boolean,site:Boolean,busy:Boolean,onChange:(Boolean,Boolean)->Unit){
 var confirmOff by rememberSaveable{mutableStateOf(false)}
 SettingSwitch("긴급 안전 확인",emergency&&!confirmOff,{on->if(on){confirmOff=false;if(!emergency)onChange(true,site)}else confirmOff=true},detail="동료가 응답하지 않을 때 오는 호출",enabled=!busy)
 if(confirmOff)SLCard(color=PaleAmber){
  Text("긴급 안전 확인을 끌까요?",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink)
  Text("끄면 동료가 응답하지 않을 때 오는 호출을 휴대폰 알림으로 받지 못해요. 내 움직임 감시와 119 전화는 그대로예요.",fontSize=14.sp,lineHeight=22.sp,color=WarnInk)
  SLButton("알림 끄기",{confirmOff=false;onChange(false,site)},enabled=!busy,color=Danger)
  SLButton("켜 두기",{confirmOff=false},secondary=true)
 }
 else if(!emergency)SmallNote("긴급 안전 확인이 꺼져 있어요. 동료 호출을 휴대폰 알림으로 받지 못해요.",amber=true)
 SettingSwitch("현장 점검·조치 알림",site,{onChange(emergency,it)},enabled=!busy)
}

// 3-2 응답 완료
@Composable fun AckSheet(call:WorkerCall?,onDone:()->Unit){
 val closed=call?.status=="closed"
 // 연결이 끊겨 이 폰에만 저장한 응답(U6). 보냈다고 말하지 않는다.
 val pending=call?.responsePending==true
 SLPill("사람이 확인",fact=true)
 Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
  DoneMark();Text("괜찮다고 기록했어요",fontSize=HeadSize,fontWeight=FontWeight.Bold,color=Ink)
  Text(when{pending->"연결되지 않아 아직 보내지 못했어요.\n연결되면 바로 보내요. 그 전에 동료 호출이 시작될 수 있어요.";closed->"폰이 흔들린 것으로 남겼어요.\n사진은 필요 없어요.";else->"본인 응답을 남겼어요.\n이미 시작한 동료 호출과 현장 대응은 계속돼요."},fontSize=16.sp,lineHeight=25.sp,color=Muted,textAlign=TextAlign.Center)
 }
 FlatCard(listOf(callStartLabel(call) to clockText(call?.createdAt),"내 응답" to clockText(call?.respondedAt),"기록" to when{pending->"아직 못 보냄";closed->"폰 흔들림";else->"대응 계속"}))
 PinnedAction{SLButton("작업으로 돌아가기",onDone)}
}

// 3-3 ~ 3-7 긴급 대응. 상태마다 화면을 하나만 보여준다.
@Composable fun CallSheet(c:WorkerCall,s:WorkerState,now:Long,busy:Boolean,actions:WorkerActions,onDial:()->Unit,onFailed:()->Unit,wrap:WrapUpChoice=rememberWrapUp(c.id),onRespond:(String,String?)->Unit){
 OnCameraResult(actions,"scene",c.id){wrap.photo=it.path}
 when(c.stageFor(s.uid)){
  CallStage.CLOSED->CallClosed(c,s)
  CallStage.CALLING->CallingPeers(c,s,now,busy,onDial,actions.phone,onFailed,{actions.record(c.id)},onRespond)
  // 반장님처럼 함께 불렸다가 다른 사람이 간 경우에도, 간 사람이 알린 상태를 여기서 본다.
  CallStage.OTHER_RESPONDER->{ScreenHead("다른 동료가 확인 중이에요","본인의 안전을 먼저 확보해 주세요.");FlatCard(listOfNotNull("작업자" to c.subjectName,"위치" to c.zone,c.observation?.let{"간 사람이 본 상태" to observationLabel(it)}))}
  // 3-4 버튼은 시트 아래에 고정한다(IncomingCallActions).
  CallStage.INCOMING->IncomingCall(c,s,now,actions)
  CallStage.GOING->GoingToCall(c,s,busy,actions,onRespond)
  CallStage.ARRIVED->ArrivedAtCall(c,c.foremanIs(s.uid),busy,onDial,onRespond)
  // 3-7 마무리 버튼도 아래에 고정한다(WrapUpCallActions).
  CallStage.WRAP_UP->WrapUpCall(c,c.foremanIs(s.uid),wrap,actions)
 }
}
/** 3-7에서 고른 마무리 사유와 현장 사진. 본문과 아래 고정 버튼이 같은 값을 본다. */
@Stable class WrapUpChoice(reason:String="onsite_action_completed",photo:String?=null){
 var reason by mutableStateOf(reason)
 var photo by mutableStateOf(photo)
}
private val WrapUpSaver=listSaver<WrapUpChoice,String>({listOf(it.reason,it.photo.orEmpty())},{WrapUpChoice(it[0],it[1].ifEmpty{null})})
@Composable fun rememberWrapUp(callId:String)=rememberSaveable(callId,saver=WrapUpSaver){WrapUpChoice()}
@Composable private fun CallingPeers(c:WorkerCall,s:WorkerState,now:Long,busy:Boolean,onDial:()->Unit,onPhone:(String)->Unit,onFailed:()->Unit,onRecord:()->Unit,onRespond:(String,String?)->Unit){
 // 촬영 중임을 알리고 바로 끌 수 있어야 하므로 맨 위에 둔다.
 if(SituationRecorder.active){SLPill("영상 녹화 중 · 소리 없음",danger=true);GhostButton("녹화 끄기",{SituationRecorder.stop()})}
 if(SituationRecorder.skipped==c.id)SmallNote("카메라 권한이 없어 상황 녹화를 하지 않았어요.",amber=true)
 if(SafetyAlarm.beaconOn)GhostButton("사이렌·손전등 끄기",{SafetyAlarm.stop()})
 val (title,lead)=callingHeadline(c,s.preview)
 // 본인이 답했으면 사람이 확인한 표시, 무응답이면 시스템 추정 `안전 미확인`(U29). 제목과 같은 줄에 둔다(12/14).
 ScreenHead(title,lead){callingStatus(c)?.let{SLPill(it,fact=true,danger=c.workerResponse=="help_needed",small=true)}?:SLPill("안전 미확인",amber=true,estimate=true,small=true)}
 if(c.responsePending)SmallNote(if(c.workerResponse=="okay")"연결되지 않아 '괜찮아요'를 아직 보내지 못했어요. 연결되면 바로 보내요." else "연결되지 않아 도움 요청을 아직 보내지 못했어요. 연결되면 바로 보내요. 급하면 119를 누르세요.",amber=true)
 FlatBox{
  if(s.preview){CallRow(s.buddyName,"안전 동료","체험");HorizontalDivider(color=Line);CallRow("반장님","현장 책임자 · 함께 알림","체험");HorizontalDivider(color=Line);val wait=((c.deadline+30_000-now+999)/1000).coerceAtLeast(0);CallRow("주변 동료",c.zone,if(wait>0)"${wait}초 뒤" else "체험")}
  else if(c.recipients.isEmpty())StepRow("호출 대상을 확인하고 있어요"){SLPill("대기",neutral=true)}
  else c.recipients.forEachIndexed{i,recipient->if(i>0)HorizontalDivider(color=Line);CallRow(recipient.name,recipientRole(recipient.role),recipientStatus(recipient))}
 }
 nextCallNote(c,now,s.preview)?.let{SmallNote(it)}
 SituationVideo(c.id)
 // 수락자 없음 안내는 머리 문장이 한다(9편).
 if(c.serverStatus=="unanswered")SLButton("동료에게 다시 요청",{onRespond("retry",null)},enabled=!busy,secondary=true)
 SLButton("119 전화",onDial,Modifier.dialButton(),color=Danger,large=true,icon="phone")
 SLButton("괜찮아요, 제가 응답할게요",{onRespond("safe",null)},enabled=!busy,secondary=true)
 if(c.workerResponse=="okay")GhostButton("도움이 필요해요",{onRespond("help",null);onRecord()},enabled=!busy)
 s.foremanPhone?.let{phone->SLButton("반장님께 전화",{onPhone(phone)},secondary=true,icon="phone")}
 if(s.preview)GhostButton("체험: 호출 실패 화면 보기",onFailed)
}
@Composable private fun CallRow(name:String,role:String,status:String){Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){Column(Modifier.weight(1f)){Text(name,fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Text(role,fontSize=14.sp,color=Muted)};SLPill(status,neutral=status!="수락")}}
private fun recipientRole(role:String)=when(role){"buddy"->"안전 동료";"foreman"->"현장 책임자";else->"주변 동료"}
internal fun closedResolutionLabel(resolution:String?)=when(resolution){"worker_confirmed_okay"->"본인이 괜찮다고 응답";"no_help_needed"->"도움 불필요 확인";"handoff_confirmed"->"구조대·반장에게 인계";"onsite_action_completed"->"현장 조치 완료";else->null}
/** 끝난 호출에서 부른 사람마다 한 일. "발송 불가"처럼 알림 서버 상태는 작업자에게 쓰지 않는다. */
internal fun closedRecipientStatus(r:CallRecipient)=when{r.declinedAt!=null->"참여 어려움";r.acceptedAt!=null->"수락";r.openedAt!=null->"열람 · 응답 없음";else->"응답 없음"}
private fun recipientStatus(r:CallRecipient)=when{r.declinedAt!=null->"참여 어려움";r.acceptedAt!=null->"수락";r.openedAt!=null->"열람";r.receivedAt!=null->"알림 도착";else->deliveryLabel(r.delivery)}

@Composable private fun IncomingCall(c:WorkerCall,s:WorkerState,now:Long,actions:WorkerActions){
 val context=LocalContext.current
 // 본인이 도움을 요청했으면 제목·음성·기록 표시를 무응답과 다르게 쓴다(사람 확인과 시스템 추정 구분).
 val wording=incomingWording(c)
 DisposableEffect(c.id){SafetyAlarm.start(context,10_000,wording.voice);onDispose{SafetyAlarm.stop()}}
 Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){SLPill(if(s.preview)"체험 호출" else "긴급 호출",danger=true);val time=incomingTimeLabel(c,now);SLPill(time,amber=c.deadline>now,neutral=c.deadline<=now)}
 ScreenHead(wording.head)
 FlatBox{
  DetailPad("위치",c.zone+(c.accuracy?.let{" · 오차 약 ${it.toInt()}m"}?:""));HorizontalDivider(color=Line)
  c.heightLine?.let{DetailPad("높이 추정",it);HorizontalDivider(color=Line)}
  DetailPad(callStartLabel(c),clockText(c.createdAt.takeIf{it>0}));HorizontalDivider(color=Line)
  StepRow("기록"){if(wording.confirmed)SLPill(wording.record,fact=true,danger=c.workerResponse=="help_needed") else SLPill(wording.record,amber=true,estimate=true)}
 }
 if(c.latitude==null&&!s.preview)SmallNote("위치를 확인할 수 없어요. 구역 정보와 직접 연락으로 확인해 주세요.",amber=true)
 if(c.latitude!=null&&c.longitude!=null)SLButton("지도에서 위치 보기",{actions.map(c.latitude,c.longitude)},secondary=true,icon="pin")
 // 12/12: 네 줄 안내를 한 줄로. 갈 수 없다는 버튼은 바로 아래에 보이므로 설명하지 않는다.
 SLCard(color=PaleAmber){Text("내 안전을 먼저 확보하세요",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Text("무리하게 접근하지 말고, 위험하면 119에 먼저 연락하세요.",fontSize=14.sp,lineHeight=21.sp,color=WarnInk)}
 // 갈 수 없다고 답한 뒤에도 사정이 바뀌면 수락할 수 있다(서버가 거절 기록을 지우고 수락으로 바꾼다).
 if(c.declinedBy(s.uid))SmallNote("갈 수 없다고 알렸어요. 갈 수 있게 되면 '확인하러 갈게요'를 눌러도 돼요.")
 // 반장님이 받은 호출이면 반장에게 연락하라고 하지 않는다.
 if(c.serverStatus=="unanswered")SmallNote(if(c.foremanIs(s.uid))"수락한 사람이 없어요. 주변 동료에게 직접 연락하세요. 이미 초대된 동료는 계속 수락할 수 있어요." else "수락한 사람이 없어요. 주변 동료나 반장에게 직접 연락하세요. 이미 초대된 동료는 계속 수락할 수 있어요.",amber=true)
}
// 3-4 아래 고정. 3-1처럼 주 버튼과 119를 함께 둬서 큰 글자에서도 스크롤 없이 누를 수 있다.
// 12/12 사용자 결정: 갈 수 없다는 버튼을 작은 글자 버튼으로 둔다. 누르면 서버가 다음 사람을 바로 부른다(PUT /incidents/:id/decline).
// 누르지 않아도 된다. 아무도 수락하지 않으면 서버가 다른 동료와 반장을 부른다. 큰 버튼으로 두지 않는 이유는 주 행동(수락)과 119보다 앞서 보이면 안 되기 때문이다.
@Composable fun IncomingCallActions(c:WorkerCall,s:WorkerState,busy:Boolean,onDial:()->Unit,onRespond:(String,String?)->Unit){
 DialAndAction(onDial){SLButton("확인하러 갈게요",{onRespond("accepted",null)},enabled=!busy&&c.canAnswer(s.uid,s.preview))}
 val declined=c.declinedBy(s.uid)
 GhostButton(if(declined)"갈 수 없다고 알렸어요" else "지금 갈 수 없어요",{onRespond("declined",null)},enabled=!busy&&!declined&&c.canAnswer(s.uid,s.preview),color=Muted)
}
// 3-5 아래 고정. 방향 화면이 길어 작은 폰에서는 주 버튼이 화면 밖으로 밀렸다.
@Composable fun GoingCallActions(busy:Boolean,onDial:()->Unit,onRespond:(String,String?)->Unit){
 DialAndAction(onDial){SLButton("도착했어요",{onRespond("arrived",null)},enabled=!busy)}
}
/**
 * 아래 고정 한 줄(12/12 사용자 결정): 왼쪽 반은 119, 오른쪽 반은 이 단계의 주 버튼.
 * 두 줄(주 버튼 + 119 띠)이 내비 판을 가리던 것을 한 줄로 줄였다. 119는 늘 왼쪽 같은 자리에 있다.
 */
@Composable fun DialAndAction(onDial:()->Unit,action:@Composable ()->Unit){
 Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
  // 119는 늘 왼쪽 같은 자리에 있되, 이 단계의 주 버튼이 더 넓다(화면에 주 버튼 하나).
  Box(Modifier.weight(.8f)){SLButton("119 전화",onDial,Modifier.dialButton(),color=Danger,icon="phone")}
  Box(Modifier.weight(1.25f)){action()}
 }
}
@Composable private fun GoingToCall(c:WorkerCall,s:WorkerState,busy:Boolean,actions:WorkerActions,onRespond:(String,String?)->Unit){
 // 누구에게 가는지와 수락 시각은 시트 맨 위 한 줄에 있다(callSheetTitle). 내비 두 판이 첫 화면에 보이게 큰 제목을 없앴다.
 if((c.latitude!=null&&c.longitude!=null)||s.preview)IncidentDirections(c,s.preview,s.sitePlan,s.checkInBaseline,actions.locate,actions.map,s.weatherDriftHpa)
 else SmallNote("위치를 확인할 수 없어요. 구역 정보와 직접 연락으로 확인해 주세요.",amber=true)
 FlatCard(listOfNotNull("위치" to if(s.preview)"101동 (체험 · 가상)" else c.zone,c.heightLine?.let{"높이 추정" to it},"책임자" to if(s.preview)"체험이라 알리지 않음" else c.observationNotice?:c.recipients.firstOrNull{it.role=="foreman"}?.let(::recipientStatus)?:"알림 전달 확인 중"))
 s.foremanPhone?.let{phone->SLButton("반장님께 전화",{actions.phone(phone)},secondary=true,icon="phone")}
}
// 반장님이 직접 갔으면 반장님께 알린다는 말을 쓰지 않는다.
@Composable private fun ArrivedAtCall(c:WorkerCall,foreman:Boolean,busy:Boolean,onDial:()->Unit,onRespond:(String,String?)->Unit){
 var condition by rememberSaveable(c.id){mutableStateOf("")}
 ScreenHead("${c.subjectName} 님의 상태를 확인해요")
 listOf("unconscious" to "의식이 없어요","immobile" to "움직일 수 없어요","conscious" to "의식은 있어요","appears_safe" to "괜찮아 보여요").forEach{(value,label)->RadioRow(label,condition==value){condition=value}}
 // 다른 긴급 단계처럼 한 줄을 반으로: 왼쪽 119, 오른쪽 주 버튼(12/14).
 DialAndAction(onDial){SLButton(if(condition.isEmpty())"상태를 골라 주세요" else if(foreman)"상태 남기기" else "반장님께 알리기",{onRespond("observe:$condition",null)},enabled=!busy&&condition.isNotEmpty())}
 NoteText("지금은 사진을 찍지 않아도 돼요. 상태 확인과 119가 먼저예요.")
}
// 3-7 아래 고정. 사유를 고른 뒤 선택 사항인 사진 칸을 두 번 넘겨야 버튼이 보였다.
@Composable fun WrapUpCallActions(wrap:WrapUpChoice,busy:Boolean,onDial:()->Unit,onRespond:(String,String?)->Unit){
 DialAndAction(onDial){SLButton(if(wrap.photo==null)"사진 없이 마무리" else "마무리",{onRespond("finish:${wrap.reason}",wrap.photo)},enabled=!busy,icon="check")}
}
@Composable private fun WrapUpCall(c:WorkerCall,foreman:Boolean,wrap:WrapUpChoice,actions:WorkerActions){
 val reason=wrap.reason; val photo=wrap.photo
 ScreenHead("대응을 마무리해요"){SLPill("사람이 확인",fact=true,small=true)}
 FlatCard(listOfNotNull("도착" to clockText(c.arrivedAt),"119 전화 화면 열림" to (c.dialTimes.lastOrNull()?.let(::clockText)?:"기록 없음"),if(foreman)null else "반장님 알림" to (c.observationNotice?:"전달 미확인")))
 listOf("onsite_action_completed" to "현장 조치 완료","no_help_needed" to "도움 불필요 확인","handoff_confirmed" to if(foreman)"구조대에게 인계" else "구조대·반장에게 인계").forEach{(value,label)->RadioRow(label,reason==value){wrap.reason=value}}
 SLCard{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Text("현장 사진",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink);SLPill("선택",neutral=true)};PhotoCapture(photo,"사고 지점을 찍어요","사람이 아니라 사고 지점과 설비를 찍어요."){actions.capture("scene",c.id)};NoteText("상황이 안정된 뒤에만 찍어요.")}
 NoteText("119 전화 화면을 연 기록이에요. 실제로 통화가 연결됐는지는 앱이 알 수 없어요.")
}
internal fun observationLabel(value:String)=mapOf("unconscious" to "의식 없음","immobile" to "움직이기 어려움","conscious" to "의식 있음","appears_safe" to "안전해 보임")[value]?:value
@Composable private fun CallClosed(c:WorkerCall,s:WorkerState){
 if(!c.detailLoaded){SmallNote("종료된 요청의 세부 내용을 불러오고 있어요.");return}
 val byForeman=c.closedWithoutResponder
 // 반장님 폰에서는 반장님이 직접 닫은 것이다. 남 일처럼 "반장님이"라고 쓰지 않는다.
 val iClosed=byForeman&&c.recipients.any{it.role=="foreman"&&it.id==s.uid}
 SLPill(if(byForeman)"반장 확인" else "안전 확인 완료",fact=true)
 // 당사자 폰에서는 자기 이름을 3인칭으로 부르지 않고, 누가 와서 마무리했는지를 쓴다.
 val responder=c.recipients.firstOrNull{it.acceptedAt!=null&&it.declinedAt==null}?.name
 ScreenHead(when{iClosed->"직접 확인하고 닫았어요";byForeman->"반장님이 확인하고 닫았어요";!c.isSubject(s.uid)->"${c.subjectName} 님 대응을 마쳤어요";c.resolution=="worker_confirmed_okay"->"괜찮다고 답해서 호출을 닫았어요";else->"${responder?:"동료"} 님이 확인을 마쳤어요"})
 FlatCard(buildList{
  add("위치" to c.zone);add("발생 시각" to clockText(c.createdAt.takeIf{it>0}))
  if(byForeman)add("현장 대응" to "간 사람 없음")
  c.arrivedAt?.let{add("도착 시각" to clockText(it))}
  // 끝난 것은 머리에 이미 쓰여 있다. 마무리 방법을 모르면 "종료"를 한 번 더 쓰지 않는다.
  closedResolutionLabel(c.resolution)?.let{add("마무리" to it)}
  c.observation?.let{add("직접 확인한 상태" to observationLabel(it))}
 })
 // 부른 사람도 카드에 묶는다. 끝난 뒤에는 알림 발송 상태가 아니라 그 사람이 한 일을 쓴다.
 if(c.recipients.isNotEmpty()){
  Text("부른 사람",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
  FlatCard(c.recipients.map{it.name to closedRecipientStatus(it)})
 }
 if(c.isSubject(s.uid))SituationVideo(c.id)
 if(c.photoId==null&&c.photo==null)SmallNote("현장 사진 없음 · 사진은 선택 항목") else c.photo?.let{PhotoPreview(it)}
 if(s.preview)NoteText("이 기기의 체험 기록이에요. 실제 사고나 신고를 입증하지 않아요.")
}

// 3-8 호출 실패
@Composable fun CallFailedSheet(foremanPhone:String?,busy:Boolean,onDial:()->Unit,onPhone:(String)->Unit,onRetry:()->Unit){
 ScreenHead("호출이 전달됐는지 알 수 없어요")
 SLCard{Text("직접 연락해 주세요",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink);Text("1. 가까이 있다면 크게 불러요\n2. 반장님께 전화해요\n3. 위험하면 바로 119예요",fontSize=14.sp,lineHeight=22.sp,color=Ink)}
 SLButton("119 전화",onDial,Modifier.dialButton(),color=Danger,large=true,icon="phone")
 foremanPhone?.let{phone->SLButton("반장님께 전화",{onPhone(phone)},secondary=true,icon="phone")}
 GhostButton("다시 시도",onRetry,enabled=!busy)
}

// 4-3 위험 상세
@Composable fun RiskDetailSheet(risk:WorkerRisk,c:WorkerController,actions:WorkerActions){
 var after by rememberSaveable(risk.id){mutableStateOf<String?>(null)}
 OnCameraResult(actions,"risk_after",risk.id){after=it.path}
 // 반장이 나에게 맡긴 위험이면 맨 위에 표시한다(8편).
 Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){SLPill(when(risk.status){"verified"->"재확인 완료";"resolved"->"재확인 대기";else->"미조치"},amber=risk.status=="open",brand=risk.status=="resolved");if(risk.askedToFix(c.state.uid))SLPill("나에게 조치 요청",brand=true)}
 ScreenHead(risk.title)
 listOfNotNull(risk.category.takeIf{!risk.title.contains(it)},risk.zone.takeIf{!risk.title.contains(it)},risk.fixedAt?.let{"조치까지 ${((it-risk.time)/60000).coerceAtLeast(0)}분 걸렸어요"}).joinToString(" · ").takeIf{it.isNotBlank()}?.let{NoteText(it)}
 if(risk.note.isNotBlank())Text(risk.note,fontSize=15.sp,lineHeight=23.sp,color=Ink)
 FlatBox{
  TimelineRow(clockText(risk.time),"신고"){risk.photo?.let{PhotoPreview(it)}?:NoteText("등록된 사진 없음")}
  risk.fixedAt?.let{TimelineRow(clockText(it),"조치 완료"+(risk.fixerName?.let{name->" · $name"}?:"")){risk.afterPhoto?.let{photo->PhotoPreview(photo)}}}
  if(risk.status=="verified")TimelineRow(clockText(risk.verifiedAt),"재확인 완료"+(risk.verifierName?.let{" · $it"}?:""))
  if(risk.status=="resolved")TimelineRow("대기","다른 동료의 재확인","신고한 사람과 조치한 사람은 확인할 수 없어요",pending=true)
 }
 if(risk.status=="open"){PhotoCapture(after,"조치 후 사진 찍기","고친 곳이 잘 보이게 찍어 주세요."){actions.capture("risk_after",risk.id)};PinnedAction{SLButton(if(after==null)"사진을 찍으면 기록할 수 있어요" else "조치 완료 기록",{after?.let{c.fixRisk(risk.id,it)}},enabled=!c.busy&&after!=null)}}
 if(risk.status=="resolved"){
  if(c.state.preview)GhostButton("체험: 동료가 재확인한 모습 보기",{c.simulateRecheck(risk.id)},enabled=!c.busy)
  else PinnedAction{SLButton("재확인하기",{c.recheckRisk(risk.id)},enabled=!c.busy&&risk.canRecheck)}
 }
}

// 5-1 퇴근
@Composable fun CheckoutSheet(s:WorkerState,now:Long,busy:Boolean,onCheckout:()->Unit){
 val shift=s.currentShift
 val multiDay=shift!=null&&multiDayShift(shift.start,now)
 ScreenHead(if(multiDay)"퇴근을 기록해요" else "오늘도 수고했어요")
 // 맡은 대응이 남아 있으면 퇴근 전에 알린다. 퇴근하면 서버가 대응자에서 빼고 다른 동료를 다시 부른다.
 s.calls.firstOrNull{it.acceptedBy==s.uid&&it.status!="closed"&&!it.isSubject(s.uid)}?.let{c->SmallNote("${c.subjectName} 님 대응을 맡고 있어요. 퇴근하면 대응에서 빠지고 다른 동료를 다시 불러요.",amber=true)}
 if(shift!=null)SLCard{
  Text(shiftSpanText(shift.start,now),fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
  Text(durationText(shift.start,now),fontSize=30.sp,fontWeight=FontWeight.Bold,color=Ink)
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Text(wageLabel(multiDay),fontSize=14.sp,color=Muted);Text(if(shift.wageKnown)"${moneyText(shift.wage)}원" else "미입력",fontSize=22.sp,fontWeight=FontWeight.Bold,color=Ink)}
  Text("실제 지급액과 다를 수 있어요.",fontSize=14.sp,color=Muted)
 }
 if(multiDay)SmallNote("출근 24시간이 지났어요. 다르면 퇴근 뒤 기록에서 정정해요.",amber=true)
 SLCard{
  Text("오늘 한 일",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink)
  Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){if(s.checkCount==3&&s.checkIssueText()!=null)SLPill("3가지 확인 · ${s.checkIssueText()}",amber=true) else if(s.checkCount==3)SLPill("3가지 확인",fact=true) else SLPill("3가지 확인 ${s.checkCount}/3",neutral=true);if(s.peerChecked)SLPill("서로 찍기",fact=true) else if(!s.soloForeman())SLPill("서로 찍기 안 함",neutral=true)}
 }
 NoteText("퇴근하면 움직임 감시도 꺼져요.")
 PinnedAction{SLButton("퇴근하기",onCheckout,enabled=!busy)}
}

// 5-4 기록 내보내기
@Composable fun ExportSheet(s:WorkerState,previewExport:(String,String,String,String?)->Unit,share:(String,String)->Unit,more:()->Unit,onReport:(String)->Unit){
 var from by remember{mutableStateOf(java.time.YearMonth.now(koreaZone).atDay(1).toString())};var to by remember{mutableStateOf(todayKey())};var format by remember{mutableStateOf("history")};var period by remember{mutableIntStateOf(0)}
 ScreenHead("내 기록을 내보내요")
 if(s.preview)SmallNote("이 기기에 저장한 체험 기록을 내보내요.")
 Text("기간",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
 PickRow(listOf("이번 달","지난달","직접 고르기"),period){period=it;if(it<2){val month=java.time.YearMonth.now(koreaZone).minusMonths(it.toLong());from=month.atDay(1).toString();to=if(it==0)todayKey() else month.atEndOfMonth().toString()}}
 if(period==2){SLField("시작 날짜",from,{from=it},"YYYY-MM-DD");SLField("종료 날짜",to,{to=it},"YYYY-MM-DD")}
 Text("형식",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted)
 // 12/14: 디지털 근로·안전 이력서를 맨 앞에. 근로·점검·사고 기록과 쓸 곳의 근거 법령을 한 문서로 묶는다(서버가 만든다).
 RadioRow("근로·안전 이력서 (PDF)",format=="history"){format="history"}
 RadioRow("근로 기록표 (엑셀용 CSV)",format=="csv"){format="csv"}
 RadioRow("근로 기록표 (PDF)",format=="pdf"){format="pdf"}
 SLCard{Text("이렇게 쓸 수 있어요",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Text(exportUseText(format),fontSize=14.sp,lineHeight=22.sp,color=Ink)}
 val valid=runCatching{val start=java.time.LocalDate.parse(from);val end=java.time.LocalDate.parse(to);!end.isBefore(start)&&java.time.temporal.ChronoUnit.DAYS.between(start,end)<=365}.getOrDefault(false)
 PinnedAction{SLButton(if(format=="history")"이력서 만들기" else "내보내기",{if(s.preview)previewExport(from,to,if(format=="history")"pdf" else format,if(format=="history")"history" else null)else share(exportPath(format,from,to),if(format=="csv")"csv" else "pdf")},enabled=valid,icon="download")}
 if(s.preview){
  val month=java.time.YearMonth.now(koreaZone).toString();val summary=monthlySummary(s,month)
  SectionHeading("월간 근로일·안전확인 집계")
  FlatCard(listOf("근로일" to "${summary.workDays}일","작업 전 확인" to "${summary.checklists}회","동료 교차 확인" to "${summary.peerChecks}회","위험 신고" to "${summary.risks}건","안전 확인 요청" to "${summary.safetyCalls}건"))
  NoteText("안전 확인 요청은 사고 건수가 아니에요.")
  SLButton("월간 집계 PDF",{previewExport(month,month,"pdf","monthly")},secondary=true,icon="download")
 }
 SectionHeading("사고 경위 보고서")
 val mine=s.calls.filter{it.isSubject(s.uid)&&(s.preview||it.id in s.reportCallIds)}
 if(mine.isEmpty())NoteText("현재 조회한 달의 본인 사고 기록이 없어요.")
 mine.forEach{call->MenuRow("records","${call.subjectName} · ${clockText(call.createdAt)}",callStatus(call,s.uid)){onReport(call.id)}}
 if(s.nextIncidents!=null)SLButton("사고 기록 더 보기",more,secondary=true)
}

// 5-5 사고 경위 보고서. 연결 모드는 서버 원본을 쓰는 IncidentReportSheet가 맡는다.
@Composable fun PreviewReportSheet(c:WorkerCall,s:WorkerState,onPdf:()->Unit){
 ScreenHead("사고 경위 보고서","체험 기록이에요. 실제 사고나 신고를 입증하지 않아요.")
 FlatCard(listOf("작업자" to "${c.subjectName} · ${s.job}","현장" to s.site,"사고 의심 시각" to clockText(c.createdAt.takeIf{it>0}),"자료 구분" to "체험 기록"))
 TimelineLegend()
 FlatBox{
  s.peerEvidence.firstOrNull()?.let{TimelineRow(clockText(it.checkedAt),"보호구 교차 확인","${s.buddyName} 님과")}
  if(c.createdAt>0){if(c.manual)TimelineRow(clockText(c.createdAt),"직접 도움 요청","사람이 요청") else TimelineRow(clockText(c.createdAt),"강한 충격 감지",impactDetail(c),estimate=true)}
  if(c.stage=="peer"&&c.respondedAt==null)TimelineRow(clockText(c.deadline),"본인 무응답 · 동료 호출","시스템 기록",estimate=true)
  c.respondedAt?.takeIf{!(c.manual&&it==c.createdAt)}?.let{TimelineRow(clockText(it),"본인 응답","사람이 확인")}
  c.acceptedAt?.let{TimelineRow(clockText(it),"동료 수락","사람이 확인")}
  c.arrivedAt?.let{TimelineRow(clockText(it),"현장 도착","사람이 확인")}
  c.dialTimes.lastOrNull()?.let{TimelineRow(clockText(it),"119 전화 화면 열림","통화 연결 여부는 별도 확인 필요")}
 }
 c.photo?.let{PhotoPreview(it)}
 SituationVideo(c.id)
 Surface13("이 보고서는 시스템이 모은 사실과 사용자가 입력한 내용을 나눠 정리한 자료입니다. 법률상 의무 이행 여부나 사고 원인 판단을 대신하지 않습니다.")
 NoteText("원본 사건 ID ${c.id.take(8)} · 정정 이력 없음")
 PinnedAction{SLButton("PDF 만들기",onPdf,icon="download")}
}
@Composable private fun Surface13(text:String){Box(Modifier.fillMaxWidth().background(NeutralFill,SignShape).padding(horizontal=14.dp,vertical=12.dp)){Text(text,fontSize=13.sp,lineHeight=20.sp,color=Muted)}}

// 6-2 기록과 개인정보
@Composable fun PrivacySheet(preview:Boolean){
 ScreenHead("기록은 내 것이에요")
 FlatBox{listOf("근로 기록" to "출퇴근, 근무 시간, 예상 일당","확인 기록과 사진" to "동료와 서로 찍은 사진, 위험 신고","위치" to "근무 중 최근 위치 한 건만 30초마다 서버에 덮어써요. 현장 반장은 관리자 화면의 도면에서 지금 위치를 보고, 동료는 도움을 부를 때만 봐요. 지나온 길은 남기지 않고 퇴근하면 지워요. 출근 확인과 호출 기록에도 남아요","움직임 센서" to "이상 신호 전후의 짧은 구간만 저장해요","마이크" to "말로 답하고 신고할 때만 듣고, 녹음은 저장하지 않아요","상황 영상" to "도움을 요청하면 소리 없이 30초 찍어 이 폰에만 저장해요","사진 속 얼굴" to "폰 안에서 자동으로 가리고 밖으로 보내지 않아요").forEachIndexed{i,(title,detail)->if(i>0)HorizontalDivider(color=Line);Column(Modifier.padding(vertical=12.dp)){Text(title,fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Text(detail,fontSize=14.sp,lineHeight=22.sp,color=Muted)}}}
 SLCard{Text("내가 할 수 있는 일",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Text("· 언제든 내 기록을 보고 내보낼 수 있어요\n· 사업주는 내 기록을 지울 수 없어요\n· 위험 신고는 이름을 숨길 수 있어요",fontSize=14.sp,lineHeight=22.sp,color=Ink)}
 if(preview)SmallNote("체험 모드의 기록과 사진은 이 기기에만 저장돼요.")
 NoteText("119 버튼은 전화 화면을 열어요. 실제 통화 연결이나 신고 접수를 증명하지 않아요.")
}

// 6-3 이용 안내
@Composable fun GuideSheet(){
 ScreenHead("안전 감지 이용 안내")
 FlatBox{listOf("1. 폰을 몸에 지니고 계세요","2. 작업을 시작할 때 감시를 켜요","3. 충격과 움직임 감소는 위험의 '추정'이에요. 모든 사고를 알아내지는 못해요","4. 알림이 오면 먼저 내 안전을 확보하세요").forEachIndexed{i,text->if(i>0)HorizontalDivider(color=Line);Text(text,Modifier.padding(vertical=12.dp),fontSize=16.sp,lineHeight=24.sp,color=Ink)}}
 SLCard(color=DangerSoft){Text("실제로 위험하다면",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink);Text("앱에서 확인하기보다 119에 먼저 연락하세요. 앱은 119에 대신 신고하지 않아요.",fontSize=14.sp,lineHeight=22.sp,color=Ink)}
 NoteText("감시 중에는 배터리를 사용해요. 잠금·절전 동작은 기기마다 다를 수 있어요.")
}

/** 연결 종료(U22). 이 폰에 남은 사진·상황 영상이 있으면 지우고 바꿀지, 남기고 바꿀지 묻는다. 서버 기록은 어느 쪽이든 그대로다. */
@Composable internal fun DisconnectChoice(media:LocalMedia,busy:Boolean,onDelete:()->Unit,onKeep:()->Unit){
 if(media.isEmpty){PinnedAction{SLButton("체험 모드로 전환",onKeep,enabled=!busy)};return}
 SLCard(color=PaleAmber){
  Text("이 폰에 남은 ${mediaCountText(media)}",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Amber)
  Text(if(media.videos.isNotEmpty())"상황 영상은 이 폰에만 있어요. 지우면 되돌릴 수 없어요." else "지우면 되돌릴 수 없어요.",fontSize=14.sp,lineHeight=22.sp,color=WarnInk)
 }
 PinnedAction{SLButton("사진·영상 지우고 전환",onDelete,enabled=!busy);SLButton("남기고 전환",onKeep,enabled=!busy,secondary=true)}
}

internal fun exportPath(format:String,from:String,to:String)=if(format=="history")"/reports/history?from=$from&to=$to&format=pdf" else "/reports/work?from=$from&to=$to&format=$format"
internal fun exportUseText(format:String)=if(format=="history")"산재 신청서의 재해 경위, 고용보험 일용근로 내역, 퇴직공제 근로일수와 날짜별로 맞춰 볼 수 있어요. 쓸 곳과 근거 법령이 문서 끝에 있어요. 공적 증명서는 아니에요." else "고용보험 근로내역과 비교해서 빠진 날을 찾고, 사업주에게 정정을 요청할 때 근거로 쓸 수 있어요."
