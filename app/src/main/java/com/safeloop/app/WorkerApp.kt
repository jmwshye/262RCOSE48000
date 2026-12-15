package com.safeloop.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import kotlin.math.roundToInt
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun WorkerApp(controller:WorkerController,actions:WorkerActions){
 val state=controller.state
 var pageName by rememberSaveable{mutableStateOf(WorkerPage.TODAY.name)}
 val page=WorkerPage.valueOf(pageName)
 var recordTimeline by rememberSaveable{mutableStateOf(false)}
 var sheet by rememberSaveable{mutableStateOf<String?>(null)}
 // 119 띠와 탭을 합친 높이. 일반 시트는 이 위까지만 덮는다(U15).
 var dockHeight by remember{mutableIntStateOf(0)}
 var skippedShift by rememberSaveable{mutableStateOf<String?>(null)}
 val skippedTasks=state.todayShift?.id.let{it!=null&&it==skippedShift}
 val snackbar=remember{SnackbarHostState()}
 // 시트 안내 문구는 같은 화면·긴급 단계 동안 붙들어 둔다(U2). 스낵바가 4초 뒤 지우며 버튼이 위로 밀리던 것을 막는다.
 val sheetCall=sheet?.takeIf{it.startsWith("call:")}?.let{route->state.calls.firstOrNull{it.id==route.removePrefix("call:")}}?.takeIf{it.status!="closed"}
 val sheetStage=sheetCall?.stageFor(state.uid)
 val sheetKey=sheet?.let{sheetScrollKey(it,sheetStage)}
 var sheetNote by remember{mutableStateOf<SheetNote?>(null)}
 fun navigate(destination:WorkerPage){if(destination==WorkerPage.RECORDS)recordTimeline=false;if(destination==WorkerPage.TODAY)controller.loadDay(todayKey());pageName=destination.name}
 fun open(route:String){when(route){
  "signal-sent"->{if(sheet=="signal-response")sheet=null}
  "connect"->{sheet=null;controller.beginOnboarding(if(state.preview)"login" else "code")}
  "simulate-self"->{navigate(WorkerPage.TODAY);actions.notifications(NotificationAction.DEMO_SELF)}
  "simulate-peer"->{navigate(WorkerPage.TODAY);actions.notifications(NotificationAction.DEMO_PEER)}
  "simulate-checkin"->{navigate(WorkerPage.TODAY);controller.simulatePrompt()}
  // 안전 동료가 바뀌었다는 알림은 오늘 탭을 연다. 정정 결과 알림은 기록 탭의 정정 요청 목록을 바로 연다.
  // 기록 탭만 열면 근로 기록 달력이 떠서, 결과를 찾으려면 안전 타임라인 맨 아래까지 내려가야 했다.
  "page:today"->{sheet=null;navigate(WorkerPage.TODAY)}
  "page:corrections"->{navigate(WorkerPage.RECORDS);sheet="corrections"}
  else->{if(route.startsWith("call:"))controller.openCall(route.removePrefix("call:"));if(route=="peer")controller.loadPeerPhotos();sheet=route}
 }}
 LaunchedEffect(controller.requestedRoute){controller.requestedRoute?.let{open(it);controller.requestedRoute=null}}
 LaunchedEffect(controller.feedback){controller.feedback?.let{if(sheetKey!=null)sheetNote=SheetNote(sheetKey,it);snackbar.showSnackbar(it);controller.feedback=null}}
 LaunchedEffect(sheetKey){if(sheetNote?.key!=sheetKey)sheetNote=null}
 LaunchedEffect(controller.openCallId,state.calls){val id=controller.openCallId;val call=state.calls.firstOrNull{it.id==id};if(call!=null){navigate(WorkerPage.TODAY);if(call.stage!="self"||!call.isSubject(state.uid)){sheet="call:$id";controller.markOpened(call)};controller.openCallId=null}}
 // 15초 안에 응답하지 못했거나 도움을 요청하면 3-3 화면을 바로 띄운다.
 val sensor=controller.sensorCheck?.takeUnless{state.preview}
 LaunchedEffect(sensor?.id){if(sheet=="signal-response"&&sensor?.reply==null)sheet=null}
 val ownCall=state.calls.firstOrNull{it.isSubject(state.uid)&&it.stage=="peer"&&it.status!="closed"}?.id
 val appContext=LocalContext.current
 LaunchedEffect(ownCall){if(ownCall!=null){open("call:$ownCall");if(state.calls.any{it.id==ownCall&&it.workerResponse!="okay"&&controller.now-it.deadline<60_000})SafetyAlarm.beacon(appContext,voice=if(SituationRecorder.active)SafetySpeech.RECORDING else SafetySpeech.CALLING)}else{if(SafetyAlarm.beaconOn)SafetyAlarm.stop();if(SituationRecorder.active)SituationRecorder.stop()}}
 val recordingId=controller.signalRecordingId
 LaunchedEffect(recordingId){if(recordingId!=null){controller.takeSignalRecording();actions.record(recordingId)}}
 val onboarding=controller.onboarding
 if(onboarding!=null){WorkerOnboarding(onboarding,controller,actions);SensorCheckDialog(controller,actions);return}
 BackHandler(enabled=page!=WorkerPage.TODAY&&sheet==null){navigate(WorkerPage.TODAY)}
 // 4-1 신고 단계의 값. 다음·보내기 버튼을 아래에 고정하려고 여기서 들고 있는다.
 val reportDraft=rememberReportDraft(state.zone)
 Surface(Modifier.fillMaxSize(),color=CanvasColor){Box(Modifier.fillMaxSize().safeDrawingPadding()){
  Scaffold(containerColor=CanvasColor,contentWindowInsets=WindowInsets(0,0,0,0),snackbarHost={SnackbarHost(snackbar)},topBar={
   Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
    BrandMark();Text("안전고리",Modifier.weight(1f).hideWhenClipped(),fontSize=19.sp,fontWeight=FontWeight.Bold,color=Ink,maxLines=1,softWrap=false)
    if(state.preview)SLPill("체험 모드",amber=true)
    if(state.connectionProblem!=null)SLPill("연결 미확인",amber=true)else if(state.loadingToday)HeaderStatus("불러오는 중",false)else if(state.staleShift(controller.now))SLPill("퇴근 확인 필요",amber=true)else if(state.currentShift!=null)HeaderStatus("근무 중",true)else if(state.todayShift==null)HeaderStatus("출근 전",false)else HeaderStatus("퇴근 완료",false)
    IconButton({open("requests")}){Box{SLIcon("bell",tint=Ink,description="안전 확인 알림");if(state.activeCalls.isNotEmpty())Box(Modifier.align(Alignment.TopEnd).size(8.dp).background(Danger,CircleShape))}}
   }
  },bottomBar={Column {
   Box(Modifier.animateContentSize(motionSpec(Motion.PAGE))){if(page==WorkerPage.TODAY)TodayAction(state,skippedTasks,::open,::navigate,controller.now,controller.savingCheckIn(controller.now),actions.monitor)
    else if(page==WorkerPage.REPORT&&reportDraft.tab(state)==0)Box(Modifier.fillMaxWidth().background(CanvasColor).padding(horizontal=20.dp,vertical=8.dp)){ReportActions(reportDraft,controller.busy,controller::submitRisk)}}
   Column(Modifier.onSizeChanged{dockHeight=it.height}){
   EmergencyStrip(actions.dial)
   HorizontalDivider(color=Line)
   // 일반 시트가 열려 있어도 탭은 제자리에 보인다. 누르면 시트를 닫고 이동한다(U15).
   Row(Modifier.fillMaxWidth().background(Color.White)){WorkerPage.entries.filter{it.enabled}.forEach{destination->// [시안] 지금 탭은 위쪽 굵은 막대와 진한 글자로 보인다. 색만으로 구분하지 않는다.
    val here=page==destination;val mark=tone(if(here)Ink else Color.Transparent);val tabInk=tone(if(here)Ink else Muted)
    Column(Modifier.weight(1f).height(68.dp).clickable{sheet=null;navigate(destination)}.drawBehind{drawRect(mark,size=androidx.compose.ui.geometry.Size(size.width,3.dp.toPx()))},horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp,Alignment.CenterVertically)){
    SLIcon(destination.icon,tint=tabInk)
    Text(destination.label,fontSize=13.sp,fontWeight=if(here)FontWeight.Bold else FontWeight.Medium,color=tabInk)
   }}}
   }
  }}){padding->Column(Modifier.padding(padding)){
   // [시안] 연결 안내는 밀어 넣듯 열리고 닫힌다. 닫히는 동안에도 마지막 문구를 그대로 보여 준다.
   val lastProblem=remember{mutableStateOf("")};state.connectionProblem?.let{lastProblem.value=it}
   AnimatedVisibility(state.connectionProblem!=null,enter=expandVertically(motionSpec(Motion.STATE))+fadeIn(motionSpec(Motion.STATE)),exit=shrinkVertically(motionSpec(Motion.EXIT))+fadeOut(motionSpec(Motion.EXIT))){Column{SmallNote(lastProblem.value,amber=true);TextButton(controller::refreshNow){Text("다시 시도",color=Brand,fontWeight=FontWeight.Bold)}}}
   AnimatedVisibility(!state.preview&&controller.pendingWrites>0,enter=expandVertically(motionSpec(Motion.STATE))+fadeIn(motionSpec(Motion.STATE)),exit=shrinkVertically(motionSpec(Motion.EXIT))+fadeOut(motionSpec(Motion.EXIT))){SmallNote("아직 못 보낸 기록 ${controller.pendingWrites}건 · 연결되면 보내요",amber=true)}
   if(controller.busy)LinearProgressIndicator(Modifier.fillMaxWidth(),color=Brand,trackColor=BrandSoft)
   val reducePage=reduceMotion()
   AnimatedContent(page,Modifier.fillMaxSize(),transitionSpec={if(reducePage)EnterTransition.None togetherWith ExitTransition.None else (fadeIn(tween(Motion.PAGE,delayMillis=Motion.TAP/2,easing=EaseOut))+scaleIn(tween(Motion.PAGE,delayMillis=Motion.TAP/2,easing=EaseOut),initialScale=.98f))togetherWith fadeOut(tween(Motion.TAP))},label="page"){shown->Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,top=6.dp,bottom=16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
    when(shown){
     WorkerPage.TODAY->HomePage(state,{controller.now},::open,::navigate,actions.monitor,actions.checkLocation,skippedTasks,{skippedShift=state.todayShift?.id},pinned=true,highRiskCheck=controller.highRiskCheckPending)
     WorkerPage.REPORT->ReportPage(state,controller.busy,actions,controller::submitRisk,::open,controller::loadMoreRisks,reportDraft,pinned=true)
     WorkerPage.RECORDS->RecordsPage(state,{sheet="export"},::open,controller::loadMonth,controller::loadDay,controller::loadMoreTimeline,recordTimeline)
     WorkerPage.SITE->SitePage(actions.siteScan,actions,state.preview,state.zone)
     WorkerPage.PROFILE->ProfilePage(state,::open,{sheet="notifications"})
    }
   }}
  }}
 val activeSheet=sheet
 // 3-6 응답 확인(ack:)도 세부를 불러와야 "내 응답" 시각이 보인다.
 LaunchedEffect(activeSheet){controller.trackCall(activeSheet?.takeIf{it.startsWith("call:")||it.startsWith("ack:")}?.substringAfter(":"),activeSheet?.startsWith("call:")==true)}
 LaunchedEffect(activeSheet,state.calls.firstOrNull{activeSheet=="call:${it.id}"}?.status){if(activeSheet?.startsWith("call:")==true)controller.loadVerificationPhoto(activeSheet.removePrefix("call:"))}
 // 3-4는 아래 고정 버튼에, 3-6은 맨 위에 119가 있다. 나머지 긴급 화면은 스크롤해도 띠로 119를 누를 수 있어야 한다.
 val wrap=rememberWrapUp(sheetCall?.id.orEmpty())
 // 1-3에서 고른 값. 본문과 아래 고정 버튼이 같이 본다. 저장 전에 시트를 닫아도 고른 답은 남고(14.1), 저장하면 저장된 값으로 새로 시작한다.
 val checklist=rememberChecklist(state.checks)
 val sheetFooter:(@Composable ColumnScope.()->Unit)?=sheetCall?.let{call->when(sheetStage){
  CallStage.INCOMING->{{IncomingCallActions(call,state,controller.incidentBusy(call.id),{actions.dialIncident(call.id)}){response,photo->controller.respond(call.id,response,photo)}}}
  // 3-5 걷는 중에는 방향 화면을 보다가 바로 누를 수 있게 `도착했어요`를 아래에 고정한다.
  CallStage.GOING->{{GoingCallActions(controller.incidentBusy(call.id),{actions.dialIncident(call.id)}){response,photo->controller.respond(call.id,response,photo)}}}
  // 3-7 마무리도 아래에 고정한다. 고른 사유와 사진은 본문과 같은 wrap을 본다.
  CallStage.WRAP_UP->{{WrapUpCallActions(wrap,controller.incidentBusy(call.id),{actions.dialIncident(call.id)}){response,photo->controller.respond(call.id,response,photo)}}}
  else->null
 }}?:if(activeSheet=="checklist"){{ChecklistActions(checklist,controller.busy){values->controller.saveChecks(values);sheet=null}}} else null
 if(activeSheet!=null){AppSheet((if(state.preview)"체험 · " else "")+(sheetCall?.let{callSheetTitle(it,sheetStage)}?:sheetTitle(activeSheet)),{sheet=null},{if(activeSheet.startsWith("call:"))actions.dialIncident(activeSheet.removePrefix("call:"))else actions.dial()},tape=sheetCall!=null||activeSheet=="call-failed",dock=if(sheetCall!=null||activeSheet=="call-failed")null else dockHeight,scrollKey=sheetKey,note=sheetNote.textFor(sheetKey)?:controller.feedback,strip={dialShown->emergencyStripVisible(sheetStage,dialShown)},footer=sheetFooter){
  when {
   activeSheet=="attendance"->{SmallNote(if(state.preview)"체험 모드의 출근 기록은 이 기기에 저장돼요." else "위치를 허용하지 않아도 출근은 저장돼요. 위치는 미확인으로 표시돼요.");DetailRow("현장",state.site);DetailRow("작업 구역",state.zone);DetailRow("예상 일당",if(state.wageKnown)"${moneyText(state.wage)}원" else "미입력");DetailRow("현재 시각",clockText(controller.now));Text("안전점검을 아직 마치지 않아도 출근 기록을 남길 수 있어요.",fontSize=14.sp,lineHeight=24.sp,color=Muted);PinnedAction{SLButton("출근 기록 저장",{actions.attend();sheet=null},enabled=!controller.busy,icon="check")}}
   activeSheet=="checkout"->CheckoutSheet(state,controller.now,controller.busy){controller.checkOut{sheet=null;navigate(WorkerPage.RECORDS);recordTimeline=true}}
   activeSheet=="checklist"->ChecklistSheet(checklist)
   activeSheet=="peer"->key(state.siteId,state.buddyAttendanceId){val target=state.buddyAttendanceId;PeerSheet(state,controller.busy,actions,controller::discardCapture,{sheet=null}){observed,photo,saved->controller.checkPeer(target,observed,photo,saved)}}
   activeSheet=="profile"->EditProfileSheet(state){name,job,zone,wage->controller.saveWorkInfo(name,job,zone,wage);sheet=null}
   activeSheet=="connect"->LaunchedEffect(Unit){open("connect")}
   activeSheet=="site"->{SLPill(if(state.preview)"체험 현장" else "연결된 현장",amber=state.preview);Text(state.site,fontSize=22.sp,fontWeight=FontWeight.Bold,color=Ink);DetailRow("참여 코드",state.code);DetailRow("작업 구역",state.zone);DetailRow("안전 동료",state.buddyName);SmallNote(if(state.preview)"현재는 기능을 살펴보는 체험 모드예요. 실제 현장에 참여하려면 계정과 관리자 참여 코드를 연결해 주세요." else "이 현장의 근로·안전 기록을 앱과 관리자 화면에서 함께 봐요.");PinnedAction{SLButton(if(state.preview)"실제 현장 연결하기" else "다른 현장 연결",{sheet="connect"},icon="link")}}
   activeSheet=="requests"->RequestsList(state,{id->sheet="prompt:$id"}){call->controller.openCall(call.id);sheet="call:${call.id}"}
   activeSheet=="call-failed"->CallFailedSheet(state.foremanPhone,controller.busy,actions.dial,actions.phone){controller.retrySignal();sheet=null}
   activeSheet=="signal-response"&&sensor!=null->{
    Text(if(sensor.reply=="help_needed")"도움 요청" else "괜찮다는 응답",fontSize=24.sp,fontWeight=FontWeight.Bold,color=Ink)
    NoteText(if(sensor.failed)"아직 전달을 확인하지 못했어요. 다시 시도하거나 119에 직접 연락해 주세요." else "휴대폰에 응답을 남겼어요. 서버 전달을 기다리고 있어요.")
    if(sensor.failed)SLButton("다시 시도",controller::retrySignal,enabled=!controller.busy)
    SLButton("119 전화",actions.dial,icon="phone",color=Danger)
   }
   activeSheet.startsWith("ack:")->AckSheet(state.calls.firstOrNull{it.id==activeSheet.substringAfter(':')}){sheet=null;navigate(WorkerPage.TODAY)}
   activeSheet.startsWith("report:")->{
    val id=activeSheet.substringAfter(':')
    if(state.preview){
     state.calls.firstOrNull{it.id==id}?.let{call->PreviewReportSheet(call,state){actions.export("","","pdf",id)}}
    }else IncidentReportSheet(id,controller,actions.shareReport)
   }
   activeSheet.startsWith("call:")->{val call=state.calls.firstOrNull{it.id==activeSheet.removePrefix("call:")};if(call!=null)CallSheet(call,state,controller.now,controller.incidentBusy(call.id),actions,{actions.dialIncident(call.id)},{sheet="call-failed"},wrap=wrap){response,photo->controller.respond(call.id,response,photo)}else EmptyState("bell","요청 정보를 불러오고 있어요","연결 상태를 확인해 주세요.")}
   activeSheet.startsWith("risk:")->{
    val id=activeSheet.removePrefix("risk:")
    DisposableEffect(id,state.siteId){controller.loadRiskPhotos(id);onDispose{controller.closeRisk(id)}}
    val risk=state.riskDetail(id)
    if(risk!=null)RiskDetailSheet(risk,controller,actions) else SmallNote("신고 정보를 불러오고 있어요.")
   }
   activeSheet=="high-risk"->HighRiskSheet(state,controller.busy){controller.highRisk(it);sheet=null}
   activeSheet=="task-voice"->TaskVoiceSheet(state,controller::keepTaskVoice){sheet=null}
   activeSheet=="high-risk-check"->if(state.highRiskTask==null)SmallNote("고위험 작업이 이미 끝났어요.") else HighRiskCheckSheet(state,controller.busy){answer->controller.answerHighRiskCheck(answer);if(answer!=EndAnswer.UNKNOWN)sheet=null}
   activeSheet=="task-voices"->{LaunchedEffect(Unit){controller.loadTaskVoices()};TaskVoiceListSheet(controller.taskVoices,{controller.playableTaskVoice(it)}){controller.feedback=it}}
   activeSheet=="carried"->{SmallNote("기기를 몸에 지니지 않으면 움직임을 감지할 수 없어요.",amber=true);PinnedAction{SLButton(if(state.carried)"기기를 휴대하지 않아요" else "지금 몸에 휴대하고 있어요",{controller.setCarried(!state.carried);sheet=null},enabled=!controller.busy)}}
   activeSheet.startsWith("prompt:")->PromptSheet(state.prompts.firstOrNull{it.id==activeSheet.removePrefix("prompt:")},controller.busy){answer->controller.answerPrompt(activeSheet.removePrefix("prompt:"),answer);sheet=null}
   activeSheet=="notifications"->{NotificationSwitches(state.emergencyPush,state.sitePush,controller.busy,controller::notificationPreferences);VoiceSetting();SituationSetting();SLButton("휴대폰 알림 권한 설정",actions.notificationSettings,secondary=true)}
   activeSheet=="export"->ExportSheet(state,actions.export,actions.shareReport,controller::loadMoreIncidents){sheet="report:$it"}
   activeSheet.startsWith("event:")->{val entry=state.events.firstOrNull{it.id==activeSheet.removePrefix("event:")};if(entry!=null){EventRow(entry,state.preview);DetailRow("원본 기록 ID",entry.id);DetailRow("기록된 시각",java.time.Instant.ofEpochMilli(entry.time).atZone(koreaZone).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));val requested=state.correctionsByEvent[entry.id].orEmpty();if(requested.isNotEmpty()){Text("보낸 정정 요청",fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);requested.forEach{SmallNote(it)}};if(state.preview||entry.canCorrect){var note by remember(entry.id){mutableStateOf("")};SLField(if(requested.isEmpty())"정정할 내용" else "더 정정할 내용",note,{note=it},singleLine=false);PinnedAction{SLButton("원본을 보존하고 정정 요청",{controller.correctEvent(entry.id,note);sheet=null},enabled=!controller.busy&&note.isNotBlank())}}}}
   activeSheet=="corrections"->{if(state.corrections.isEmpty())SmallNote("정정 요청이 없어요.");state.corrections.forEach{Text(it,color=Ink)}}
   activeSheet=="privacy"->PrivacySheet(state.preview)
   activeSheet=="temperature"->TemperatureSheet(safetyTemperature(state.work,state.events),state.preview)
   activeSheet=="guide"->GuideSheet()
   activeSheet=="traces"->TraceSheet{controller.feedback=it}
   activeSheet=="reset"->{Text("이 기기의 체험 기록을 초기화할까요?",fontSize=20.sp,fontWeight=FontWeight.Bold,color=Ink);Text("추가한 체험용 출퇴근·점검·신고·안전 확인 기록과 체험 모드에서 찍은 사진·상황 영상이 지워져요. 실제 근무 기록은 그대로 남아요.",fontSize=15.sp,lineHeight=26.sp,color=Muted);PinnedAction{SLButton("체험 기록 초기화",{controller.resetPreview();actions.siteScan?.clear();sheet=null})}}
   activeSheet=="disconnect"->{Text("체험 모드로 전환할까요?",fontSize=20.sp,fontWeight=FontWeight.Bold,color=Ink);Text("현장 연결과 감시를 종료해요. 지금까지의 기록은 그대로 남아요.",fontSize=15.sp,lineHeight=26.sp,color=Muted)
    // 이 폰에만 남은 사진·상황 영상을 지울지 본인이 정한다(U22). 현장 사진은 따로 보관 기간이 있어 세지 않는다.
    val media=remember{controller.connectedMedia(actions.siteScan?.shots?.map{it.path}.orEmpty())}
    DisconnectChoice(media,controller.busy,{controller.usePreviewDeleting(media);sheet=null}){controller.usePreview();sheet=null}}
  }
 }}
 }}
 SensorCheckDialog(controller,actions)
 state.selfCall?.takeUnless{call->
  sensor!=null&&(sensor.canAnswer(controller.now)||call.id==sensor.callId||call.createdAt==sensor.detectedAt)
 }?.let{call->
  SelfCheckDialog(call.id,call.remainingSeconds(controller.now),controller.incidentBusy(call.id),{controller.respond(call.id,"safe")},
   {controller.respond(call.id,"help");actions.record(call.id)},{controller.respondByVoice(call.id)},{actions.dialIncident(call.id)},state.preview,state.connectionProblem==null)
 }
}

