package com.safeloop.app

import android.app.*
import android.content.*
import android.graphics.BitmapFactory
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.io.File
import java.time.Instant
import java.time.YearMonth
import java.util.UUID

/** Connected records come from NestJS. Preview records stay on this device. */
class WorkerController(private val app:Application):AndroidViewModel(app) {
 private val storage=WorkerStorage(app)
 private val session=app.getSharedPreferences("worker-session",Context.MODE_PRIVATE)
 private val monitoringPrefs=app.getSharedPreferences("safeloop",Context.MODE_PRIVATE)
 private val repository by lazy{Repository(app)}
 private val refreshMutex=Mutex()
 private var polling:Job?=null
 private var generation=0
 private var recordsMonth=YearMonth.now(koreaZone).toString()
 private var timelineDay=todayKey()
 private var openRiskId:String?=null
 private var riskPages=1
 private var timelinePages=1
 private var incidentPages=1
 var onboarding by mutableStateOf<String?>(if(session.getBoolean("hasStarted",false)||session.getBoolean("connected",false))null else "welcome");private set
 var choices by mutableStateOf<List<SiteChoice>>(emptyList());private set
 /** 로그인이 만료돼 로그인 화면으로 왔을 때 보일 이유(U4). */
 var loginNotice by mutableStateOf<String?>(null);private set
 private val photoCache=mutableMapOf<String,String>()
 private val requestIds=mutableMapOf<String,String>()

