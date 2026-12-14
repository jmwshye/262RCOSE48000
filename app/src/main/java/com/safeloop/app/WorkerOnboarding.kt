package com.safeloop.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.onFocusEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 0-1 ~ 0-5. Returning workers can reuse an existing membership.
@Composable
fun WorkerOnboarding(stage: String, controller: WorkerController, actions: WorkerActions) {
    val busy = controller.busy
    // 입력 칸이 키보드와 119 띠 뒤로 가려지지 않게 화면이 스크롤을 직접 다룬다.
    val formScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    fun back() {
        when (stage) {
            "code" -> if (controller.pendingSite != null) controller.cancelSiteConfirmation() else controller.beginOnboarding("sites")
            "login", "signup" -> controller.beginOnboarding("welcome")
            "permissions" -> controller.finishOnboarding()
            else -> controller.beginOnboarding("welcome")
        }
    }
    BackHandler(stage != "welcome", onBack = ::back)
    // 흰 종이 바탕(12/14 현장 작업일보). 창 기본 바탕(회색빛)이 비치지 않게 직접 깐다.
    Column(Modifier.fillMaxSize().background(CanvasColor).safeDrawingPadding()) {
        Column(Modifier.weight(1f).verticalScroll(formScroll).padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (stage != "welcome") TextButton(onClick = ::back, enabled = !busy) { Text("뒤로") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            controller.feedback?.let { SmallNote(it, amber = true) }
            when (stage) {
                "welcome" -> {
                    Box(Modifier.fillMaxWidth().height(110.dp).background(Ink, SignShape), contentAlignment = Alignment.Center) {
                        BrandRings(Modifier.size(width = 120.dp, height = 78.dp), ringB = Color.White)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("안전고리", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Ink)
                        Text("내 근로와 안전을 내가 기록해요.", fontSize = 18.sp, color = Muted)
                    }
                    SLCard {
                        Text("출근 한 번으로 근로 기록이 남아요", fontSize = 16.sp, color = Ink)
                        HorizontalDivider(color = Line)
                        Text("동료와 서로 확인하고 사진으로 남겨요", fontSize = 16.sp, color = Ink)
                        HorizontalDivider(color = Line)
                        Text("쓰러지면 동료와 반장님께 알려요", fontSize = 16.sp, color = Ink)
                    }
                }
                "signup", "login" -> key(stage) {
                    val signup = stage == "signup"
                    var name by rememberSaveable { mutableStateOf("") }
                    var email by rememberSaveable { mutableStateOf("") }
                    var password by remember { mutableStateOf("") }
                    // 서버 주소 칸은 서버에 못 닿을 때만 보이지만, 상태는 조건 밖에서 만든다.
                    // 조건 안의 rememberSaveable은 칸이 생기는 순간 화면을 꺼뜨렸다(U16).
                    var server by rememberSaveable { mutableStateOf("") }
                    val ready = !busy && email.isNotBlank() && password.isNotBlank() && (!signup || (password.length in 12..20 && name.isNotBlank()))
                    // 완료 키 동작도 조건 칸(서버 끊김 안내)보다 먼저 만든다. 뒤에서 만들면 안내가 생길 때 화면이 꺼졌다(LoginOfflineTest).
                    // 키보드가 열린 채 다음 키로 비밀번호 칸에 오면 스크롤이 따라오지 않아 칸이 119 띠 뒤에 가려졌다. 맨 아래(비밀번호·로그인 버튼)로 내린다.
                    val passwordField = Modifier.fillMaxWidth().onFocusEvent { if (it.isFocused) scope.launch { delay(250); formScroll.animateScrollTo(formScroll.maxValue) } }
                    val submit = KeyboardActions(onDone = { if (ready) controller.authenticate(email, password, name, signup) })
                    PageHeading(if (signup) "가입 1 / 4" else "로그인", if (signup) "계정을 만들어요" else "다시 만나서 반가워요", "내 근로 기록의 주인은 나예요. 기록은 이 계정에 남아요.")
                    // 로그인이 만료돼 이 화면으로 왔으면 이유를 먼저 알린다(U4).
                    if (!signup) controller.loginNotice?.let { SmallNote(it, amber = true) }
                    if (controller.serverDown) {
                        SmallNote("체험 모드로 이어서 볼 수 있어요. 기록은 이 폰에만 저장돼요.", amber = true)
                        SLButton("체험 모드로 계속", { controller.continueOffline(name) }, enabled = !busy, secondary = true)
                        if (BuildConfig.DEBUG) {
                            SLField("서버 주소를 받았다면", server, { server = it }, "https://")
                            SLButton("서버 주소 저장", { controller.changeServer(server) }, enabled = !busy && server.isNotBlank(), secondary = true)
                        }
                    }
                    if (signup) SLField("이름", name, { name = it })
                    SLField("이메일", email, { email = it.trim() }, "name@example.com", keyboardType = KeyboardType.Email)
                    // 비밀번호 칸의 완료 키로 바로 보낸다. 키보드를 닫지 않아도 다음 단계로 갈 수 있게.
                    // 다른 칸(SLField)과 같은 모양. 따로 함수로 둔다: 조건 칸 뒤에서 @Composable을 바로 부르면 안내가 생길 때 화면이 꺼졌다(LoginOfflineTest).
                    PasswordField(if (signup) "비밀번호 · 12~20자" else "비밀번호", password, { password = it }, passwordField, submit)
                    if (signup && password.isNotEmpty() && password.length !in 12..20) SmallNote("비밀번호는 12~20자로 정해 주세요. 지금 ${password.length}자예요.", amber = true)
                    SLButton(if (signup) "다음" else "로그인", { controller.authenticate(email, password, name, signup) }, enabled = ready)
                    GhostButton(if (signup) "이미 계정이 있어요" else "처음 이용해요", { controller.beginOnboarding(if (signup) "login" else "signup") })
                }
                "sites" -> {
                    PageHeading("", "근무할 현장을 선택해요", "참여한 현장은 코드를 다시 입력할 필요가 없어요.")
                    controller.choices.forEach { site -> SLButton(site.name, { controller.chooseSite(site.id) }, enabled = !busy) }
                    if (controller.choices.isEmpty()) SLButton("참여한 현장 다시 확인", controller::reloadSites, enabled = !busy, secondary = true)
                    SLButton("현장 코드로 참여", { controller.beginOnboarding("code") }, enabled = !busy, secondary = true)
                }
                // 0-3 현장 코드
                "code" -> {
                    var code by rememberSaveable { mutableStateOf("") }
                    val site = controller.pendingSite
                    PageHeading("가입 2 / 4", "현장 코드를 입력해요", "반장님께 받은 코드를 입력하면 이 현장에 참여해요.")
                    if (site == null) {
                        // 입력 중에 글자를 바꾸면 키보드 조합과 부딪혀 글자가 빠진다. 대문자 키보드로 열고, 보낼 때 대문자로 바꾼다.
                        SLField("현장 코드", code, { code = it.take(14) }, "예: K7MP-Q4XW", keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.Characters)
                        SLButton("현장 확인", { controller.lookup(code.trim().uppercase()) }, enabled = code.isNotBlank() && !busy)
                    } else {
                        SLCard(color = OkSoft) {
                            SLPill("현장을 찾았어요")
                            Text(site.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
                            Text("현장 책임자 " + site.foreman.ifBlank { "미등록" }, fontSize = 14.sp, color = Muted)
                        }
                        NoteText("현장에 참여해도 사업주가 내 기록을 지우거나 고칠 수 없어요.")
                        SLButton("이 현장으로 참여", controller::joinPending, enabled = !busy)
                        SLButton("다른 코드 입력", controller::cancelSiteConfirmation, enabled = !busy, secondary = true)
                    }
                    GhostButton("코드가 없어요 · 체험으로 보기", controller::usePreview, enabled = !busy)
                }
                // 0-4 내 작업 정보
                "profile" -> {
                    val jobs = listOf("형틀 목공", "철근", "설비", "전기", "미장·조적", "기타")
                    var job by rememberSaveable { mutableStateOf(controller.state.job) }
                    var other by rememberSaveable { mutableStateOf(controller.state.job.isNotBlank() && controller.state.job !in jobs) }
                    var zone by rememberSaveable { mutableStateOf(controller.state.zone) }
                    var wage by rememberSaveable { mutableStateOf("") }
                    PageHeading("가입 3 / 4", "내 작업 정보를 알려 주세요", controller.state.site)
                    Text("직종", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Muted)
                    PickRow(jobs, if (other) jobs.lastIndex else jobs.indexOf(job)) { other = it == jobs.lastIndex; job = if (other) "" else jobs[it] }
                    if (other) SLField("직종 직접 입력", job, { job = it })
                    SLField("작업 구역", zone, { zone = it }, "예: 101동 1층")
                    SLField("하루 예상 일당 · 선택", wage, { wage = it.filter(Char::isDigit).take(8) }, "예: 230000")
                    NoteText("예상 일당은 내 기록용이에요. 실제 지급액과 다를 수 있어요.")
                    SLButton("저장", { controller.finishProfile(job, zone, wage.toIntOrNull()) },
                        enabled = !busy && job.isNotBlank() && zone.isNotBlank() && (wage.isBlank() || (wage.toIntOrNull() ?: -1) in 0..10000000))
                }
                // 0-5 권한 안내
                "permissions" -> {
                    PageHeading("가입 4 / 4", "이 권한이 필요해요", "필요한 때만 쓰고, 이유를 먼저 알려 드려요.")
                    FlatBox {
                        listOf(Triple("알림", "긴급 호출을 놓치지 않으려고요", true), Triple("움직임 감지", "충격을 감지하고, 켜져 있음을 알림으로 보여요", true),
                            Triple("위치", "근무 중에 써요. 가장 가까운 동료를 부르고, 넘어졌을 때 위치를 알려요", true), Triple("근처 기기(블루투스)", "긴급 때만 써요. 건물 안에서 GPS가 흐리면 동료 폰까지 거리를 재요. 위치를 보내지 않아요", true), Triple("카메라", "동료·위험 요소 촬영, 도움 요청 때 상황 영상. 소리는 남기지 않아요", false), Triple("마이크", "말로 도움을 요청할 때만 들어요. 녹음은 저장하지 않아요", false)).forEachIndexed { i, (name, why, needed) ->
                            if (i > 0) HorizontalDivider(color = Line)
                            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(Modifier.weight(1f)) { Text(name, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink); Text(why, fontSize = 14.sp, lineHeight = 21.sp, color = Muted) }
                                if (needed) SLPill("필요해요", brand = true) else SLPill("선택", neutral = true)
                            }
                        }
                    }
                    NoteText("허용하지 않아도 근로 기록은 쓸 수 있어요. 일부 기능은 제한돼요.")
                    SLButton("권한 허용하고 시작", actions.onboardingPermissions)
                    GhostButton("나중에 할게요", controller::finishOnboarding)
                }
            }
        }
        // 글자를 크게 써도 첫 화면의 버튼은 항상 보여야 한다.
        if (stage == "welcome") Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SLButton("시작하기", { controller.beginOnboarding("signup") })
            SLButton("체험 먼저 해보기", controller::usePreview, secondary = true)
            GhostButton("이미 계정이 있어요 · 로그인", { controller.beginOnboarding("login") })
        }
        EmergencyStrip(actions.dial)
    }
}

/** 비밀번호 칸. SLField와 같은 모양(이름표는 칸 위, 흰 칸, 회색 테두리, 누르면 먹색). 완료 키로 바로 보낸다. */
@Composable
private fun PasswordField(label: String, value: String, onValue: (String) -> Unit, modifier: Modifier, actions: KeyboardActions) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Ink)
        OutlinedTextField(value, onValue, modifier.heightIn(min = 54.dp), singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = actions, shape = ButtonShape,
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = OptionLine, focusedBorderColor = Brand, unfocusedContainerColor = Color.White, focusedContainerColor = Color.White),
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, color = Ink))
    }
}