@Composable private fun SensorCheckDialog(controller:WorkerController,actions:WorkerActions){
 val sensor=controller.sensorCheck?.takeIf{!controller.state.preview&&it.canAnswer(controller.now)}?:return
 SelfCheckDialog(sensor.id,sensor.remainingSeconds(controller.now),false,
  {controller.answerSensor(sensor.id,false)},{controller.answerSensor(sensor.id,true)},{controller.answerSensor(sensor.id,false)},
  {sensor.callId?.let(actions.dialIncident)?:actions.dial()},preview=false,connected=controller.state.connectionProblem==null)
}

/** 긴급 시트 맨 위 한 줄(12/12). 가는 중에는 누구에게 가는지와 수락 시각을 여기 적고 본문의 큰 제목은 없앤다. */
private fun callSheetTitle(c:WorkerCall,stage:CallStage?)=when(stage){CallStage.GOING->"${c.subjectName} 님에게 가는 중 · ${clockText(c.acceptedAt)} 수락";else->"긴급 대응"}
private fun sheetTitle(route:String)=when{
 route.startsWith("ack:")->"본인 응답"
 route=="call-failed"->"호출 확인 필요"
 route=="signal-response"->"본인 응답 전달"
 route.startsWith("report:")->"사고 경위 보고서"
 route.startsWith("call:")->"긴급 대응"
 route.startsWith("risk:")->"위험 신고 상세"
 route.startsWith("prompt:")->"작업 중 확인"
 route.startsWith("event:")->"원본 기록과 정정"
 else->mapOf("attendance" to "오늘의 출근","checkout" to "퇴근","checklist" to "작업 전 확인","peer" to "작업 전 확인","profile" to "내 작업 정보","connect" to "실제 현장 연결","site" to "나의 현장","requests" to "안전 확인 알림","privacy" to "기록과 개인정보","temperature" to "나의 안전 온도","guide" to "안전 감지 이용 안내","traces" to "감지 시험 기록","reset" to "체험 기록 초기화","disconnect" to "현장 연결 종료","high-risk" to "고위험 작업","task-voice" to "지금 하는 작업 말하기","high-risk-check" to "고위험 작업 확인","task-voices" to "내 작업 음성 기록","carried" to "기기 휴대 상태","notifications" to "알림 설정","export" to "기록 내보내기","corrections" to "정정 요청")[route]?:"안전고리"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AppSheet(title:String,onDismiss:()->Unit,onDial:()->Unit,tape:Boolean=false,dock:Int?=null,scrollKey:Any?=null,note:String?=null,guardShifts:Boolean=tape,strip:(dialShown:Boolean)->Boolean={true},footer:(@Composable ColumnScope.()->Unit)?=null,content:@Composable ColumnScope.()->Unit){
 val sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)
 // 긴급 시트는 버튼이 밀린 직후의 누름을 버린다(U2). 내용은 스크롤된 내용을, 아래 고정 버튼은 시트를 기준으로 잰다.
 val guard=remember(guardShifts){if(guardShifts)ShiftGuard() else null}
 val contentRegion=remember(guard){guard?.let(::ShiftRegion)}
 val footerRegion=remember(guard){guard?.let(::ShiftRegion)}
 // 화면이나 긴급 단계가 바뀌면 맨 위부터 보여 준다(앞 화면 스크롤을 이어받으면 3-6의 119가 가려진다).
 val scroll=rememberSheetScroll(scrollKey)
 // 시트 안 큰 119 버튼(Modifier.dialButton)이 보이는지. 보이는 동안은 아래 띠를 숨긴다(12/10).
 val dialShown=remember(scrollKey){mutableStateOf(false)}
 // 12/14: 일반 시트의 주 행동(PinnedAction)은 아래 고정 줄로 모은다. 긴급 시트는 단계별 footer를 그대로 쓴다.
 val pinned=remember{SheetDock()}
 val body:@Composable (Modifier)->Unit={size->
  Column(size.shiftFrame(guard).shiftRegion(footerRegion)){
   if(tape)TapeStrip()
   Row(Modifier.fillMaxWidth().padding(start=20.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){Text(title,Modifier.weight(1f),fontSize=if(tape)16.sp else 14.sp,fontWeight=FontWeight.Bold,color=if(tape)Ink else Muted,maxLines=2);IconButton(onDismiss){SLIcon("close",tint=Muted,description="닫기")}}
   CompositionLocalProvider(LocalDialShown provides dialShown,LocalSheetDock provides if(footer==null)pinned else null){ProvideShiftRegion(contentRegion){Column(Modifier.weight(1f).verticalScroll(scroll).shiftRegion(contentRegion).padding(start=20.dp,end=20.dp,top=4.dp,bottom=16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
    note?.let{SmallNote(it,amber=true)}
    content()
   }}
   val bottom=footer?:pinned.action
   if(bottom!=null)ProvideShiftRegion(footerRegion){HorizontalDivider(color=Line);Column(Modifier.fillMaxWidth().padding(start=20.dp,end=20.dp,top=10.dp,bottom=if(footer==null)12.dp else 8.dp),verticalArrangement=Arrangement.spacedBy(8.dp),content=bottom)}}
   // 일반 시트는 화면의 119 띠가 그대로 보이므로 시트 안에 다시 그리지 않는다(U15). 긴급 시트는 큰 119가 보이는 동안 띠를 숨긴다.
   if(dock==null&&strip(dialShown.value))EmergencyStrip(onDial)
  }
 }
 // 긴급 시트(3-3~3-8)는 탭을 가리고 화면 전체를 쓴다. 일반 시트는 119 띠와 탭 위까지만 덮는다(U15).
 if(dock!=null)DockedSheet(dock,onDismiss){body(Modifier.fillMaxSize())}
 // 12/12: 긴급 시트는 아래에서 올라오되 화면 전체를 쓴다. 윗부분 8%가 뒤 화면으로 비어 있었다.
 else ModalBottomSheet(onDismissRequest=onDismiss,sheetState=sheetState,shape=RectangleShape,containerColor=Color.White,dragHandle=null){body(Modifier.fillMaxWidth().fillMaxHeight())}
}

/** 일반 시트(U15). 화면의 119 띠와 탭 위까지만 덮어, 띠와 탭이 제자리에서 그대로 눌린다. 빈 곳을 누르거나 뒤로 가면 닫는다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DockedSheet(dock:Int,onDismiss:()->Unit,content:@Composable ()->Unit){
 BackHandler(onBack=onDismiss)
 val bottom=with(LocalDensity.current){dock.toDp()}
 val shown=remember{MutableTransitionState(false)}.apply{targetState=true}
 Box(Modifier.fillMaxSize().padding(bottom=bottom).testTag(DOCKED_SHEET)){
  Box(Modifier.matchParentSize().background(BottomSheetDefaults.ScrimColor).pointerInput(onDismiss){detectTapGestures{onDismiss()}})
  AnimatedVisibility(shown,Modifier.fillMaxSize(),enter=if(reduceMotion())EnterTransition.None else slideInVertically(tween(Motion.SHEET,easing=EaseOut)){it}){
   // 시트 빈 곳을 눌러도 뒤의 어두운 곳으로 넘기지 않는다.
   Box(Modifier.fillMaxSize().clip(SheetShape).background(Color.White).pointerInput(Unit){}){content()}
  }
 }
}
const val DOCKED_SHEET="docked-sheet"

@Composable private fun EditProfileSheet(s:WorkerState,onSave:(String,String,String,Int?)->Unit){
 var name by remember{mutableStateOf(s.name)};var job by remember{mutableStateOf(s.job)};var zone by remember{mutableStateOf(s.zone)};var wage by remember{mutableStateOf(if(s.wageKnown)s.wage.toString()else "")}
 if(s.preview)SLField("이름",name,{name=it})else DetailRow("이름",s.name)
 SLField("직종",job,{job=it});SLField("작업 구역",zone,{zone=it});SLField("예상 일당 · 선택",wage,{wage=it.filter(Char::isDigit).take(8)})
 SmallNote("작업 정보와 예상 일당은 다음 출근부터 바뀌어요. 이미 저장한 출근 기록은 그대로예요.")
 PinnedAction{SLButton("내 작업 정보 저장",{onSave(name,job,zone,wage.toIntOrNull())},enabled=job.isNotBlank()&&zone.isNotBlank()&&(wage.isBlank()||(wage.toIntOrNull()?:-1) in 0..10000000))}
}

// 3-1 본인 확인 15초. 탭을 숨기고 괜찮아요와 119만 크게 보여준다.
@Composable private fun SelfCheckDialog(callId:String,remaining:Long,busy:Boolean,onSafe:()->Unit,onHelp:()->Unit,onVoiceSafe:()->Unit,onDial:()->Unit,preview:Boolean,connected:Boolean){val context=LocalContext.current
 // 마이크를 쓰면 처음부터 듣는다. 안내 음성이 나오는 중에 답해도 된다.
 val canListen=remember{VoiceListener.hasMicrophone(context)&&VoiceListener.available(context)};val askHelp by rememberUpdatedState(onHelp);val sayOkay by rememberUpdatedState(onVoiceSafe)
 DisposableEffect(callId){var asked=false;SafetyAlarm.start(context,remaining*1000,SafetySpeech.SELF_CHECK,listening=canListen);val listener=VoiceListener(context,continuous=true,onPartial={},onHeard={words->if(!asked&&spokenAnswer(words)==SpokenAnswer.HELP){asked=true;askHelp()}},onSettled={words->if(!asked&&spokenAnswer(words)==SpokenAnswer.OKAY){asked=true;sayOkay()}},onGap={SafetyAlarm.pulse(context)});if(canListen)listener.start();onDispose{listener.stop();SafetyAlarm.stop()}}
 // 대화상자 창은 인셋을 받지 못하고, 상태 바 아래에서 화면 높이만큼 그려져 아래가 화면 밖으로 나간다(API 35 에뮬레이터).
 // 그래서 앱 창의 안전 영역(상태 바·내비게이션 바 제외)을 화면 좌표로 구해 대화상자가 그 밖에 걸친 만큼 비운다.
 val host=LocalView.current.rootView;val density=LocalDensity.current;val direction=LocalLayoutDirection.current
 val safe=WindowInsets.safeDrawing;val safeTop=safe.getTop(density);val safeBottom=safe.getBottom(density)
 val sides=with(density){PaddingValues(start=safe.getLeft(density,direction).toDp(),end=safe.getRight(density,direction).toDp())}
 Dialog(onDismissRequest={},properties=DialogProperties(dismissOnBackPress=false,dismissOnClickOutside=false,usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
  var edges by remember{mutableStateOf(safeTop to safeBottom)}
  Surface(Modifier.fillMaxSize().onGloballyPositioned{c->val origin=IntArray(2).also(host::getLocationOnScreen)[1];edges=dialogSafePadding(c.positionOnScreen().y.roundToInt(),c.size.height,origin+safeTop,origin+host.height-safeBottom)},color=Color.White){
   SelfCheckContent(remaining,busy,canListen,preview,onSafe,onHelp,onDial,Modifier.padding(sides).padding(top=with(density){edges.first.toDp()},bottom=with(density){edges.second.toDp()}),connected=connected)
  }
 }
}

// 남은 시간이 0이 돼도 서버가 신호를 받았으면 동료 호출은 서버가 한다. 연결이 끊겼을 때만 연결을 확인하라고 한다.
internal fun selfCheckNote(remaining:Long,preview:Boolean,connected:Boolean)=when{
 remaining>0->"응답이 없으면 안전 동료와 반장님께 알림이 가요."
 preview->"응답 시간이 지났어요. 체험이라 실제로 알리지 않아요."
 connected->"동료와 반장님께 알리고 있어요."
 else->"응답 시간이 지났어요. 동료에게 알림이 갔는지 알 수 없어요."
}

@Composable fun SelfCheckContent(remaining:Long,busy:Boolean,canListen:Boolean,preview:Boolean,onSafe:()->Unit,onHelp:()->Unit,onDial:()->Unit,modifier:Modifier=Modifier,connected:Boolean=true){
 Column(modifier.fillMaxSize()){
  TapeStrip()
  BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
   FitTimerColumn(constraints.maxHeight,Modifier.verticalScroll(rememberScrollState()).padding(start=20.dp,end=20.dp,top=SELF_TOP,bottom=SELF_BOTTOM)){
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){SLPill("시스템이 추정",amber=true,estimate=true);if(preview)SLPill("체험 모드",amber=true)}
    Text("강한 충격이 감지됐어요",fontSize=24.sp,lineHeight=31.sp,fontWeight=FontWeight.Bold,color=Ink)
    Text("안전 상태를 확인해 주세요.",fontSize=16.sp,color=Muted)
    TimerRing(remaining,Modifier.layoutId(SELF_CHECK_TIMER).testTag(SELF_CHECK_TIMER))
    Text(selfCheckNote(remaining,preview,connected),Modifier.fillMaxWidth(),fontSize=14.sp,lineHeight=22.sp,color=Muted,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
    if(canListen)NoteText("말로도 답할 수 있어요. '괜찮아요' 또는 '도와줘'",center=true)
   }
  }
  Column(Modifier.padding(start=20.dp,end=20.dp,bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
   SLButton("괜찮아요",onSafe,enabled=!busy,icon="check",color=Ok,large=true)
   SLButton("119 전화",onDial,icon="phone",color=Danger)
   GhostButton("도움이 필요해요",onHelp,enabled=!busy)
  }
 }
}

const val SELF_CHECK_TIMER="self-check-timer"
private val SELF_TOP=20.dp
private val SELF_BOTTOM=16.dp

// 3-1: 타이머 위쪽 글자를 먼저 재고 남은 높이로 원형 타이머 크기를 정한다. 큰 글자·작은 화면에서 아래 버튼이 타이머를 덮지 않게.
@Composable private fun FitTimerColumn(viewport:Int,modifier:Modifier,content:@Composable ()->Unit){
 Layout(content,modifier){measurables,constraints->
  val loose=constraints.copy(minWidth=0,minHeight=0,maxHeight=Constraints.Infinity)
  val gap=12.dp.roundToPx()
  val ringAt=measurables.indexOfFirst{it.layoutId==SELF_CHECK_TIMER}
  val above=measurables.take(ringAt).map{it.measure(loose)}
  val ring=timerRingSize(viewport-(SELF_TOP+SELF_BOTTOM).roundToPx(),above.sumOf{it.height}+gap*above.size,96.dp.roundToPx(),160.dp.roundToPx())
  val timer=measurables[ringAt].measure(Constraints.fixed(ring,ring))
  val rows=above+timer+measurables.drop(ringAt+1).map{it.measure(loose)}
  val width=constraints.maxWidth
  layout(width,rows.sumOf{it.height}+gap*(rows.size-1)){var y=0;rows.forEach{p->p.placeRelative(if(p===timer)(width-p.width)/2 else 0,y);y+=p.height+gap}}
 }
}

// 숫자는 원 크기에 맞춘다. 글자 크기 설정을 그대로 따르면 큰 글자에서 숫자가 원 밖으로 넘친다.
@Composable private fun TimerRing(remaining:Long,modifier:Modifier){
 BoxWithConstraints(modifier,contentAlignment=Alignment.Center){
  val d=maxWidth
  CircularProgressIndicator(progress={(remaining/15f).coerceIn(0f,1f)},modifier=Modifier.fillMaxSize(),color=Danger,trackColor=DangerSoft,strokeWidth=d*.075f)
  with(LocalDensity.current){Column(horizontalAlignment=Alignment.CenterHorizontally){
   // 15초 응답 창이라 두 자리면 충분하다. 시계가 어긋나도 숫자가 원 밖으로 넘치거나 줄이 바뀌지 않게 한다.
   Text("${remaining.coerceIn(0,99)}",fontSize=(d*.4f).toSp(),lineHeight=(d*.44f).toSp(),fontWeight=FontWeight.Bold,color=Danger,maxLines=1,softWrap=false)
   Text("초 남음",fontSize=maxOf(12.dp,d*.0875f).toSp(),fontWeight=FontWeight.Bold,color=Muted,maxLines=1)
  }}
 }
}