 var pendingSite by mutableStateOf<SiteChoice?>(null);private set
 var state by mutableStateOf(storage.load());private set
 var now by mutableStateOf(System.currentTimeMillis());private set
 var busy by mutableStateOf(false);private set
 // 출근 저장을 누른 시각. 위치를 읽고 저장한 뒤 다시 불러오기까지 첫 화면이 '출근하기'로 남아 저장이 안 된 것처럼 보였다.
 var checkInStartedAt by mutableStateOf(0L);private set
 fun beginCheckIn(){checkInStartedAt=System.currentTimeMillis()}
 fun endCheckIn(){checkInStartedAt=0L}
 fun savingCheckIn(at:Long)=state.todayShift==null&&at-checkInStartedAt in 0..CHECK_IN_WAIT_MS
 private val incidentActions=mutableStateMapOf<String,Boolean>()
 fun incidentBusy(id:String)=incidentActions.containsKey(id)
 private var visibleCallId:String?=null
 /** 세부를 불러올 사건. 호출 시트(call:)와 응답 확인(ack:) 모두. 응답 확인 화면은 새 호출이 밀어내도 된다. */
 private var detailCallId:String?=null
 fun trackCall(id:String?,callSheet:Boolean=true){detailCallId=id;visibleCallId=id?.takeIf{callSheet}}
 private var incidentRevision=0L
 private fun runIncidentAction(id:String,block:suspend()->Unit){
  if(incidentActions.put(id,true)!=null)return
  viewModelScope.launch {
   try { block() }
   catch(e:CancellationException){throw e}
   catch(e:Exception){handleSessionError(e);feedback=userMessage(e,"긴급 요청의 연결 상태를 확인해 주세요.")}
   finally{incidentActions.remove(id)}
  }
 }
 var pendingWrites by mutableIntStateOf(0);private set
 var feedback by mutableStateOf<String?>(null)
 var openCallId by mutableStateOf<String?>(null)
 var requestedRoute by mutableStateOf<String?>(null)
 internal var sensorCheck by mutableStateOf<LocalSensorCheck?>(null);private set
 var signalRecordingId by mutableStateOf<String?>(null);private set
 private var recordAfterSignal:String?=null
 // 지금 하는 작업 말하기: 녹음은 이 폰에만 암호화해서 둔다. 서버로 보내지 않는다.
 private val taskVault by lazy{TaskVoiceVault(app)}
 var taskVoices by mutableStateOf<List<TaskVoiceNote>>(emptyList());private set
 /** 고위험 작업 "끝나셨나요?"에 답할 차례인가. 답하기 전까지 오늘 탭에 카드로 남는다. */
 var highRiskCheckPending by mutableStateOf(false);private set
 private var checkShownFor:Long?=null
 private val preferencesListener=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
  when(key){
   "localAlert","localCallId","signalFailed","signalReply","signalReplySent","nestSiteId"->readLiveSensor()
  }
  if(key=="monitoring")state=state.copy(monitoring=monitoringPrefs.getBoolean("monitoring",false))
  if(key=="previewSignalId"&&state.preview)readPreviewSensor()
 }
 /** 동료 호출 단계에 내 폰을 마지막으로 울린 시각(U10). 사건마다 따로 센다. */
 private val remindedAt=mutableMapOf<String,Long>()
 private fun remindOwnCall(){val call=state.calls.firstOrNull{peerReminderDue(it,state.uid,now,remindedAt[it.id])}?:return;remindedAt[call.id]=now;SafetyAlarm.remind(app)}
 /** 앱이 떠 있을 때 푸시가 오면 바로 불러온다. 새 호출은 폴링과 같은 길로 화면을 열고 울린다. 실패하면 다음 폴링이 다시 한다. 다른 동작을 막지 않는다(busy를 쓰지 않음). */
 private val pushRefresh:()->Unit={if(!state.preview)viewModelScope.launch{try{refresh()}catch(e:CancellationException){throw e}catch(_:Exception){}}}
 init {
  viewModelScope.launch {
   repository.queueStatuses().collect { items -> pendingWrites=items.count{!it.state.isFinished&&repository.pendingTag() in it.tags} }
  }
  monitoringPrefs.registerOnSharedPreferenceChangeListener(preferencesListener)
  AppVisibility.refresh=pushRefresh
  if(session.getBoolean("connected",false)&&repository.hasSession&&repository.siteId.isNotEmpty()){
   val user=repository.currentUser;state=WorkerState.live(user?.uid.orEmpty(),user?.name?:"작업자").copy(siteId=repository.siteId);if(session.getBoolean("needsProfile",false))onboarding="profile";listen();registerToken()
  }else if(repository.hasSession){val user=checkNotNull(repository.currentUser);state=WorkerState.live(user.uid,user.name);onboarding="sites";reloadSites()}else if(session.getBoolean("connected",false)){onboarding="login";loginNotice=SessionExpiry.notice(app)?:expiryNotice(false);state=WorkerState.live("","작업자").copy(connectionProblem="로그인이 만료됐어요. 내 정보에서 다시 연결해 주세요.")}
  refreshMonitoring();readPreviewSensor();readLiveSensor()
  sensorCheck?.takeIf{it.reply!=null&&!it.sent}?.let{repository.scheduleSignalRecovery(it.id)}
  // 내 호출이 모두 닫히면 블루투스 신호를 끈다. 서버 새로 고침은 update()를 거치지 않으므로 상태 자체를 지켜본다(12/13 실제 폰에서 찾음).
  viewModelScope.launch{androidx.compose.runtime.snapshotFlow{!state.preview&&state.activeCalls.any{it.isSubject(state.uid)}}.collect{mine->if(!mine)BleBeacon.stop(app)}}
  viewModelScope.launch{while(isActive){now=System.currentTimeMillis();if(state.preview){
   val expired=state.calls.filter{it.stage=="self"&&it.status=="pending"&&now>=it.deadline}.map{it.id}
   if(expired.isNotEmpty()){update(state.copy(calls=state.calls.map{if(it.id in expired)it.copy(stage="peer")else it}));event("본인 응답 시간 종료","동료 확인 대기 · 체험 기록",true);previewExpiryNotice(expired,monitoringPrefs.getString("previewSignalId",null))?.let{notifyPreview("안전 확인이 필요해요","체험: 동료 확인을 기다리는 단계예요.",it)}}
   if(state.currentShift!=null)tickPrompts()
  };remindOwnCall();checkHighRisk();delay(1000)}}
 }
 private fun tickPrompts(){val next=advancePrompts(state.prompts,now);if(next==state.prompts)return
  val before=state.prompts.associateBy{it.id};update(state.copy(prompts=next))
  next.forEach{prompt->val was=before[prompt.id]?.state
   if(was=="scheduled"&&prompt.state=="pending"){notifyPreview("안전하신가요?","휴식 복귀 때라 한 번만 물어요.",prompt.id,openCall=false);SafetySpeech.say(app,SafetySpeech.CHECK_IN)}
   if(was=="pending"&&prompt.state=="unverified")event("확인 요청 응답 없음","안전 미확인",true)
  }
 }
 private fun update(next:WorkerState){state=next;if(next.preview)storage.save(next)}
 private fun event(title:String,detail:String,estimate:Boolean=false){check(state.preview);val entry=WorkerEvent(UUID.randomUUID().toString(),title,detail,estimate=estimate);update(state.copy(events=listOf(entry.copy(hash=eventHash(state.events.firstOrNull()?.hash.orEmpty(),entry)))+state.events))}
 var serverDown by mutableStateOf(false)
 // 가입·로그인 화면은 오류를 화면 위에 계속 보인다. 다시 시도하면 앞선 오류를 지운다(U28).
 private fun action(block:suspend()->Unit){if(busy)return;busy=true;feedback=staleFeedback(feedback,onboarding);viewModelScope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){handleSessionError(e);feedback=userMessage(e,"연결을 확인하고 다시 시도해 주세요.")}finally{busy=false}}}
 private fun handleSessionError(e:Exception){if(e is ApiException&&e.status==401&&!repository.hasSession&&!state.preview){generation++;polling?.cancel();photoCache.clear();requestIds.clear();pendingSite=null;onboarding="login";loginNotice=SessionExpiry.notice(app)?:expiryNotice(false);app.stopService(Intent(app,SafetyService::class.java));state=WorkerState.live("","작업자").copy(connectionProblem="로그인이 만료됐어요. 내 정보에서 다시 연결해 주세요.")}}
 val captureScope get()=if(state.preview)"preview" else "${repository.sessionId}:${repository.siteId}"
 val sessionVersion get()=generation
 fun acceptsNotification(site:String?,recipient:String?)=if(state.preview)recipient==null&&site.isNullOrBlank() else pushBelongsTo(recipient,site,repository.currentUser?.uid,repository.siteId)
 private fun requestId(key:String)=requestIds.getOrPut(key){UUID.randomUUID().toString()}
 private val sitePath get()="/sites/${repository.siteId}"
 private fun shiftId()=state.currentShift?.id?:error("먼저 출근 기록을 확인해 주세요.")
 private suspend fun changed(){if(!state.preview)try{refresh()}catch(e:CancellationException){throw e}catch(e:Exception){handleSessionError(e);if(repository.hasSession)state=state.copy(connectionProblem="저장은 했지만 최신 기록을 불러오지 못했어요. 연결되면 다시 불러와요.")}}
 fun saveWorkInfo(name:String,job:String,zone:String,wage:Int?)=action {
  require(job.isNotBlank()&&zone.isNotBlank()&&(wage==null||wage in 0..10000000)){"직종·구역과 예상 일당을 확인해 주세요."}
  if(state.preview)update(state.copy(name=name.ifBlank{"김민수"},job=job,zone=zone,wage=wage?:0,wageKnown=wage!=null))
  else{repository.request("PUT","$sitePath/profile",mapOf("occupation" to job,"zone" to zone,"expectedWage" to wage));changed()}
  feedback="작업 정보를 저장했어요. 다음 출근부터 바뀌어요."
 }
 fun verifyLocation(location:Map<String,Any?>?)=action {
  val status=if(location==null)"unverified" else repository.request("POST","$sitePath/check-location",mapOf("location" to location)).text("locationStatus")
  state=state.copy(beforeLocation=status)
 }
 fun checkIn(location:Map<String,Any?>?=null)=action {
  try{
   if(state.preview){update(state.attend().copy(prompts=if(Features.BREAK_CHECK_INS)scheduledPrompts(now) else emptyList()));event("출근 기록",state.zone)}
   else{
    // 출근 버튼을 누른 순간부터 몇 초 기압을 읽는다(폰이 손에 있을 때). 출근 저장을 기다리게 하지 않는다.
    val reading=if(Features.BAROMETER_RECORD)viewModelScope.async{runCatching{Barometer.read(app)}.getOrNull()} else null
    val saved=try{repository.request("POST","/attendances",mapOf("siteId" to repository.siteId,"location" to location))}catch(e:Exception){reading?.cancel();throw e}
    val attendanceId=(saved["attendance"] as? Map<*,*>)?.get("id") as? String
    if(reading!=null){if(attendanceId!=null)viewModelScope.launch{sendBarometer(attendanceId,reading)} else reading.cancel()}
    changed()
   }
  }finally{checkInStartedAt=0L}
  // 출근하면 넘어짐 감지를 바로 켠다. 점검·동료 찍기를 건너뛰어도 감지 없이 일하지 않게. 끄는 것은 오늘 탭에서 할 수 있다.
  val watching=!state.preview&&state.currentShift!=null&&!state.monitoring&&runCatching{startMonitoring()}.isSuccess
  feedback=when{
   state.preview->"출근을 저장했어요."
   location==null->if(watching)"출근을 저장하고 움직임 감시를 켰어요. 위치는 미확인으로 표시돼요." else "출근을 저장했어요. 위치는 미확인으로 표시돼요."
   watching->"출근을 저장하고 움직임 감시를 켰어요. 폰은 몸에 지니고 일해 주세요."
   else->"출근을 저장했어요."
  }
 }
 /** 출근 보정 기압. 기압계가 없는 폰은 그 사실만 남긴다(기종별 비율). 실패해도 출근은 그대로라 알리지 않는다. */
 private suspend fun sendBarometer(attendanceId:String,reading:Deferred<Barometer.Reading?>){
  val r=reading.await()
  if(r!=null)withContext(Dispatchers.IO){runCatching{PressureLog.record(app,"check_in",r)}}
  if(r!=null)monitoringPrefs.edit().putString("checkInHpaShift",attendanceId).putString("checkInHpa",r.hpa.toString()).putLong("checkInHpaAt",Barometer.wallClock(r.at)).apply()
  val body=when{
   r!=null->mapOf<String,Any?>("available" to true)+r.body(Barometer.wallClock(r.at))
   !Barometer.available(app)->mapOf("available" to false)
   else->return
  }
  try{repository.request("PUT","/attendances/$attendanceId/barometer",body)}catch(e:CancellationException){throw e}catch(_:Exception){}
 }
 fun checkOut(onSaved:()->Unit={})=action {
  if(state.preview){update(state.checkout());event("퇴근 기록","오늘 근무 마무리")}
  // 직접 퇴근이면 다시 불러오기 전에 감시를 먼저 끈다. 서버 퇴근 알림(6편)은 다른 곳에서 퇴근 처리된 경우에만 띄운다.
  else{repository.request("PUT","/attendances/${shiftId()}/checkout",emptyMap());app.stopService(Intent(app,SafetyService::class.java));state=state.copy(monitoring=false);changed()}
  app.stopService(Intent(app,SafetyService::class.java));state=state.copy(monitoring=false);feedback="퇴근을 저장했어요.";onSaved()
 }
 fun saveChecks(values:List<String>)=action {
  require(values.size==3&&values.all{it in listOf("확인","개선 필요","모름")}){"세 항목의 답을 모두 선택해 주세요."}
  if(state.preview){update(state.copy(checks=values));event("작업 전 확인",values.joinToString(" · "))}
  else{val fields=listOf("fallHazard","floorAndGuardrail","protectiveEquipment");repository.request("PUT","/attendances/${shiftId()}/safety-check",fields.zip(values.map{when(it){"확인"->"confirmed";"모름"->"unknown";else->"needs_attention"}}).toMap());changed()}
  feedback="작업 전 확인을 저장했어요."
 }
 fun discardCapture(path:String?) {
  if(path==null)return
  val file=File(path)
  if(file.parentFile==File(app.filesDir,"captures")&&file.extension=="jpg")deleteCapture(path)
 }
 fun checkPeer(target:String?,observed:String,localPhoto:String?,onSaved:()->Unit={})=action {
  require(observed=="착용"||observed=="미착용")
  val checked=observed=="착용"
  require(checked||localPhoto==null){"불일치 모습은 저장하지 않아요."}
  if(state.preview){update(state.copy(peerEvidence=listOfNotNull(PeerEvidence(state.uid,"preview-buddy-shift",if(checked)"checked" else "mismatch",now,localPhoto,localPhoto),PeerEvidence("preview-buddy","preview-self-shift","checked",now).takeIf{checked}),peerChecked=checked,peerStatus=if(!checked)"mismatch" else if(localPhoto!=null)"photo_confirmed" else "statement_only"));event("동료 교차 확인",if(checked)state.buddyName else "불일치 · 조치 후 다시 확인")}
  else{val originalBuddy=state.verifiedBuddyTarget(target);val image=if(checked&&localPhoto!=null)upload(localPhoto,"ppe")else null;repository.request("PUT","/attendances/$originalBuddy/peer-check",mapOf("outcome" to if(checked)"checked" else "mismatch","photoId" to image));changed()}
  feedback="동료 확인을 저장했어요.";onSaved()
 }
 fun submitRisk(title:String,zone:String,category:String,note:String,anonymous:Boolean,localPhoto:String?,finished:()->Unit)=action {
  require(zone.isNotBlank()){"위치를 입력해 주세요."}
  if(state.preview){val risk=WorkerRisk(UUID.randomUUID().toString(),title.ifBlank{"$category 위험 · $zone"},zone,note,category,photo=localPhoto,anonymous=anonymous);update(state.copy(risks=listOf(risk)+state.risks));event("위험 요소 신고",risk.title)}
  else{val key="risk:$title:$zone:$category:$note:$anonymous:$localPhoto";val body=mutableMapOf<String,Any?>("requestId" to requestId(key),"zone" to zone,"category" to categoryCode(category),"note" to note,"anonymous" to anonymous);if(title.isNotBlank())body["title"]=title;if(localPhoto!=null)body["beforePhotoId"]=upload(localPhoto,"risk_before");repository.request("POST","$sitePath/risks",body);requestIds.remove(key);changed()}
  feedback="위험 신고를 저장했어요.";finished()
 }
 fun fixRisk(id:String,path:String)=action {
  if(state.preview){update(state.copy(risks=state.risks.map{if(it.id==id)it.copy(status="resolved",afterPhoto=path,fixerName=state.name,fixedAt=now,canRecheck=false)else it}));event("위험 조치","다른 동료의 재확인 대기")}
  else{repository.request("PUT","$sitePath/risks/$id/fix",mapOf("afterPhotoId" to upload(path,"risk_after")));changed();loadRiskPhotos(id)}
  feedback="조치 사진을 저장했어요. 다른 동료의 재확인이 필요해요."
 }
 fun recheckRisk(id:String)=action {
  if(state.preview){val risk=state.risks.first{it.id==id};require(risk.fixerName!=state.name){"조치한 사람 외 동료가 확인해 주세요."};update(state.copy(risks=state.risks.map{if(it.id==id)it.copy(status="verified",verifierName=state.name,verifiedAt=now,canRecheck=false)else it}))}
  else{repository.request("PUT","$sitePath/risks/$id/recheck",emptyMap());changed()};feedback="재확인을 저장했어요."
 }
 // 체험 모드에는 다른 동료가 없어서 재확인 장면을 대신 보여준다.
 fun simulateRecheck(id:String)=action {require(state.preview);update(state.copy(risks=state.risks.map{if(it.id==id)it.copy(status="verified",verifierName=state.buddyName,verifiedAt=now)else it}));event("위험 재확인",state.buddyName+" · 체험 예시")}
 fun setCarried(enabled:Boolean)=action {
  if(!enabled){app.stopService(Intent(app,SafetyService::class.java));state=state.copy(monitoring=false)}
  if(state.preview){update(state.copy(carried=enabled,deviceState=if(enabled)"carried" else "not_carried"));event("기기 휴대 상태",if(enabled)"휴대 중" else "미휴대")}
  else{
   val id=shiftId();val reading=if(enabled)"carried" else "not_carried";val observedAt=serverInstantNow();val body=mapOf("state" to reading,"observedAt" to observedAt)
   try{repository.request("PUT","/attendances/$id/device-status",body)}catch(e:java.io.IOException){
    if(enabled||(e is ApiException&&!e.retryable))throw e
    // 감시는 이미 껐다. 서버와 화면이 "휴대 중"으로 남지 않게 이 폰에 먼저 반영하고, 연결되면 보낸다(U5).
    repository.queueRequest("PUT","/attendances/$id/device-status",body)
    monitoringPrefs.edit().putString(PendingInput.DEVICE,pendingDevice(id,reading,observedAt)).putString("deviceState",reading).apply()
    state=state.copy(carried=false,deviceState=reading);feedback="연결되지 않아 '휴대하지 않음'을 이 폰에만 남겼어요. 연결되면 보내요."
    return@action
   }
   monitoringPrefs.edit().remove(PendingInput.DEVICE).apply();changed()
  }
 }
 fun setMonitoring(enabled:Boolean)=action {
  require(!enabled||state.currentShift!=null){"먼저 출근을 기록해 주세요."}
  if(enabled)startMonitoring() else{monitoringPrefs.edit().putBoolean("previewMonitoring",state.preview).putString("attendanceId",state.currentShift?.id).putString("deviceState",state.deviceState).apply();app.stopService(Intent(app,SafetyService::class.java));update(state.copy(monitoring=false))}
 feedback=when{!enabled->"움직임 감시를 종료했어요.";state.preview->"감시 중에는 휴대폰을 몸에 휴대해 주세요.";else->"감시 중에는 휴대폰을 몸에 휴대해 주세요. 위치 권한이 있으면 최근 위치를 현장 반장이 도면에서 보고, 동료를 부를 때도 써요."}
 }
 // 감시를 켜는 것은 지금 폰을 몸에 지녔다는 뜻이다. 휴대 상태를 따로 누르지 않아도 휴대 중으로 보낸다.
 private suspend fun startMonitoring(){
  monitoringPrefs.edit().putBoolean("previewMonitoring",state.preview).putString("attendanceId",state.currentShift?.id).putString("deviceState","carried").apply()
  if(!state.preview)repository.request("PUT","/attendances/${shiftId()}/device-status",mapOf("state" to "carried","observedAt" to serverInstantNow()))
  ContextCompat.startForegroundService(app,Intent(app,SafetyService::class.java))
  update(state.copy(monitoring=true,carried=true,deviceState="carried"))
 }
 fun highRisk(task:String?)=action {
  // 연결 모드와 같이, 시작·끝 버튼을 누른 사람에게 "안전하신가요?"를 다시 묻지 않는다.
  if(state.preview){require(state.currentShift!=null);update(state.copy(highRiskTask=task,highRiskStartedAt=task?.let{now}));event("고위험 작업",task?.let(::highRiskLabel)?:"종료")}
  else{repository.request("PUT","/attendances/${shiftId()}/high-risk",mapOf("task" to task));changed()};monitoringPrefs.edit().putString("highRiskTask",task).apply()
 }
 /** 고위험 작업을 시작하고 정해진 시간이 지나면 "끝나셨나요?"를 한 번 띄우고 알림을 보낸다. 1초마다 부른다. */
 private fun checkHighRisk(){
  if(!Features.HIGH_RISK_END_CHECK)return
  val due=highRiskCheckDue(state.highRiskStartedAt,monitoringPrefs.getLong("highRiskAnswerAt",0L).takeIf{it>0})
  val open=due!=null&&state.highRiskTask!=null&&state.currentShift!=null&&now>=due
  if(open!=highRiskCheckPending)highRiskCheckPending=open
  // 앱이 떠 있으면 확인 화면으로 바로 넘어가므로 알림을 겹쳐 띄우지 않는다. 답하기 전까지 오늘 탭에 카드가 남는다.
  if(open&&checkShownFor!=due){checkShownFor=due;requestedRoute="high-risk-check";if(!AppVisibility.visible)notifyHighRiskCheck()}
 }
 fun answerHighRiskCheck(answer:EndAnswer){when(answer){
  EndAnswer.ENDED->{monitoringPrefs.edit().remove("highRiskAnswerAt").apply();highRiskCheckPending=false;highRisk(null)}
  EndAnswer.CONTINUING->{monitoringPrefs.edit().putLong("highRiskAnswerAt",now).apply();highRiskCheckPending=false;if(state.preview)event("고위험 작업 계속",highRiskLabel(state.highRiskTask)+" · 본인 응답");feedback="${HIGH_RISK_RECHECK_MS/60_000}분 뒤에 다시 물어볼게요."}
  EndAnswer.UNKNOWN->feedback="잘 못 알아들었어요. 버튼으로 골라 주세요."
 }}
 private fun notifyHighRiskCheck(){
  val nm=app.getSystemService(NotificationManager::class.java)
  nm.createNotificationChannel(NotificationChannel("checks","작업 중 확인",NotificationManager.IMPORTANCE_DEFAULT))
  val open=PendingIntent.getActivity(app,7301,Intent(app,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  runCatching{nm.notify(7301,NotificationCompat.Builder(app,"checks").setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle((if(state.preview)"[체험] " else "")+"고위험 작업 끝나셨나요?").setContentText(highRiskLabel(state.highRiskTask)+" · 버튼이나 말로 답해 주세요.").setContentIntent(open).setAutoCancel(true).build())}
 }
 fun loadTaskVoices(){val owner=captureScope;viewModelScope.launch{taskVoices=withContext(Dispatchers.IO){runCatching{taskVault.list(owner)}.getOrDefault(emptyList())}}}
 /** 녹음을 이 폰에만 저장하고, 고위험 작업이면 기존 고위험 작업 모드를 켠다. 말한 글자는 저장하지 않는다. */
 fun keepTaskVoice(pcm:ByteArray,task:String?,heardOnDevice:Boolean){val owner=captureScope;viewModelScope.launch{
  val saved=withContext(Dispatchers.IO){runCatching{taskVault.save(pcm,task,owner,heardOnDevice)}.getOrNull()}
  if(saved==null){feedback="녹음을 저장하지 못했어요.";return@launch}
  if(state.preview)event("작업 음성 기록",taskVoiceLabel(task)+" · 이 폰에만 저장")
  taskVoices=withContext(Dispatchers.IO){runCatching{taskVault.list(owner)}.getOrDefault(emptyList())}
  if(task!=null&&state.currentShift!=null&&state.highRiskTask!=task)highRisk(task)
  feedback=if(task!=null)"녹음을 이 폰에만 저장하고 고위험 작업으로 기록했어요." else "녹음을 이 폰에만 저장했어요."
 }}
 suspend fun playableTaskVoice(note:TaskVoiceNote)=withContext(Dispatchers.IO){taskVault.playable(note)}
 fun answerPrompt(id:String,answer:String)=action {
  if(state.preview){
   update(state.copy(prompts=state.prompts.map{if(it.id==id)it.copy(state="answered",response=answer)else it}))
   event("작업 중 상태 응답",if(answer=="okay")"괜찮아요" else "도움이 필요해요")
   if(answer=="help_needed"&&state.activeCalls.none{it.isSubject(state.uid)}){
    val call=WorkerCall(UUID.randomUUID().toString(),subject=state.uid,subjectName=state.name,zone=state.zone,stage="peer",createdAt=now,manual=true,workerResponse="help_needed",respondedAt=now)
    update(state.copy(calls=listOf(call)+state.calls))
   }
  }else{repository.request("PUT","/attendances/${shiftId()}/check-ins/$id",mapOf("response" to answer));app.getSystemService(NotificationManager::class.java).cancel(promptSlot(id).hashCode());changed()}
  if(answer=="help_needed")state.activeCalls.firstOrNull{it.isSubject(state.uid)}?.let{requestedRoute="call:${it.id}"}
 }
 fun notificationPreferences(emergency:Boolean,site:Boolean)=action {
  if(state.preview)update(state.copy(emergencyPush=emergency,sitePush=site))else{repository.request("PUT","/me/notification-preferences",mapOf("emergencyPush" to emergency,"sitePush" to site));changed()}
 }
 @Suppress("DEPRECATION") fun refreshMonitoring(){
  val active=(app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(100).any{it.service.className==SafetyService::class.java.name}
  val p=monitoringPrefs
  if(!active&&p.getBoolean("monitoring",false)){
   // 감시가 켜져 있다고 남았는데 서비스가 없다: 앱 프로세스가 죽었다. 화면이 켜짐으로 남지 않게, 앱을 연 지금 다시 켠다(U9).
   if(shouldRestartMonitoring(p.getString("deviceState",null),p.getString("attendanceId",null),p.getBoolean("previewMonitoring",false),state.preview)&&(state.preview||repository.hasSession)){
    if(runCatching{ContextCompat.startForegroundService(app,Intent(app,SafetyService::class.java))}.isSuccess){state=state.copy(monitoring=true);feedback="움직임 감시가 꺼져 있어서 다시 켰어요.";return}
    // 화면이 뒤에 있어 지금 켤 수 없으면 다음에 앱이 앞에 올 때 다시 시도한다.
   }else{p.edit().putBoolean("monitoring",false).apply();MonitoringBoot.clear(app)}
  }
  state=state.copy(monitoring=active)
 }
 private fun readLiveSensor(){
  val previous=sensorCheck
  val current=if(state.preview)null else repository.sensorCheck()
  if(current==previous)return
  sensorCheck=current
  if(current==null)return
  now=System.currentTimeMillis()
  val callId=current.callId
  if(current.failed&&previous?.failed!=true){
   if(current.reply==null)requestedRoute="call-failed"
   else feedback="응답 전달을 확인하지 못했어요. 다시 시도하거나 119에 직접 연락해 주세요."
  }
  if(callId!=null&&current.sent&&previous?.id==current.id&&!previous.sent){
   app.getSystemService(NotificationManager::class.java).cancel(103)
   if(current.reply=="help_needed"){
    if(recordAfterSignal==current.id){signalRecordingId=callId;recordAfterSignal=null}
    requestedRoute="call:$callId"
   }else{
    openCall(callId)
    requestedRoute="signal-sent"
    feedback="괜찮다는 응답을 서버에 전달했어요."
   }
  // 앱을 처음 켤 때(previous==null)는 저장된 마지막 신호를 읽는다. 그 사건이 이미 끝났으면 열지 않는다.
  }else if(callId!=null&&callId!=previous?.callId&&current.reply==null)openCall(callId,onlyIfOpen=previous==null)
 }
 fun openSensorNotification(id:String){
  readLiveSensor()
  val check=sensorCheck?.takeIf{it.id==id}?:return
  if(check.canAnswer(System.currentTimeMillis()))return
  when{
   check.reply!=null&&!check.sent->requestedRoute="signal-response"
   check.callId!=null->openCall(check.callId)
   check.failed->requestedRoute="call-failed"
  }
 }
 fun answerSensor(id:String,help:Boolean){
  val answeredAt=System.currentTimeMillis()
  if(sensorCheck?.takeIf{it.id==id}?.canAnswer(answeredAt)!=true)return
  if(!repository.saveSignalReply(id,if(help)"help_needed" else "okay",answeredAt)){
   feedback="응답을 저장하지 못했어요. 다시 시도하거나 119에 직접 연락해 주세요."
   return
  }
  if(help)recordAfterSignal=id
  requestedRoute="signal-response"
  // 답했으니 "괜찮으세요?" 알림은 보내기 전이어도 지운다.
  app.getSystemService(NotificationManager::class.java).cancel(103)
  val expected=repository.identity
  if(sensorCheck?.callId!=null)viewModelScope.launch{
   try{repository.recoverSignal(id,expected)}catch(e:CancellationException){throw e}catch(_:java.io.IOException){}
  }
 }
 fun takeSignalRecording(){signalRecordingId=null}
 private fun readPreviewSensor(){if(!state.preview)return;val id=monitoringPrefs.getString("previewSignalId",null)?:return;if(monitoringPrefs.getString("previewProcessed",null)==id)return;val at=monitoringPrefs.getLong("previewSignalAt",now);update(state.copy(calls=listOf(WorkerCall(id,subject=state.uid,subjectName=state.name,zone=freshGuess(monitoringPrefs.getString("siteGuess",null),monitoringPrefs.getLong("siteGuessAt",0),at)?:state.zone,deadline=at+15000,createdAt=at,peakG=monitoringPrefs.getFloat("previewSignalPeak",0f).takeIf{it>0f}?.toDouble(),dropMeters=monitoringPrefs.getFloat("previewSignalDrop",0f).takeIf{it>0f}?.toDouble(),assessment=monitoringPrefs.getString("previewSignalAssessment",null)))+state.calls));event("이상 움직임 감지","센서 추정 신호",true);monitoringPrefs.edit().putString("previewProcessed",id).apply()}
 fun simulateSelf(){if(!state.preview)return;update(state.copy(calls=state.calls.map{if(it.isSubject(state.uid)&&it.status!="closed")it.copy(status="closed",resolution="worker_confirmed_okay")else it}));val call=WorkerCall(UUID.randomUUID().toString(),subject=state.uid,subjectName=state.name,zone=state.zone,createdAt=now);update(state.copy(calls=listOf(call)+state.calls));event("체험 이상 신호","사고 확정 아님",true);notifyPreview("괜찮으세요?","15초 안에 안전 상태를 확인해 주세요.",call.id)}
 /** 말로 괜찮다고 답한 경우. 사람의 응답이지만 터치와 구분해 남긴다. */
 fun respondByVoice(callId:String){if(state.preview)event("본인 음성 응답","괜찮다고 말함");respond(callId,"safe")}
 fun noteVideo(seconds:Int){if(state.preview&&seconds>0)event("상황 영상 저장","소리 없이 ${seconds}초 · 이 폰에만 저장")}
 fun simulatePrompt(){if(!state.preview)return;val prompt=WorkPrompt(UUID.randomUUID().toString(),"break_return",now,"pending");update(state.copy(prompts=state.prompts+prompt));requestedRoute="prompt:${prompt.id}"}
 fun simulateIncoming(){if(!state.preview)return;val call=WorkerCall(UUID.randomUUID().toString(),subject="preview-buddy",subjectName=state.buddyName,zone=state.buddyZone,stage="peer",createdAt=now);update(state.copy(calls=listOf(call)+state.calls));openCallId=call.id}
 fun respond(callId:String,response:String,localPhoto:String?=null)=runIncidentAction(callId) {
  val call=state.calls.firstOrNull{it.id==callId}?:error("요청 정보를 다시 불러와 주세요.")
  var queued=false
  if(state.preview){val next=when{
   response=="safe"->{require(call.isSubject(state.uid));if((call.stage=="self"&&now<call.deadline)||call.acceptedBy==null)call.copy(status="closed",resolution="worker_confirmed_okay",respondedAt=now)else call.copy(workerResponse="okay",respondedAt=now)}
   // 체험 모드도 본인이 도움을 요청한 응답으로 남긴다. 무응답(안전 미확인)과 구분한다(U29).
   response=="help"->call.copy(stage="peer",workerResponse="help_needed",respondedAt=now)
   response=="accepted"->call.accept(state.uid).copy(acceptedAt=now)
   response=="arrived"->call.arrive(state.uid)
   response=="declined"->call.copy(recipients=call.recipients.map{if(it.id==state.uid)it.copy(declinedAt=now) else it})
   response=="retry"->call.copy(serverStatus="calling")
   response.startsWith("observe:")->call.observe(state.uid,response.substringAfter(':'))
   response.startsWith("finish:")->call.verify(state.uid,localPhoto,response.substringAfter(':'))
   else->error("지원하지 않는 응답이에요.")
  };update(state.copy(calls=state.calls.map{if(it.id==callId)next else it}));event(responseLabel(response),call.subjectName)}
  else{val path="/incidents/$callId";val result=when{
   response=="safe"||response=="help"->{val key="$callId:$response";val answer=if(response=="safe")"okay" else "help_needed";val id=requestId(key);val body=mapOf("requestId" to id,"response" to answer)
    try{repository.request("PUT","$path/worker-response",body).also{requestIds.remove(key);if(monitoringPrefs.getString(PendingInput.ANSWER,null)?.startsWith("$callId|")==true)monitoringPrefs.edit().remove(PendingInput.ANSWER).apply()}}catch(e:java.io.IOException){
     if(e is ApiException&&!e.retryable)throw e
     // 응답을 버리지 않는다. 같은 requestId로 연결되면 보내고, 그 사이 화면은 이 폰의 응답을 보인다(U6).
     val at=System.currentTimeMillis()
     repository.queueRequest("PUT","$path/worker-response",body)
     monitoringPrefs.edit().putString(PendingInput.ANSWER,pendingAnswer(callId,answer,id,at)).apply()
     state=state.copy(calls=state.calls.map{if(it.id==callId)it.answeredOffline(answer,at) else it})
     queued=true;null
    }}
   response=="accepted"->repository.request("PUT","$path/accept",emptyMap())
   response=="arrived"->repository.request("PUT","$path/arrival",emptyMap())
   // 갈 수 없다는 답. 서버가 같이 부른 사람을 기다리거나 다음 사람을 부른다.
   response=="declined"->repository.request("PUT","$path/decline",emptyMap())
   response=="retry"->repository.request("PUT","$path/retry",emptyMap())
   response.startsWith("observe:")->repository.request("PUT","$path/observation",mapOf("condition" to response.substringAfter(':')))
   response.startsWith("finish:")->{val body=mutableMapOf<String,Any?>("reason" to response.substringAfter(':'));if(localPhoto!=null)body["photoId"]=upload(localPhoto,"incident_scene");repository.request("PUT","$path/resolution",body)}
   else->error("지원하지 않는 응답이에요.")
  };if(result!=null){rememberCall(result.obj("incident"));viewModelScope.launch{changed()}}}
  answeredSensorAlert(callId,response,state.preview,monitoringPrefs.getString("localAlert",null),monitoringPrefs.getString("localCallId",null))?.let{val edit=monitoringPrefs.edit().putString("ackAlert",it);if(response=="safe")edit.putLong("safeAnswerAt",System.currentTimeMillis());edit.apply();app.getSystemService(NotificationManager::class.java).cancel(103)}
  if(response=="safe")requestedRoute="ack:$callId"
  if(response=="help")requestedRoute="call:$callId"
  app.getSystemService(NotificationManager::class.java).cancel(callId.hashCode())
  feedback=when{
   // 저장되면 화면이 다음 단계로 바뀐다. 따로 띄우면 경고처럼 보인다(12편).
   !queued->null
   response=="safe"->"연결되지 않아 이 폰에 저장했어요. 연결되면 바로 보내요."
   else->"연결되지 않아 도움 요청을 이 폰에 저장했어요. 연결되면 바로 보내요. 급하면 119를 누르세요."
  }
 }
 private suspend fun upload(path:String,purpose:String):String{val key="$purpose:$path";photoCache[key]?.let{return it};val bitmap=withContext(Dispatchers.IO){BitmapFactory.decodeFile(path)}?:error("촬영 사진을 읽을 수 없어요.");return try{repository.upload(bitmap,purpose).also{id->photoCache[key]=id;uploadOriginal(path,id)}}finally{bitmap.recycle()}}
 // 원본 저장이 실패해도 얼굴을 가린 사진은 이미 기록에 들어갔으므로 흐름을 막지 않는다.
 private suspend fun uploadOriginal(path:String,id:String){val original=originalPathOf(path);if(!java.io.File(original).exists())return;val bitmap=withContext(Dispatchers.IO){BitmapFactory.decodeFile(original)}?:return;try{repository.uploadOriginal(id,bitmap)}catch(e:CancellationException){throw e}catch(_:Exception){}finally{bitmap.recycle()}}
 fun beginOnboarding(stage:String) {
  if(!state.preview && stage in setOf("code","sites") && state.hasSiteObligation()) {
   feedback="근무나 긴급 대응을 마친 뒤 현장을 바꿀 수 있어요.";return
  }
  onboarding = stage; pendingSite=null; choices=emptyList() }
 fun finishOnboarding() {
  session.edit().putBoolean("hasStarted",true).apply()
  onboarding=null
 }
 fun authenticate(email:String,password:String,name:String,signUp:Boolean)=action {
  serverDown=false
  try{if(signUp) repository.signUp(email.trim(),password,name.trim()) else repository.signIn(email.trim(),password)}
  catch(e:java.io.IOException){if(e is ApiException)throw e;serverDown=true;throw java.io.IOException("인터넷에 연결할 수 없어요.",e)}
  session.edit().putBoolean("connected",false).apply()
  SessionExpiry.clear(app);loginNotice=null
  generation++;polling?.cancel();photoCache.clear();requestIds.clear()
  val user=checkNotNull(repository.currentUser)
  state=WorkerState.live(user.uid,user.name)
  onboarding="sites"
  loadSites()
 }
 private suspend fun loadSites() {
  choices=repository.get("/sites/mine").rows("sites").map{
   SiteChoice(it.text("id"),it.text("name"),it.text("code"),it.text("foremanName"))
  }
  when(choices.size){
   0->onboarding="code"
   1->activateSite(choices.single().id)
   else->onboarding="sites"
  }
 }
 fun reloadSites()=action{loadSites()}
 fun chooseSite(id:String)=action { activateSite(id) }
 fun lookup(code:String)=action {
  val found=repository.request("POST","/sites/lookup",mapOf("code" to code.trim())).obj("site")
  pendingSite=SiteChoice(found.text("id"),found.text("name"),code.trim(),found.text("foremanName"))
 }
 fun joinPending()=action {
  val found=checkNotNull(pendingSite)
  ensureCanSwitch(found.id)
  repository.request("POST","/sites/${found.id}/join",mapOf("code" to found.code))
  activateSite(found.id)
 }
 private suspend fun ensureCanSwitch(id:String){
  val previous=repository.siteId
  if(previous.isBlank()||previous==id||state.preview)return
  val attendance=repository.get("/attendances/today?siteId=$previous").obj("attendance")
  val calls=repository.get("/incidents/active?siteId=$previous").rows("incidents")
  val uid=repository.currentUser?.uid
  require(!(attendance.isNotEmpty()&&attendance["checkedOutAt"]==null)&&calls.none{it["workerId"]==uid||it["responderId"]==uid}){
   "근무나 긴급 대응을 마친 뒤 현장을 바꿀 수 있어요."
  }
 }
 private suspend fun activateSite(id:String) {
  ensureCanSwitch(id)
  val site=repository.get("/sites/mine").rows("sites").first{it.text("id")==id}
  val user=checkNotNull(repository.currentUser)
  app.stopService(Intent(app,SafetyService::class.java));generation++;polling?.cancel()
  photoCache.clear();requestIds.clear();pendingSite=null;repository.siteId=id
  recordsMonth=YearMonth.now(koreaZone).toString();timelineDay=todayKey();riskPages=1;timelinePages=1;incidentPages=1
  state=WorkerState.live(user.uid,user.name).copy(siteId=id,site=site.text("name"),job=site.text("occupation"),zone=site.text("zone"))
  val needsProfile=site.text("occupation").isBlank()||site.text("zone").isBlank()
  session.edit().putBoolean("connected",true).putBoolean("needsProfile",needsProfile).apply()
  onboarding=if(needsProfile)"profile" else if(!session.getBoolean("hasStarted",false))"permissions" else null
  listen();changed();registerToken()
 }
 fun finishProfile(job:String,zone:String,wage:Int?)=action {
  if(state.preview){update(state.copy(job=job.trim(),zone=zone.trim(),wage=wage?:0,wageKnown=wage!=null));onboarding="permissions";return@action}
  repository.request("PUT","$sitePath/profile",mapOf("occupation" to job.trim(),"zone" to zone.trim(),"expectedWage" to wage))
  session.edit().putBoolean("needsProfile",false).apply()
  onboarding="permissions";changed()
 }
 fun cancelSiteConfirmation(){pendingSite=null}
 // 서버에 닿지 않으면 입력한 이름으로 체험 모드를 시작한다. 실제 가입으로 표시하지 않는다.
 fun continueOffline(name:String)=action {serverDown=false;feedback=null;enterPreview();if(name.isNotBlank())update(state.copy(name=name.trim()));onboarding="profile"}
 fun usePreview()=action {enterPreview()}
 fun changeServer(url:String)=action {val clean=url.trim().trimEnd('/');NestHttp(clean,BuildConfig.DEBUG);repository.serverUrl=clean;serverDown=false;feedback="서버 주소를 저장했어요. 다시 시도해 주세요."}
 private suspend fun enterPreview() {
  generation++;polling?.cancel();app.stopService(Intent(app,SafetyService::class.java))
  try {repository.logout()} finally {
   session.edit().putBoolean("connected",false).putBoolean("needsProfile",false).apply()
   state=storage.load().copy(monitoring=false);pendingSite=null;choices=emptyList()
   photoCache.clear();requestIds.clear();finishOnboarding()
  }
 }
 // 체험 기록이 쓰던 사진·상황 영상도 함께 지운다(U22). 연결 모드에서 남겨 둔 파일은 체험 기록이 쓰지 않으므로 남는다.
 fun resetPreview(){if(!state.preview)return;app.stopService(Intent(app,SafetyService::class.java));val media=previewMedia(state,app.filesDir);update(WorkerState.preview());runCatching{taskVault.wipe()};viewModelScope.launch(Dispatchers.IO){runCatching{media.delete()}};taskVoices=emptyList();feedback="체험 기록을 초기화했어요."}
 /** 연결 종료 전에 물을 이 폰의 사진·상황 영상(U22). 체험 기록과 현장 사진(따로 보관 기간이 있음)이 쓰는 것은 빼고 센다. */
 internal fun connectedMedia(siteShots:Collection<String> =emptyList()):LocalMedia=if(state.preview)LocalMedia() else localMedia(app.filesDir,previewMedia(storage.load(),app.filesDir).paths+siteShots.map{java.io.File(it).absolutePath})
 /** 연결을 끝내며 이 폰의 사진·상황 영상을 지운다. 서버 기록은 지우지 않는다. */
 internal fun usePreviewDeleting(media:LocalMedia)=action {withContext(Dispatchers.IO){runCatching{media.delete()}};enterPreview();feedback="이 폰의 사진·상황 영상을 지우고 체험 모드로 바꿨어요."}
 fun emergency(incidentId:String?=null){if(state.preview){event("119 전화 화면 열기","실제 통화·접수 여부는 확인하지 않음");incidentId?.let{id->update(state.copy(calls=state.calls.map{if(it.id==id)it.copy(dialTimes=it.dialTimes+now)else it}))};return};if(!repository.hasSession||repository.siteId.isBlank()){feedback="전화 화면을 열었지만 로그인·현장 연결을 확인할 수 없어 기록은 저장하지 못했어요.";return};val activeId=incidentId?.takeUnless{id->state.calls.any{it.id==id&&it.status=="closed"}}
  val path=if(activeId==null)"$sitePath/dial-intents" else "/incidents/$activeId/dial-intent"
  runCatching{repository.queueRequest(if(activeId==null)"POST" else "PUT",path,mapOf("requestId" to UUID.randomUUID().toString(),"openedAt" to Instant.now().toString()))}.onFailure{feedback="전화 화면은 열었지만 기록 저장을 예약하지 못했어요."}}
 fun retrySignal()=action {
  val body=monitoringPrefs.getString("pendingSignal",null)
  val sameSession=monitoringPrefs.getString("signalSession",null)==repository.sessionId&&monitoringPrefs.getString("signalSite",null)==repository.siteId
  val check=sensorCheck
  if(sameSession&&(body!=null||(check?.reply!=null&&!check.sent))){
   val key=check?.id?:org.json.JSONObject(body!!).getString("requestId")
   val recovered=repository.recoverSignal(key,repository.identity)
   if(recovered!=null&&check?.reply==null){openCall(recovered);requestedRoute="call:$recovered"}
  }else{
   refresh()
   val ongoing=state.activeCalls.firstOrNull{it.isSubject(state.uid)}
   if(ongoing!=null)requestedRoute="call:${ongoing.id}" else feedback="진행 중인 호출을 찾지 못했어요. 주변 동료나 반장님께 직접 연락해 주세요."
  }
 }
 fun openNotice(type:String,id:String?){when(type){"risk_action"->if(id!=null){requestedRoute="risk:$id"};"work_prompt"->if(id!=null){refreshNow();requestedRoute="prompt:$id"};"high_risk","high_risk_end"->{refreshNow();requestedRoute="peer"};"buddy_changed"->{refreshNow();requestedRoute="page:today"};"correction_reviewed"->{refreshNow();requestedRoute="page:corrections"};"safety_review"->feedback="안전점검 검토 요청이에요. 반장은 관리자 화면에서 확인해 주세요."}}

 /** 폴링으로 받은 호출 화면이 실제로 떠 있으면 열람으로 남긴다. 알림을 누르지 않고 화면으로 본 경우에도 반장 웹의 `열람` 칸이 비지 않게. */
 fun markOpened(call:WorkerCall){
  if(state.preview||call.status=="closed")return
  val me=call.recipients.firstOrNull{it.id==state.uid}?:return
  if(me.openedAt!=null)return
  repository.queueRequest("PUT","/incidents/${call.id}/receipt",mapOf("stage" to "opened","occurredAt" to Instant.now().toString()))
 }
 /** onlyIfOpen이면 서버에서 아직 끝나지 않은 사건일 때만 화면을 연다. 끝난 사건 화면이 앱을 켤 때마다 뜨지 않게 한다. */
 fun openCall(id:String,onlyIfOpen:Boolean=false){
  if(!onlyIfOpen)openCallId=id
  if(state.preview)return
  val openedAt=Instant.now().toString()
  val version=generation
  viewModelScope.launch {
   try {
    val call=repository.get("/incidents/$id").obj("incident")
    if(version!=generation)return@launch
    rememberCall(call)
    if(onlyIfOpen){if(call["closedAt"]!=null)return@launch;if(openCallId==null)openCallId=id}
    if(call["closedAt"]==null&&call.rows("recipients").any{it.text("userId")==state.uid}){
     repository.queueRequest("PUT","/incidents/$id/receipt",mapOf("stage" to "opened","occurredAt" to openedAt))
    }
    loadVerificationPhoto(id)
   }catch(e:CancellationException){throw e}catch(e:Exception){if(version==generation&&!onlyIfOpen)feedback=e.localizedMessage?:"호출을 열 수 없어요."}
  }
 }
 fun loadVerificationPhoto(callId:String){val call=state.calls.firstOrNull{it.id==callId}?:return;if(state.preview||call.photoId==null||call.photo!=null)return;val version=generation;viewModelScope.launch{try{val path=cachedPhoto(call.photoId);if(version==generation&&!state.preview)state=state.copy(calls=state.calls.map{if(it.id==callId)it.copy(photo=path)else it})}catch(e:CancellationException){throw e}catch(e:Exception){if(version==generation)feedback="사진을 불러오지 못했어요."}}}
 fun loadRiskPhotos(id:String){if(state.preview)return;openRiskId=id;val version=generation;viewModelScope.launch{try{val risk=repository.get("$sitePath/risks/$id").obj("risk");val before=risk.nullText("beforePhotoId")?.let{cachedPhoto(it)};val after=risk.nullText("afterPhotoId")?.let{cachedPhoto(it)};if(version==generation&&openRiskId==id&&!state.preview)state=state.copy(selectedRisk=mapRisk(risk).copy(photo=before,afterPhoto=after))}catch(e:CancellationException){throw e}catch(e:Exception){if(version==generation)feedback="신고 사진을 불러오지 못했어요."}}}
 fun closeRisk(id:String){
  if(openRiskId==id){openRiskId=null;state=state.copy(selectedRisk=null)}
 }
 fun loadPeerPhotos(){if(state.preview)return;val version=generation;viewModelScope.launch{try{val ids=state.peerEvidence.mapNotNull{it.photoId};ids.forEach{cachedPhoto(it)};if(version==generation&&!state.preview)state=state.copy(peerEvidence=state.peerEvidence.map{it.copy(photo=photoCache[it.photoId])})}catch(e:CancellationException){throw e}catch(e:Exception){if(version==generation)feedback="확인 사진을 불러오지 못했어요."}}}
 private suspend fun cachedPhoto(id:String):String{photoCache[id]?.let{return it};val version=generation;val bytes=repository.photo(id);if(version!=generation)throw CancellationException();val file=withContext(Dispatchers.IO){File(app.cacheDir,"nest-media").apply{mkdirs()}.let{File(it,"${UUID.randomUUID()}.jpg")}.apply{writeBytes(bytes)}};if(version!=generation){file.delete();throw CancellationException()};photoCache[id]=file.path;return file.path}

 suspend fun incidentReport(id:String)=repository.get("$sitePath/reports/incidents/$id")
 suspend fun reportPhoto(id:String)=cachedPhoto(id)
 suspend fun report(path:String):ByteArray=repository.report(path)
 fun loadMonth(month:String){val next=YearMonth.parse(month).toString();if(next!=recordsMonth)incidentPages=1;recordsMonth=next;if(!state.preview)action{refresh()}}
 fun loadDay(day:String){if(day!=timelineDay){timelinePages=1;if(!state.preview)state=state.copy(events=emptyList(),nextTimeline=null)};timelineDay=day;if(!state.preview)action{refresh()}}
 fun refreshNow(){if(!state.preview)action{refresh()}}
 fun correctEvent(id:String,note:String)=action{require(note.isNotBlank());if(state.preview){update(state.copy(correctionsByEvent=state.correctionsByEvent+(id to (state.correctionsByEvent[id].orEmpty()+correctionText("pending",note,null)))));event("정정 요청",note)}else{val key="correction:$id:$note";val site=state.events.firstOrNull{it.id==id&&it.canCorrect}?.siteId?.takeIf{it.isNotBlank()}?:error("선택한 안전 기록을 다시 열어 주세요.");repository.request("POST","/sites/$site/timeline/$id/corrections",mapOf("requestId" to requestId(key),"note" to note));requestIds.remove(key);changed()};feedback="원본을 보존하고 정정 요청을 저장했어요."}
 fun loadMoreRisks()=action{if(state.nextRisks!=null){riskPages++;refresh()}}
 fun loadMoreTimeline()=action{if(state.nextTimeline!=null){timelinePages++;refresh()}}
 fun loadMoreIncidents()=action{if(state.nextIncidents!=null){incidentPages++;refresh()}}
 private suspend fun pages(path:String,field:String,nextKey:String,cursorKey:String,count:Int):Map<String,Any?>{val values=mutableListOf<Map<String,Any?>>();var cursor:Number?=null;var result:Map<String,Any?> = emptyMap();repeat(count){result=repository.get(path+(cursor?.let{"&$cursorKey=$it"}?:""));values+=result.rows(field);cursor=result.number(nextKey);if(cursor==null)return result+mapOf(field to values)};return result+mapOf(field to values)}

 // 연결 문제는 두 번 이어서 실패해야 띄운다. 앱을 막 열었을 때 첫 요청이 한 번 실패해
 // 인터넷이 되는데도 "인터넷에 연결하지 못했어요"가 몇 초 떴다 사라졌다. 첫 실패는 2초 뒤 다시 해 본다.
 private fun listen(){polling?.cancel();polling=viewModelScope.launch{var misses=0;while(isActive&&!state.preview){try{refresh();misses=0}catch(e:CancellationException){throw e}catch(e:Exception){handleSessionError(e);misses++;if(repository.hasSession&&showConnectionProblem(e,misses))state=state.copy(connectionProblem=userMessage(e,"연결되면 다시 불러와요."))};delay(if(misses==1)2000 else 5000)}}}
 private suspend fun refresh()=refreshMutex.withLock {
  if(state.preview)return@withLock
  val version=generation;val siteId=repository.siteId;val uid=state.uid;val selectedMonth=recordsMonth;val selectedDay=timelineDay
  if(siteId.isBlank())return@withLock
  val signedInUser=repository.currentUser ?: throw ApiException(401,"UNAUTHORIZED","다시 로그인해 주세요.")
  val sites=repository.get("/sites/mine").rows("sites")
  val site=sites.firstOrNull{it.text("id")==siteId}?:error("참여한 현장을 찾을 수 없어요. 다시 연결해 주세요.")
  val today=repository.get("/attendances/today?siteId=$siteId").obj("attendance")
  val context=if(today.isNotEmpty())repository.get("/attendances/${today.text("id")}/context")else emptyMap()
  val month=YearMonth.parse(selectedMonth)
  val work=repository.get("/attendances/records?from=${month.atDay(1)}&to=${month.atEndOfMonth()}").rows("attendances").map{row->mapWork(row).copy(site=sites.firstOrNull{it.text("id")==row.text("siteId")}?.text("name").orEmpty())}
  val risks=pages("/sites/$siteId/risks?limit=100","risks","nextOffset","offset",riskPages)
  val detailId=openRiskId
  val detail=detailId?.let{id->
   risks.rows("risks").firstOrNull{it.text("id")==id}
    ?: try{repository.get("/sites/$siteId/risks/$id").obj("risk")}
       catch(e:ApiException){if(e.status==404)null else throw e}
  }
  val recordSite=(if(selectedDay.startsWith(selectedMonth))work.firstOrNull{it.day==selectedDay}?.siteId else {
   repository.get("/attendances/records?from=$selectedDay&to=$selectedDay").rows("attendances").firstOrNull()?.text("siteId")
  })?.takeIf{it.isNotBlank()} ?: siteId
  val timeline=pages("/sites/$recordSite/timeline?scope=self&day=$selectedDay&limit=100","events","nextBefore","before",timelinePages)
  val revision=incidentRevision
  // 목록을 받기 전에 읽어야, 받은 뒤 막 생긴 사건의 알림을 지우지 않는다.
  val sensorCall=monitoringPrefs.getString("localCallId",null)
  val active=withPendingAnswer(repository.get("/incidents/active?siteId=$siteId").rows("incidents").map(::mapCall),monitoringPrefs.getString(PendingInput.ANSWER,null))
  val reports=pages("/sites/$siteId/reports/incidents?month=$selectedMonth&limit=100","incidents","nextOffset","offset",incidentPages)
  val prefs=repository.get("/me/notification-preferences")
  val corrections=repository.get("/sites/$recordSite/corrections").rows("corrections")
  if(version!=generation||state.preview||repository.siteId!=siteId||selectedMonth!=recordsMonth||selectedDay!=timelineDay)return@withLock
  // 연결되면 보낼 미휴대가 남아 있으면 서버의 앞선 "휴대 중"보다 이 폰의 값을 보인다(U5).
  val deviceState=pendingDeviceState(monitoringPrefs.getString(PendingInput.DEVICE,null),today.nullText("id"))?:context.obj("device").text("state").ifBlank{"unverified"}
  val buddy=context.obj("buddy");val checks=today.obj("safetyCheck");val pairs=context.rows("peerChecks").map{PeerEvidence(it.text("checkerUserId"),it.text("attendanceId"),it.text("outcome"),parseTime(it["checkedAt"])?:0,it.nullText("photoId"),photoCache[it.nullText("photoId")])}
  val peerStatus=peerVerificationStatus(today.text("id"),uid,buddy.nullText("userId"),buddy.nullText("attendanceId"),site.text("foremanId"),pairs)
  val reportRows=reports.rows("incidents")
  val summaryCalls=reportRows.map{reportSummaryCall(it,uid,site.text("role")=="worker")}
  val selected=detailCallId
  val openDetail=selected?.takeUnless{id->active.any{it.id==id}}?.let{id->
   state.calls.firstOrNull{it.id==id&&it.status=="closed"&&it.detailLoaded}
    ?:try{mapCall(repository.get("/incidents/$id").obj("incident"))}
    catch(e:CancellationException){throw e}catch(e:Exception){if(e is ApiException&&e.status==401)throw e; null}
  }
  // 보고 있는 남의 사건이면 기상청 기압 높이를 받아 온다. 끝난 사건은 한 번만. 실패해도 호출 화면은 그대로다.
  if(Features.KMA_HEIGHT)selected?.let{id->(active+listOfNotNull(openDetail)).firstOrNull{it.id==id}}?.takeIf{!it.isSubject(uid)&&(it.status!="closed"||it.id !in heightLines)}?.let{c->
   try{val r=repository.get("/incidents/${c.id}/height");val h=r.obj("height");val line=kmaHeightLine(h,c.zone);heightLines[c.id]=line
    // 기상청 추정이 없어도 사고 폰의 날것 기압(pair)은 받아 두어 두 폰 직접 비교에 쓴다(12/13).
    val pair=parsePair(r["pair"] as? Map<String,Any?>)
    heightValues[c.id]=(parseTargetHeight(h)?.takeIf{line?.startsWith("출근한 곳보다")==true}?:pair?.let{TargetHeight("pair_only",null,null)})?.copy(pair=pair)}catch(e:CancellationException){throw e}catch(e:Exception){if(e is ApiException&&e.status==401)throw e}
  }
  val plan=loadPlan(siteId)
  // 남의 호출을 보고 있으면 출근 뒤 날씨 변화를 기상청 값으로 받아 내 높이에서 뺀다. 실패하면 null(오차만 커진다).
  val baseNow=checkInBaseline(today.nullText("id"))
  val drift=if(Features.KMA_HEIGHT&&baseNow!=null&&selected!=null&&state.calls.any{it.id==selected&&!it.isSubject(uid)})weatherDrift(siteId,baseNow.at) else null
  if(version!=generation||siteId!=repository.siteId||selectedMonth!=recordsMonth||selectedDay!=timelineDay||revision!=incidentRevision)return@withLock
  val allCalls=mergeIncidentResults(active,openDetail?.takeIf{selected==detailCallId},summaryCalls).map{c->if(c.id in heightLines||c.id in heightValues)c.copy(heightLine=heightLines[c.id]?:c.heightLine,targetHeight=heightValues[c.id]?:c.targetHeight) else c}
  val currentWork=if(today.isNotEmpty())listOf(mapWork(today).copy(site=site.text("name")))else emptyList()
  state=state.copy(sitePlan=plan,checkInBaseline=baseNow,weatherDriftHpa=drift,name=signedInUser.name.ifBlank{state.name},siteId=siteId,site=site.text("name"),code=site.text("code"),job=site.text("occupation"),zone=site.text("zone"),wage=site.number("expectedWage")?.toInt()?:0,wageKnown=site["expectedWage"]!=null,
   work=(currentWork+work+state.work.filter{!it.day.startsWith(recordsMonth)}).distinctBy{it.id}.sortedByDescending{it.start},checks=listOf("fallHazard","floorAndGuardrail","protectiveEquipment").map{answerLabel(checks[it])},
   locationStatus=today.text("locationStatus").ifBlank{"unverified"},liveAttendanceId=today.nullText("id"),buddyId=buddy.nullText("userId"),buddyAttendanceId=buddy.nullText("attendanceId"),buddyName=buddy.text("name").ifBlank{"배정 대기"},buddyZone=buddy.nullText("zone")?:"구역 미확인",buddyLeft=buddy.nullText("checkedOutAt")!=null,buddyState=if(buddy.nullText("checkedOutAt")!=null)"퇴근" else buddy.obj("device").text("state").let{when(it){"carried"->"휴대 중";"not_carried"->"미휴대";else->"연결 미확인"}},buddyCallable=buddy["callable"] as? Boolean?:true,
   carried=deviceState=="carried",deviceState=deviceState,peerChecked=peerStatus in listOf("photo_confirmed","statement_only"),peerStatus=peerStatus,peerEvidence=pairs,highRiskTask=today.nullText("highRiskTask"),highRiskStartedAt=parseTime(today["highRiskStartedAt"]),
   prompts=context.rows("prompts").map{WorkPrompt(it.text("id"),it.text("kind"),parseTime(it["dueAt"])?:0,it.text("state"),it.nullText("response"))},
   risks=risks.rows("risks").map(::mapRisk),selectedRisk=if(openRiskId==detailId)detail?.let(::mapRisk) else state.selectedRisk,riskCounts=mapOf("open" to (risks.obj("counts").number("open")?.toInt()?:0),"resolved" to (risks.obj("counts").number("awaiting_recheck")?.toInt()?:0),"verified" to (risks.obj("counts").number("resolved")?.toInt()?:0)),nextRisks=risks.number("nextOffset")?.toInt(),events=timeline.rows("events").map(::mapEvent),nextTimeline=timeline.number("nextBefore")?.toInt(),calls=allCalls,reportCallIds=summaryCalls.map{it.id}.toSet(),nextIncidents=reports.number("nextOffset")?.toInt(),
   emergencyPush=prefs["emergencyPush"] as? Boolean?:true,sitePush=prefs["sitePush"] as? Boolean?:true,foremanPhone=site.nullText("foremanPhone"),siteForeman=site.text("foremanId")==uid,corrections=corrections.map{correctionText(it.text("status"),it.text("note"),it.nullText("reviewNote"))},correctionsByEvent=corrections.groupBy({it.text("eventId")},{correctionText(it.text("status"),it.text("note"),it.nullText("reviewNote"))}),connectionProblem=null,lastSyncedAt=System.currentTimeMillis())
  monitoringPrefs.edit().putString("attendanceId",state.currentShift?.id).putString("highRiskTask",state.highRiskTask).putString("deviceState",state.deviceState).apply()
  // 서버에서 퇴근 처리되어 감시를 끄면 알린다. 앱을 보고 있지 않으면 꺼진 줄 모른다(6편).
  if(state.currentShift==null&&state.monitoring){app.stopService(Intent(app,SafetyService::class.java));state=state.copy(monitoring=false);MonitoringBoot.notifyShiftEnded(app,state.todayShift!=null)}
  // 사건이 끝났으면 충격 감지 알림(103)을 지운다. 남아 있으면 끝난 사건을 다시 확인하라고 읽힌다(U19).
  if(sensorAlertEnded(sensorCall,active.map{it.id}.toSet()))app.getSystemService(NotificationManager::class.java).cancel(103)
  else updateSelfAlert(sensorCall?.let{id->allCalls.firstOrNull{it.id==id}},siteId,uid)
  alertNewCalls(siteId,uid)
 }
 private var selfAlertText:String?=null
 /** 본인 확인 시간이 지나 동료 호출로 넘어가면 화면을 덮던 알림을 지금 단계 문구로 조용히 바꾼다. 사용자가 지운 알림은 다시 띄우지 않는다. */
 private fun updateSelfAlert(call:WorkerCall?,siteId:String,uid:String){
  val (title,body)=call?.let(SelfAlert::stageText)?:return
  if(selfAlertText==call.id+title+body)return
  val nm=app.getSystemService(NotificationManager::class.java)
  if(runCatching{nm.activeNotifications.none{it.id==SelfAlert.ID}}.getOrDefault(true))return
  selfAlertText=call.id+title+body
  SelfAlert.show(app,call.id,siteId,uid,title,body,urgent=false)
 }
 /** 다른 대응 화면을 보느라 열지 못한 호출. 그 화면을 닫거나 대응이 끝나면 아직 받을 수 있는 호출을 연다. */
 private val deferredCalls=mutableSetOf<String>()
 /** 사건별 기상청 기압 높이 한 줄. 값이 null이면 보일 높이가 없다. */
 private val heightLines=mutableMapOf<String,String?>()
 private val heightValues=mutableMapOf<String,TargetHeight?>()
 /** 부지 도면을 받은 현장과 시각. 10분마다 다시 받는다. 받지 못하면 그대로 둔다(옛 서버에는 없다). */
 private var planSite:String?=null
 private var planAt=0L
 private suspend fun loadPlan(siteId:String):SitePlan?{
  if(planSite==siteId&&System.currentTimeMillis()-planAt<600_000)return state.sitePlan
  return try{parseSitePlan(repository.get("/sites/$siteId/plan")["plan"]).also{planSite=siteId;planAt=System.currentTimeMillis()}}
  catch(e:CancellationException){throw e}catch(e:Exception){if(e is ApiException&&e.status==401)throw e;state.sitePlan.takeIf{planSite==siteId}}
 }
 /** 출근 기압 기준값. 오늘 근무의 값만 쓴다. */
 /** 출근 때부터 지금까지 기상청 관측소 기압 변화(hPa). 출근 때와 지금(20분 안) 값이 모두 있어야 한다. */
 private suspend fun weatherDrift(siteId:String,checkInAt:Long):Double?=try{
  val now=System.currentTimeMillis()
  if(now-checkInAt>24*3_600_000L)null else run{
  val fmt={t:Long->java.time.Instant.ofEpochMilli(t).toString()}
  val rows=repository.get("/sites/$siteId/weather/pressure?from=${fmt(checkInAt-10*60_000L)}&to=${fmt(now)}").rows("readings")
   .filter{it["valid"]==true}.mapNotNull{r->val pa=(r["pa"] as? Number)?.toDouble();val at=(r["observedAt"] as? String)?.let{runCatching{java.time.Instant.parse(it).toEpochMilli()}.getOrNull()};if(pa!=null&&at!=null)at to pa else null}
  val first=rows.minByOrNull{kotlin.math.abs(it.first-checkInAt)};val last=rows.maxByOrNull{it.first}
  if(first==null||last==null||kotlin.math.abs(first.first-checkInAt)>20*60_000L||now-last.first>20*60_000L)null else last.second-first.second
  }
 }catch(e:CancellationException){throw e}catch(_:Exception){null}
 private fun checkInBaseline(attendanceId:String?):FloorEstimate.Baseline?{
  if(attendanceId==null||monitoringPrefs.getString("checkInHpaShift",null)!=attendanceId)return null
  val hpa=monitoringPrefs.getString("checkInHpa",null)?.toDoubleOrNull()?:return null
  return FloorEstimate.Baseline(hpa,monitoringPrefs.getLong("checkInHpaAt",0L))
 }
 /** 푸시가 오지 않아도 폴링으로 받은 새 호출을 울리고 3-4 화면을 연다(U3). 이미 알린 호출은 다시 울리지 않는다. */
 private fun alertNewCalls(siteId:String,uid:String){
  val incoming=callsToAlert(state.calls,uid)
  // 다른 사람이 수락한 호출은 지우지 않고 "누가 가고 있어요"로 조용히 바꾼다. 앱을 열지 않아도 알림만 보면 된다.
  val taken=callsTakenByOthers(state.calls,uid)
  taken.forEach{call->PeerAlert.showTaken(app,siteId,call.id,uid,call.recipients.firstOrNull{it.id==call.acceptedBy}?.name)}
  PeerAlert.clearAnswered(app,(incoming+taken).map{it.id}.toSet())
  PeerAlert.clearNoResponder(app,state.calls.filter{it.serverStatus=="unanswered"&&it.status!="closed"}.map{it.id}.toSet())
  // 끝난 사건 시트가 열려 있어도 새 호출을 앞에 띄운다(3편). 내가 대응 중인 시트나 아직 답하지 않은 다른 호출은 그대로 두고, 그 화면을 마치면 연다.
  fun canOpen()=openCallId==null&&newCallMayReplace(visibleCallId?.let{id->state.calls.firstOrNull{it.id==id}},uid)
  incoming.forEach{call->
   if(!PeerAlert.firstTime(app,call.id))return@forEach
   repository.queueRequest("PUT","/incidents/${call.id}/receipt",mapOf("stage" to "received","occurredAt" to Instant.now().toString()))
   val replace=canOpen()
   // 앱이 떠 있고 호출 화면을 지금 열면 화면이 울린다. 알림은 배너·소리 없이 목록에만 둔다(알람이 두 번 시작되고 배너가 제목을 가렸다).
   PeerAlert.show(app,siteId,call.id,uid,onScreen=!alertsLoudly(AppVisibility.visible,replace))
   if(replace)openCallId=call.id else if(openCallId!=call.id)deferredCalls+=call.id
  }
  deferredCalls.retainAll(incoming.map{it.id}.toSet())
  if(canOpen())incoming.firstOrNull{it.id in deferredCalls}?.let{deferredCalls-=it.id;openCallId=it.id}
  // 내가 맡은 대응이 끝나 그 마무리 화면을 보고 있으면, 아직 나를 기다리는 다른 호출을 한 번 연다.
  val finished=visibleCallId?.let{id->state.calls.firstOrNull{it.id==id}}?.takeIf{it.status=="closed"&&it.acceptedBy==uid}
  if(finished!=null&&resumedAfter!=finished.id){resumedAfter=finished.id;if(canOpen())incoming.firstOrNull()?.let{openCallId=it.id}}
 }
 private var resumedAfter:String?=null
 private fun mapWork(m:Map<String,Any?>)=WorkEntry(m.text("id"),m.text("workDate"),parseTime(m["checkedInAt"])?:0,parseTime(m["checkedOutAt"]),m.number("expectedWage")?.toInt()?:0,wageKnown=m["expectedWage"]!=null,zone=m.text("zone"),siteId=m.text("siteId"),occupation=m.text("occupation"))
 private fun mapRisk(m:Map<String,Any?>)=WorkerRisk(id=m.text("id"),title=m.text("title"),zone=m.text("zone"),note=m.text("note"),category=categoryLabel(m.text("category")),status=when(m.text("status")){"resolved"->"verified";"awaiting_recheck"->"resolved";else->"open"},photo=photoCache[m.nullText("beforePhotoId")],time=parseTime(m["createdAt"])?:0,anonymous=m["anonymous"]==true,beforePhotoId=m.nullText("beforePhotoId"),afterPhotoId=m.nullText("afterPhotoId"),afterPhoto=photoCache[m.nullText("afterPhotoId")],fixerName=m.nullText("fixerName"),verifierName=m.nullText("verifierName"),fixedAt=parseTime(m["fixedAt"]),verifiedAt=parseTime(m["verifiedAt"]),canRecheck=m["canRecheck"]==true,assigneeId=m.nullText("assigneeId"))
 private fun mapEvent(m:Map<String,Any?>)=WorkerEvent(m.text("id"),eventTitle(m.text("type")),eventDetail(m.text("type"),m.obj("details")),parseTime(m["recordedAt"])?:0,m["source"]=="system",m["actorId"]==state.uid||m["subjectId"]==state.uid||(m["type"]=="risk.reported"&&m["actorId"]==null),m.text("siteId"))
 private fun mapCall(m:Map<String,Any?>):WorkerCall{val id=m.text("id");val status=m.text("status");val position=m.obj("location");return WorkerCall(id=id,subject=m.text("workerId"),subjectName=m.obj("worker").text("name").ifBlank{state.name},zone=m.text("zone"),stage=if(status=="awaiting_worker")"self" else "peer",status=when(status){"closed"->"closed";"responding","arrived"->"accepted";else->"pending"},deadline=ServerClock.toLocal(parseTime(m[if(status=="awaiting_worker")"workerDueAt" else "nextCallAt"])?:0),acceptedBy=m.nullText("responderId"),arrivedAt=parseTime(m["arrivedAt"]),photo=photoCache[m.nullText("photoId")],resolution=m.nullText("resolution"),serverStatus=status,observation=m.nullText("observation"),photoId=m.nullText("photoId"),recipients=m.rows("recipients").map{CallRecipient(it.text("userId"),it.text("name"),it.text("role"),it.text("delivery"),parseTime(it["receivedAt"]),parseTime(it["openedAt"]),parseTime(it["acceptedAt"]),parseTime(it["declinedAt"]))},latitude=position.number("latitude")?.toDouble(),longitude=position.number("longitude")?.toDouble(),accuracy=position.number("accuracyMeters")?.toDouble(),workerResponse=m.nullText("workerResponse"),respondedAt=parseTime(m["workerRespondedAt"]),acceptedAt=parseTime(m["acceptedAt"]),dialTimes=m.rows("dialIntents").mapNotNull{parseTime(it["openedAt"])},observationNotice=m.rows("notices").lastOrNull{it.text("type")=="observation"}?.let{when(it.text("status")){"sent"->"보냄 ${clockText(parseTime(it["sentAt"]))}";"unavailable","failed"->"가지 않음";"cancelled"->"취소";else->"보내는 중"}},createdAt=parseTime(m["createdAt"])?:0,manual=m.text("source")=="manual_help")}
 private fun rememberCall(m:Map<String,Any?>){if(m.isNotEmpty()){incidentRevision++;val call=mapCall(m);state=state.copy(calls=listOf(call)+state.calls.filter{it.id!=call.id})}}
 private fun registerToken(){if(FirebaseApp.getApps(app).isEmpty())return;viewModelScope.launch{runCatching{repository.registerDevice(FirebaseMessaging.getInstance().token.await())}.onFailure{feedback="이 폰으로 알림을 받지 못할 수 있어요. 폰의 알림 설정을 확인해 주세요."}}}
 private fun notifyPreview(title:String,body:String,callId:String,openCall:Boolean=true){val nm=app.getSystemService(NotificationManager::class.java);nm.createNotificationChannel(NotificationChannel("alerts","안전 확인 요청",NotificationManager.IMPORTANCE_HIGH).apply{enableVibration(true)});val target=Intent(app,MainActivity::class.java).putExtra("alert",true);if(openCall)target.putExtra("callId",callId);val open=PendingIntent.getActivity(app,callId.hashCode(),target,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE);
  // 체험 화면이 같은 내용을 바로 띄우므로 앱이 떠 있으면 배너·소리 없이 목록에만 둔다.
  val notification=NotificationCompat.Builder(app,"alerts").setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle("[체험] $title").setContentText(body).setContentIntent(open).setCategory(NotificationCompat.CATEGORY_ALARM).setAutoCancel(true)
  if(alertsLoudly(AppVisibility.visible,shownInApp=true))notification.setFullScreenIntent(open,true)else notification.setSilent(true)
  runCatching{nm.notify(callId.hashCode(),notification.build())}}
 override fun onCleared(){polling?.cancel();monitoringPrefs.unregisterOnSharedPreferenceChangeListener(preferencesListener);if(AppVisibility.refresh===pushRefresh)AppVisibility.refresh=null;super.onCleared()}
}
@Suppress("UNCHECKED_CAST") private fun Map<String,Any?>.obj(key:String)=(this[key] as? Map<String,Any?>)?:emptyMap()
@Suppress("UNCHECKED_CAST") private fun Map<String,Any?>.rows(key:String)=(this[key] as? List<*>)?.mapNotNull{it as? Map<String,Any?>}?:emptyList()
/** 사고 보고서 목록 한 줄을 사건 요약으로 바꾼다. 닫힌 사건은 종료 사유·대응자로 반장 확인 종료를 구분한다(서버 PR #41). 값이 없으면 예전처럼 안전 확인 완료로 본다. */
internal fun reportSummaryCall(row:Map<String,Any?>,uid:String,worker:Boolean):WorkerCall{
 val closed=row["closedAt"]!=null
 return WorkerCall(id=row.text("id"),subject=if(worker)uid else "",detailLoaded=false,subjectName=row.text("workerName"),zone=row.text("zone"),stage="peer",status=if(closed)"closed" else "pending",serverStatus=row.text("status"),createdAt=parseTime(row["createdAt"])?:0,
  acceptedBy=row.nullText("responderId").takeIf{closed},resolution=row.nullText("resolution"))
}
private fun Map<String,Any?>.text(key:String)=this[key]?.toString().orEmpty()
private fun Map<String,Any?>.nullText(key:String)=this[key]?.toString()?.takeIf{it.isNotBlank()}
private fun Map<String,Any?>.number(key:String)=this[key] as? Number
/**
 * 감시 서비스는 ackAlert가 없으면 15초 뒤 찾기 신호를 켠다(사이렌·손전등은 Features.FINDING_BEACON으로 꺼 두고 안내 음성만 낸다). 본인이 답한 신호를 돌려준다.
 * 체험 모드의 센서 신호는 서버를 거치지 않아 신호 id가 곧 호출 id다. 도움 요청은 앱이 직접 사이렌을 켜므로 서비스가 다시 켜지 않게 한다.
 * 서버 모드의 도움 요청은 서비스가 괜찮다는 응답으로 보내므로 표시하지 않는다.
 */
/**
 * 감시 서비스가 사람의 종료 없이 사라졌을 때 다시 켤지(U9). 서비스는 정상 종료하면 monitoring을 false로 남기므로,
 * monitoring이 true로 남았는데 서비스가 없으면 프로세스가 죽은 것이다. 휴대 중이고 근무 기록이 있으며 같은 모드(체험·연결)일 때만 켠다.
 */
internal fun shouldRestartMonitoring(deviceState:String?,attendanceId:String?,previewMonitoring:Boolean,preview:Boolean):Boolean=
 deviceState=="carried"&&!attendanceId.isNullOrBlank()&&previewMonitoring==preview
/**
 * 화면에 보일 오류 문장. 서버가 준 한국어 문장은 그대로 쓰고,
 * "Failed to connect to /10.0.2.2:3000" 같은 기술 문구는 보이지 않는다(U24).
 */
internal fun userMessage(e:Throwable,next:String):String{
 val text=e.localizedMessage?.trim().orEmpty()
 val korean=text.any{it in '가'..'힣'}
 return when{
  korean->text
  e is ApiException->"요청을 처리하지 못했어요. $next"
  e is java.io.IOException->"인터넷에 연결하지 못했어요. $next"
  else->next
 }
}
/** 새 동작을 시작할 때 남길 안내. 가입·로그인 화면(onboarding)에서는 앞선 오류를 지운다. 본 화면은 스낵바가 알아서 지운다. */
internal fun staleFeedback(current:String?,onboarding:String?)=if(onboarding!=null)null else current
/** 정정 요청 한 건. 원본은 그대로 두고 요청과 검토 결과만 보인다. */
internal fun correctionText(status:String,note:String,review:String?)="${when(status){"accepted"->"수락";"declined"->"반려";else->"검토 대기"}} · $note"+(review?.let{"\n검토 의견 · $it"}?:"")
/** 본인 확인(3-1) 시간. 감지 뒤 이 시간이 지나면 동료 호출 단계로 넘어간다. */
internal const val SELF_CHECK_MS=15_000L
/** 동료 호출 단계에 본인 폰을 다시 울리는 간격(U10). */
internal const val PEER_REMIND_MS=30_000L
internal const val CHECK_IN_WAIT_MS=20_000L
/** 연결이 끊겨 실패한 것이면 두 번째부터 띄운다. 다른 오류(권한, 현장 없음)는 바로 띄운다. */
internal fun showConnectionProblem(e:Exception,misses:Int)=e !is java.io.IOException||misses>1
/**
 * 동료 호출 단계에 본인 폰을 짧게 다시 울릴 때인가(U10). 본인이 정신을 차렸을 때 답하게 하려는 것이다.
 * 동료 호출은 감지 15초 뒤 시작하고(서버 사건의 마감 칸은 다음 호출 시각이라 쓰지 않는다), 그 뒤 30초마다 울린다.
 * 본인이 답했거나, 동료가 도착했거나, 사건이 끝났으면 울리지 않는다.
 */
internal fun peerReminderDue(call:WorkerCall,uid:String,now:Long,lastAt:Long?)=
 call.isSubject(uid)&&call.stage=="peer"&&call.status!="closed"&&call.workerResponse==null&&call.arrivedAt==null&&call.createdAt>0&&
 now-(call.createdAt+SELF_CHECK_MS)>=PEER_REMIND_MS&&(lastAt==null||now-lastAt>=PEER_REMIND_MS)

/**
 * 체험 호출의 본인 확인 15초가 끝났을 때 앱이 알림을 따로 낼 호출. 감시 서비스가 잡은 체험 충격(previewSignalId)은
 * 서비스가 본인 알림(103)을 같은 자리에서 "동료 확인 대기"로 바꾸므로 내지 않는다. 또 내면 같은 뜻의 알림이 두 칸 생기고
 * 앱이 안 보일 때 둘 다 크게 울린다. 실제 현장 호출도 한 칸이다.
 */
internal fun previewExpiryNotice(expired:List<String>,sensorAlert:String?):String?=expired.firstOrNull{it!=sensorAlert}
/** 충격 감지 알림이 가리키는 서버 사건이 진행 중 목록에 없다: 끝났다. 아직 서버에 못 보낸 신호(사건 id 없음)는 끝난 것이 아니다. */
internal fun sensorAlertEnded(localCallId:String?,activeIds:Set<String>)=localCallId!=null&&localCallId !in activeIds
internal fun answeredSensorAlert(callId:String,response:String,preview:Boolean,localAlert:String?,localCallId:String?):String?=when{
 localAlert==null->null
 response=="safe"&&callId==localCallId->localAlert
 preview&&callId==localAlert&&(response=="safe"||response=="help")->localAlert
 else->null
}
private fun answerLabel(value:Any?)=when(value){"confirmed"->"확인";"needs_attention"->"개선 필요";"unknown"->"모름";else->""}
private fun categoryCode(label:String)=mapOf("추락" to "fall","넘어짐" to "trip","충돌" to "collision","감전" to "electric")[label]?:"other"
private fun categoryLabel(code:String)=mapOf("fall" to "추락","trip" to "넘어짐","collision" to "충돌","electric" to "감전")[code]?:"기타"
internal fun eventTitle(type:String)=mapOf("incident.responder_unavailable" to "수락자 대응 불가 · 다른 동료 요청","incident.verification_overdue" to "현장 상태 확인 지연 · 반장 확인 요청","incident.worker_unanswered" to "본인 응답 없음","incident.response_delayed" to "동료 수락 지연","attendance.check_in" to "출근","attendance.check_out" to "퇴근","safety_check.saved" to "작업 전 점검","safety_check.corrected" to "안전점검 수정","safety_check.reviewed" to "반장 점검 확인","peer.assigned" to "안전 동료 배정","work.high_risk_started" to "고위험 작업 시작","work.high_risk_ended" to "고위험 작업 종료","work.check_in_answered" to "작업 중 상태 응답","correction.requested" to "정정 요청","correction.accepted" to "정정 수락","correction.declined" to "정정 반려","incident.dialer_opened" to "119 전화 화면 열기","peer.confirmed" to "동료 확인","peer.mismatch" to "보호구 불일치","peer.remediated" to "보호구 재확인","risk.reported" to "위험 신고","risk.fixed" to "위험 조치","risk.rechecked" to "위험 재확인","incident.signal_detected" to "이상 움직임 감지","incident.help_requested" to "도움 요청","incident.contacts_requested" to "동료·반장 호출","incident.zone_requested" to "주변 동료 호출","incident.no_responder" to "수락자 없음","incident.unanswered_reminded" to "수락자 없음 · 다시 알림","incident.received" to "호출 수신","incident.opened" to "호출 열람","incident.declined" to "현장 확인 거절","incident.worker_safe" to "본인 안전 응답","incident.observation" to "현장 상태 확인","incident.retry" to "동료 다시 호출","risk.fix_requested" to "위험 조치 요청","attendance.site_linked" to "출근 현장 연결","incident.accepted" to "현장 확인 수락","incident.arrived" to "현장 도착","incident.closed" to "대응 완료")[type]?:"안전 기록"

private fun eventDetail(type:String,d:Map<String,Any?>):String=when{
 type.startsWith("safety_check.")->listOf("fallHazard" to "추락 위험","floorAndGuardrail" to "바닥·난간","protectiveEquipment" to "보호구").mapNotNull{(key,label)->answerLabel(d[key]).takeIf{it.isNotBlank()}?.let{"$label $it"}}.joinToString(" · ").ifBlank{"반장이 확인한 점검 기록"}
 type=="attendance.check_in"->when(d.text("locationStatus")){"inside"->"위치 현장 안";"outside"->"위치 현장 밖";else->"위치 미확인"}
 type=="attendance.check_out"->"오늘 근무 마무리"
 type=="peer.assigned"->"안전 동료 배정 기록"
 type=="peer.mismatch"->"보호구 불일치 · 조치 후 다시 확인"
 type.startsWith("peer.")->if(d.nullText("photoId")!=null)"사진과 함께 직접 확인" else "사진 없는 직접 확인 진술"
 type=="risk.reported"->"${categoryLabel(d.text("category"))} · ${d.text("zone") }"
 type=="risk.fixed"->"조치 사진 저장 · 다른 동료의 재확인 대기"
 type=="risk.rechecked"->"조치자·신고자 외 동료가 재확인"
 type.startsWith("correction.")->d.text("note")
 type=="work.check_in_answered"->if(d.text("response")=="okay")"괜찮아요" else "도움이 필요해요"
 type=="work.high_risk_started"->mapOf("scaffold" to "비계","ladder" to "사다리","opening" to "개구부","aerial_lift" to "고소작업대")[d.text("task")]?:"고위험 작업"
 type=="work.high_risk_ended"->"고위험 작업 종료"
 type=="incident.signal_detected"->d.number("peakG")?.let{"최대 충격 ${peakText(it.toDouble())} · 사고 확정 아님"}?:"센서 추정 신호 · 사고 확정 아님"
 type=="incident.observation"->mapOf("unconscious" to "의식 없음","immobile" to "움직이기 어려움","conscious" to "의식 있음","appears_safe" to "안전해 보임")[d.text("condition")]?:"직접 본 상태 기록"
 type=="incident.dialer_opened"->"전화 화면 열기 · 실제 통화·신고 접수 증명 아님"
 // 따로 덧붙일 말이 없는 기록은 빈칸으로 두고 화면에서 줄을 그리지 않는다.
 else->""
}
