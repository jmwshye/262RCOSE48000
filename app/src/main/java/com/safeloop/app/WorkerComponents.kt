package com.safeloop.app

import androidx.compose.foundation.selection.toggleable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.selectable
import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// [현장 작업일보] 평소 화면은 흰 종이에 먹색 글자와 선이다. 햇빛 아래에서 가장 잘 보이는 조합이다.
// 색은 상태가 있을 때만 쓴다: 초록=사람 확인·안전, 노랑=주의·시스템 추정, 빨강=긴급·119·사고 폰, 파랑=나(내비)뿐.
// Brand는 이제 먹색이다(주요 버튼·고른 것·링크). 이름은 화면 코드가 그대로 쓰도록 남겼다.
val Brand=Color(0xFF14181C)
val BrandDark=Color(0xFF000000)
val BrandSoft=Color(0xFFEDEFF1)
val Ink=Color(0xFF14181C)
val Muted=Color(0xFF4A535C)
val CanvasColor=Color(0xFFFFFFFF)
val Line=Color(0xFFD3D6DA)
val NeutralFill=Color(0xFFE9EBEE)
/** 내비에서 "나"를 가리키는 파랑. 빨강(사고 폰)과 짝이다. 다른 곳에는 쓰지 않는다. */
val Me=Color(0xFF1B4F9C)
val MeSoft=Color(0xFFE3EAF5)
val WarningYellow=Color(0xFFFFC20E)
val Ok=Color(0xFF12764A)
val OkSoft=Color(0xFFE2EFE6)
val Amber=Color(0xFF5C3B00)
val PaleAmber=Color(0xFFFFF0BF)
val Danger=Color(0xFFC4161C)
val DangerSoft=Color(0xFFFBE6E6)
/** 상태 바탕 상자·선택지·사진의 모서리. */
val SignShape=RoundedCornerShape(4.dp)
/** 버튼과 입력 칸. 손이 닿는 것만 조금 더 둥글다. */
val ButtonShape=RoundedCornerShape(6.dp)
/** 시트 윗모서리. */
val SheetShape=RoundedCornerShape(topStart=12.dp,topEnd=12.dp)
/** 상태 표지(작은 판). 도장처럼 거의 각지게. */
val TagShape=RoundedCornerShape(2.dp)
/** 구역 시작을 알리는 먹색 윗선(일지의 굵은 괘선). 흰 카드 상자를 대신한다. */
fun Modifier.sectionRule():Modifier=drawBehind{drawRect(Ink,size=Size(size.width,2.dp.toPx()))}
/** 판 테두리로 쓰는 진한 선. 누를 수 있는 보조 버튼과 선택지를 또렷하게 보이게 한다. */
val Frame=Color(0xFF14181C)
// [시안] 고르기 전 선택지·입력 칸의 테두리. 햇빛 아래에서도 칸이 보이도록 흰 판 대비 4.6:1.
val OptionLine=Color(0xFF6E767D)
/** 안전 타임라인에서 아직 확인되지 않은(대기) 기록 점 */
val PendingMark=Color(0xFF7A8896)

@Composable fun WorkerTheme(content: @Composable () -> Unit){MaterialTheme(colorScheme=lightColorScheme(primary=Brand,onPrimary=Color.White,secondary=Brand,background=CanvasColor,surface=Color.White,onSurface=Ink,onBackground=Ink,outline=Line,error=Danger,primaryContainer=BrandSoft,onPrimaryContainer=Brand)){ProvideTextStyle(KoreanText,content)}}

/**
 * 한글을 단어(띄어쓰기) 단위로 줄바꿈한다(12/10). 기본값은 글자마다 끊어 "지니/고", "예상 일/당"처럼 단어 중간이 잘린다.
 * 폰 언어가 한국어가 아니어도 한글 규칙을 쓰게 글 언어를 ko로 둔다. Android 13(API 33)부터 적용되고 그 아래 폰은 지금과 같다.
 * 한 단어가 한 줄보다 길면 Android가 그 단어 안에서 끊는다.
 */
internal val KoreanText=TextStyle(lineBreak=LineBreak(LineBreak.Strategy.HighQuality,LineBreak.Strictness.Strict,LineBreak.WordBreak.Phrase),localeList=LocaleList("ko-KR"))

private val iconPaths=mapOf(
 "home" to "M3,10 L12,3 L21,10 M5,9 L5,21 L10,21 L10,14 L14,14 L14,21 L19,21 L19,9",
 "shield" to "M12,3 L20,6 L20,12 C20,17 16,20 12,22 C8,20 4,17 4,12 L4,6 Z M8,12 L11,15 L16,10",
 "people" to "M16,21 L16,19 C16,16 13,15 9,15 C5,15 2,16 2,19 L2,21 M21,21 L21,19 C21,17 20,16 18,16 M9,3 A4,4 0,1 1,9,11 A4,4 0,1 1,9,3 M17,3 C22,4 22,10 17,11",
 "report" to "M10,4 C11,2 13,2 14,4 L22,18 C23,20 22,22 20,22 L4,22 C2,22 1,20 2,18 Z M12,9 L12,14 M12,18 L12,18.1",
 "records" to "M7,3 L17,3 L17,6 L7,6 Z M7,4 L4,4 L4,22 L20,22 L20,4 L17,4 M8,11 L16,11 M8,15 L16,15 M8,19 L13,19",
 "person" to "M12,3 A4,4 0,1 1,12,11 A4,4 0,1 1,12,3 M4,22 L4,20 C4,16 7,15 12,15 C17,15 20,16 20,20 L20,22",
 "bell" to "M5,16 L6,14 L6,9 C6,1 18,1 18,9 L18,14 L20,17 L4,17 Z M10,21 L14,21",
 "chevron" to "M9,5 L16,12 L9,19",
 "back" to "M15,5 L8,12 L15,19",
 "arrow" to "M4,12 L20,12 M14,6 L20,12 L14,18",
 "check" to "M4,12 L10,18 L21,6",
 // 12/14 작업 전 확인 답(고쳐야 해요 / 잘 모르겠어요)
 "wrench" to "M14.5,3.5 A5,5 0,0 0,10.2,10.6 L3.8,17 A2.2,2.2 0,0 0,7,20.2 L13.4,13.8 A5,5 0,0 0,20.5,9.5 L17.2,12.8 L13.9,12.1 L13.2,8.8 L16.5,5.5 A5,5 0,0 0,14.5,3.5 Z",
 "question" to "M12,3 A9,9 0,1 1,12,21 A9,9 0,1 1,12,3 M9.3,9.4 C9.6,7.9 10.7,7 12.1,7 C13.7,7 14.8,8.1 14.8,9.5 C14.8,11.6 12,11.8 12,14.2 M12,17.2 L12,17.3",
 "close" to "M6,6 L18,18 M18,6 L6,18",
 "clock" to "M12,2 A10,10 0,1 1,12,22 A10,10 0,1 1,12,2 M12,6 L12,12 L16,14",
 "calendar" to "M5,5 L19,5 Q21,5 21,7 L21,20 Q21,22 19,22 L5,22 Q3,22 3,20 L3,7 Q3,5 5,5 M3,11 L21,11 M8,2 L8,7 M16,2 L16,7",
 "camera" to "M8,6 L10,3 L14,3 L16,6 L21,6 L21,21 L3,21 L3,6 Z M12,9 A4,4 0,1 1,12,17 A4,4 0,1 1,12,9",
 "pin" to "M12,22 C10,19 4,14 4,9 A8,8 0,1 1,20,9 C20,14 14,19 12,22 M12,6 A3,3 0,1 1,12,12 A3,3 0,1 1,12,6",
 "phone" to "M6,3 L10,8 L7,11 C8,14 10,16 13,17 L16,14 L21,18 L21,21 C12,24 0,12 3,3 Z",
 "activity" to "M2,12 L6,12 L10,3 L14,21 L18,12 L22,12",
 "helmet" to "M4,17 L4,12 C4,7 7,4 12,4 C17,4 20,7 20,12 L20,17 M9,4 L9,11 M15,4 L15,11 M2,17 L22,17 L22,21 L2,21 Z",
 "info" to "M12,2 A10,10 0,1 1,12,22 A10,10 0,1 1,12,2 M12,11 L12,17 M12,7 L12,7.1",
 "download" to "M12,2 L12,16 M7,11 L12,16 L17,11 M3,16 L3,22 L21,22 L21,16",
 "settings" to "M4,7 L20,7 M4,17 L20,17 M8,3 L8,11 M16,13 L16,21",
 "logout" to "M9,3 L3,3 L3,21 L9,21 M11,12 L22,12 M17,7 L22,12 L17,17",
 "plus" to "M12,4 L12,20 M4,12 L20,12",
 "mic" to "M12,3 A3,3 0,0 1,15,6 L15,11 A3,3 0,0 1,9,11 L9,6 A3,3 0,0 1,12,3 M5,11 C5,20 19,20 19,11 M12,18 L12,22",
 "link" to "M10,7 L13,4 C18,-1 25,6 20,11 L17,14 M14,17 L11,20 C6,25 -1,18 4,13 L7,10 M8,16 L16,8",
 "lock" to "M7,10 L7,7 C7,0 17,0 17,7 L17,10 M4,10 L20,10 L20,22 L4,22 Z M12,15 L12,18",
 "spark" to "M12,2 L15,9 L22,12 L15,15 L12,22 L9,15 L2,12 L9,9 Z",
 "cube" to "M12,2.5 L20.5,7 L20.5,17 L12,21.5 L3.5,17 L3.5,7 Z M3.5,7 L12,11.5 L20.5,7 M12,11.5 L12,21.5"
)
@Composable fun SLIcon(name:String,modifier:Modifier=Modifier,tint:Color=Ink,description:String?=null){
 val path=remember(name){PathParser().parsePathString(iconPaths[name]?:iconPaths.getValue("info")).toPath()}
 Canvas(modifier.size(24.dp).then(if(description==null)Modifier else Modifier.semantics{contentDescription=description})){
  scale(size.width/24f,size.height/24f,pivot=Offset.Zero){drawPath(path,tint,style=Stroke(width=1.9f,cap=StrokeCap.Round,join=StrokeJoin.Round))}
 }
}
// 상태 칩. fact는 사람이 확인(실선), estimate는 시스템이 추정(점선)
// [시안] 상태 표지는 작은 판이다. 색이 뜻을 말한다: 초록 바탕=안전, 노랑 바탕=주의, 빨강 바탕=긴급, 회색=정보 없음.
// 사람 확인(fact)과 시스템 추정(estimate)은 흰 판에 실선/점선 테두리로 구분한다(제품 규칙).
@Composable fun SLPill(text:String,amber:Boolean=false,neutral:Boolean=false,danger:Boolean=false,fact:Boolean=false,estimate:Boolean=false,brand:Boolean=false,small:Boolean=false){
 val tint=if(danger)Danger else if(amber)Amber else if(neutral)Muted else if(brand)Brand else Ok
 val outlined=fact||estimate
 val bg=when{outlined->Color.White;danger->Danger;amber->WarningYellow;neutral->NeutralFill;brand->Brand;else->Ok}
 val ink=when{outlined->tint;amber->Ink;neutral->Ink;else->Color.White}
 val edge=when{
  estimate->Modifier.drawBehind{val w=1.5.dp.toPx();drawRoundRect(tint,topLeft=Offset(w/2,w/2),size=Size(size.width-w,size.height-w),cornerRadius=CornerRadius(3.dp.toPx()),style=Stroke(width=w,pathEffect=PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),3.dp.toPx()))))}
  fact->Modifier.border(1.5.dp,tint,TagShape)
  else->Modifier
 }
 // small: 판 머리줄 오른쪽에 붙이는 작은 표지(12/12). 글자 크기는 같고 안쪽 여백만 줄여 줄 높이를 맞춘다.
 Row(Modifier.background(bg,TagShape).then(edge).padding(horizontal=if(small)6.dp else 9.dp,vertical=if(small)2.dp else 4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(small)3.dp else 5.dp)){
  if(fact)SLIcon("check",Modifier.size(12.dp),tint) else if(estimate)SLIcon("activity",Modifier.size(12.dp),tint);Text(text,fontSize=13.sp,color=ink,fontWeight=FontWeight.Bold,maxLines=1)
 }
}
private fun cardEdge(color:Color)=when(color){Color.White->Color.White;BrandSoft->Color(0xFFB9C9E3);OkSoft->Color(0xFFB4D6C0);PaleAmber->Color(0xFFE9C95C);DangerSoft->Color(0xFFEBB1B1);else->color}
// 흰 카드는 상자가 아니라 먹색 윗선으로 시작하는 구역이다. 색 바탕 상자는 상태(초록·노랑·빨강)를 알릴 때만 남긴다.
@Composable fun SLCard(modifier:Modifier=Modifier,color:Color=Color.White,content:@Composable ColumnScope.()->Unit){
 if(color==Color.White)Column(modifier.fillMaxWidth().sectionRule().padding(top=16.dp,bottom=4.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
 else Surface(modifier.fillMaxWidth(),color=color,shape=SignShape,border=BorderStroke(1.dp,cardEdge(color))) {Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)}
}
// 줄로 나뉜 정보 카드 (와이어프레임 .card.flat)
@Composable fun FlatCard(rows:List<Pair<String,String>>){Column(Modifier.fillMaxWidth().sectionRule().padding(top=2.dp)){rows.forEach{(label,value)->Box(Modifier.padding(vertical=14.dp)){DetailRow(label,value)};HorizontalDivider(color=Line)}}}
// 주 버튼은 먹색으로 꽉 찬 판이다(화면에 하나). 그림자 턱은 없애고, 누르면 판 색이 옅어져 장갑 낀 손에서도 눌림이 보인다.
@Composable fun SLButton(text:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,secondary:Boolean=false,icon:String?=null,color:Color=Brand,large:Boolean=false){
 val press=remember{MutableInteractionSource()};val pressed by press.collectIsPressedAsState()
 // 긴급 시트에서는 방금 밀린 버튼의 누름을 버린다. 빨간 버튼(119)은 막지 않는다.
 val (tracked,click)=guardedClick(onClick,exempt=color==Danger)
 val shape=ButtonShape
 val fill=tone(when{secondary->if(pressed)NeutralFill else Color.White;!enabled->NeutralFill;pressed->androidx.compose.ui.graphics.lerp(color,Color.White,.28f);else->color},Motion.TAP)
 val ink=tone(if(secondary)Ink else if(enabled)Color.White else Muted)
 Box(modifier.fillMaxWidth().then(tracked)){
  Row(Modifier.fillMaxWidth().heightIn(min=if(large)72.dp else if(secondary)54.dp else 60.dp).background(fill,shape).then(if(secondary)Modifier.border(1.5.dp,Frame,shape)else Modifier).clip(shape).clickable(press,null,enabled,role=Role.Button,onClick=click).padding(horizontal=14.dp,vertical=8.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
   if(icon!=null){SLIcon(icon,Modifier.size(22.dp),ink);Spacer(Modifier.width(8.dp))};FitText(text,if(large)22f else if(secondary)17f else 19f,15f,ink,Modifier.weight(1f,fill=false))
  }
 }
}
// 셋째 순위 행동은 밑줄 글자다. 판이 없어 주 버튼과 겨루지 않는다.
@Composable fun GhostButton(text:String,onClick:()->Unit,enabled:Boolean=true,color:Color=Brand){val (tracked,click)=guardedClick(onClick);TextButton(click,Modifier.fillMaxWidth().heightIn(min=48.dp).then(tracked),enabled=enabled){Text(text,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=if(enabled)color else Muted,textDecoration=if(enabled)androidx.compose.ui.text.style.TextDecoration.Underline else null)}}
// 맞물린 두 고리. 작업자와 동료가 서로를 잡고 있다는 뜻
@Composable fun BrandRings(modifier:Modifier=Modifier,ringA:Color=Color(0xFFFFC20E),ringB:Color=Brand){Canvas(modifier){val r=size.height*.37f;val w=size.height*.13f;val y=size.height/2;drawCircle(ringA,r,Offset(size.width/2-r*.46f,y),style=Stroke(w));drawCircle(ringB,r,Offset(size.width/2+r*.46f,y),style=Stroke(w))}}
/** 한 줄에 다 들어가지 않으면 잘린 글자 대신 아무것도 그리지 않는다. 큰 글자에서 상단 제목이 `안/전`처럼 잘리지 않게 한다. */
fun Modifier.hideWhenClipped():Modifier=layout{measurable,constraints->
 val placeable=measurable.measure(constraints.copy(minWidth=0,maxWidth=androidx.compose.ui.unit.Constraints.Infinity))
 if(placeable.width<=constraints.maxWidth)layout(maxOf(placeable.width,constraints.minWidth),placeable.height){placeable.placeRelative(0,0)}
 else layout(constraints.minWidth,0){}
}
@Composable fun BrandMark(size:Int=28){Box(Modifier.size(size.dp).background(Ink,SignShape),contentAlignment=Alignment.Center){BrandRings(Modifier.size(width=(size*.86f).dp,height=(size*.62f).dp),ringB=Color.White)}}
// 한 줄 칸은 키보드의 다음 키로 아래 칸에 넘어간다. 작은 화면에서 키보드와 119 띠가 아래 칸을 가려도 이어서 입력할 수 있게.
@Composable fun SLField(label:String,value:String,onValue:(String)->Unit,placeholder:String="",singleLine:Boolean=true,modifier:Modifier=Modifier,keyboardType:androidx.compose.ui.text.input.KeyboardType=androidx.compose.ui.text.input.KeyboardType.Text,capitalization:androidx.compose.ui.text.input.KeyboardCapitalization=androidx.compose.ui.text.input.KeyboardCapitalization.None){Column(verticalArrangement=Arrangement.spacedBy(6.dp),modifier=modifier){Text(label,fontSize=15.sp,fontWeight=FontWeight.Bold,color=Ink);OutlinedTextField(value,onValue,modifier=Modifier.fillMaxWidth().heightIn(min=54.dp),placeholder={Text(placeholder,fontSize=17.sp,color=Color(0xFF667384))},singleLine=singleLine,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(capitalization=capitalization,keyboardType=keyboardType,imeAction=if(singleLine)androidx.compose.ui.text.input.ImeAction.Next else androidx.compose.ui.text.input.ImeAction.Default),minLines=if(singleLine)1 else 3,shape=ButtonShape,colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=OptionLine,focusedBorderColor=Brand,unfocusedContainerColor=Color.White,focusedContainerColor=Color.White),textStyle=MaterialTheme.typography.bodyLarge.copy(fontSize=17.sp,color=Ink))}}
// 12/12 사용자 피드백: 제목이 26sp 두 줄로 화면 윗부분을 차지했다. 22sp 한 줄을 기본으로 하고 억지 줄바꿈(\n)은 지운다.
/** 화면 제목 한 줄. badge(상태 표지)가 있으면 제목 오른쪽에 같은 줄로 둔다(12/14: 표지만 따로 한 줄을 차지하지 않게). */
@Composable fun ScreenHead(title:String,lead:String?=null,badge:(@Composable ()->Unit)?=null){Column(verticalArrangement=Arrangement.spacedBy(4.dp)){Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){Text(title.oneLine(),Modifier.weight(1f),fontSize=HeadSize,lineHeight=HeadLine,fontWeight=FontWeight.ExtraBold,color=Ink,letterSpacing=(-.5).sp);badge?.invoke()};if(lead!=null)Text(lead,fontSize=16.sp,lineHeight=24.sp,color=Muted)}}
@Composable fun NoteText(text:String,center:Boolean=false){Text(text,Modifier.fillMaxWidth(),fontSize=14.sp,lineHeight=22.sp,color=Muted,textAlign=if(center)TextAlign.Center else TextAlign.Start)}
@Composable fun FlatBox(content:@Composable ColumnScope.()->Unit){Column(Modifier.fillMaxWidth().sectionRule().padding(top=2.dp)){content();HorizontalDivider(color=Line)}}
@Composable fun DetailPad(label:String,value:String){Box(Modifier.padding(vertical=12.dp)){DetailRow(label,value)}}
@Composable fun StepRow(text:String,chip:@Composable ()->Unit){Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){Text(text,Modifier.weight(1f),fontSize=16.sp,lineHeight=23.sp,color=Ink);chip()}}
@Composable fun RadioRow(label:String,selected:Boolean,onClick:()->Unit){val shape=SignShape;val (tracked,click)=guardedClick(onClick);Row(Modifier.fillMaxWidth().heightIn(min=56.dp).background(tone(if(selected)BrandSoft else Color.White),shape).border(if(selected)2.5.dp else 1.5.dp,tone(if(selected)Brand else OptionLine),shape).then(tracked).clickable(role=Role.RadioButton,onClick=click).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){Box(Modifier.size(22.dp).border(if(selected)7.dp else 2.dp,if(selected)Brand else OptionLine,CircleShape));Text(label,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=Ink)}}
// 12/14: 가로로 밀어야 보이던 줄을 다음 줄로 넘긴다. 잘린 칸(`직접 입`)이 보이지 않고, 밀기 몸짓이 필요 없다(14.2).
@OptIn(ExperimentalLayoutApi::class)
@Composable fun PickRow(options:List<String>,selected:Int,onSelect:(Int)->Unit){FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){options.forEachIndexed{i,label->val on=i==selected;val shape=TagShape;Box(Modifier.heightIn(min=48.dp).background(tone(if(on)Brand else Color.White),shape).border(1.5.dp,tone(if(on)Brand else OptionLine),shape).selectable(on,role=Role.RadioButton){onSelect(i)}.padding(horizontal=16.dp),contentAlignment=Alignment.Center){Text(label,fontSize=15.sp,fontWeight=FontWeight.Bold,color=tone(if(on)Color.White else Ink))}}}}
// [시안] 완료 표시는 한 번만 자리를 잡으며 나타난다. 처음부터 다 보이고(투명하지 않음) 크기만 0.86→1로 커진다.
@Composable fun DoneMark(){val reduce=reduceMotion();val grow=remember{Animatable(if(reduce)1f else .86f)}
 LaunchedEffect(Unit){if(!reduce)grow.animateTo(1f,tween(Motion.MOMENT,easing=EaseOut))}
 Box(Modifier.size(88.dp).graphicsLayer{scaleX=grow.value;scaleY=grow.value}.background(Ok,SignShape),contentAlignment=Alignment.Center){SLIcon("check",Modifier.size(48.dp),Color.White)}}
// 시각표. 실선 점은 사람이 확인, 점선 점은 시스템이 추정
@Composable fun TimelineRow(time:String,title:String,detail:String?=null,estimate:Boolean=false,pending:Boolean=false,onClick:(()->Unit)?=null,extra:@Composable ColumnScope.()->Unit={}){Row(Modifier.fillMaxWidth().then(if(onClick!=null)Modifier.clickable(onClick=onClick)else Modifier).padding(vertical=9.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
 Text(time,Modifier.widthIn(min=46.dp),fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted,maxLines=1,softWrap=false)
 Box(Modifier.padding(top=5.dp).size(12.dp).then(if(estimate)Modifier.drawBehind{val w=2.dp.toPx();drawCircle(Amber,size.minDimension/2-w/2,style=Stroke(width=w,pathEffect=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),2.dp.toPx()))))}else Modifier.background(if(pending)PendingMark else Brand,CircleShape)))
 Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){Text(title,fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Bold,color=Ink);if(detail!=null)Text(detail,fontSize=14.sp,lineHeight=21.sp,color=Muted);extra()}
}}
@Composable fun TimelineLegend(){Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){SLPill("사람이 확인",fact=true);SLPill("시스템이 추정",amber=true,estimate=true)}}
// 체험 모드 전용 약도. 실제 위치가 아니다.
@Composable fun SiteSketch(name:String){Column(Modifier.fillMaxWidth().height(200.dp).background(NeutralFill,SignShape),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){Canvas(Modifier.size(width=96.dp,height=64.dp)){val a=Offset(size.width*.2f,size.height*.75f);val b=Offset(size.width*.8f,size.height*.25f);drawLine(Muted,a,b,3.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(8f,10f)));drawCircle(Me,8.dp.toPx(),a);drawCircle(Danger,8.dp.toPx(),b)};Spacer(Modifier.height(8.dp));Text("현장 약도 · 체험 예시",fontSize=14.sp,fontWeight=FontWeight.Bold,color=Muted);Text("파랑: 내 위치 · 빨강: $name 님",fontSize=13.sp,color=Muted)}}
internal val HeadSize=22.sp
internal val HeadLine=29.sp
/** 제목 안의 억지 줄바꿈을 지운다. 길면 한글 단어 단위로 저절로 넘어간다. */
internal fun String.oneLine()=replace("\n"," ")
@Composable fun ScreenTitle(title:String){Text(title.oneLine(),fontSize=HeadSize,lineHeight=HeadLine,color=Ink,fontWeight=FontWeight.ExtraBold,letterSpacing=(-.5).sp)}
// [시안] 제목 위 작은 머리말(eyebrow)을 없앴다. 날짜·출근 시각·가입 단계 같은 정보는 제목 아래 한 줄로 둔다.
@Composable fun PageHeading(eyebrow:String,title:String,subtitle:String?=null){Column(verticalArrangement=Arrangement.spacedBy(4.dp)){Text(title.oneLine(),fontSize=HeadSize,lineHeight=HeadLine,color=Ink,fontWeight=FontWeight.ExtraBold,letterSpacing=(-.5).sp);if(eyebrow.isNotBlank())Text(eyebrow,fontSize=15.sp,color=Muted,fontWeight=FontWeight.Bold);if(subtitle!=null)Text(subtitle,fontSize=15.sp,lineHeight=24.sp,color=Muted)}}
/** 홈 맨 위 한 줄(12/12): 인사와 날짜를 한 줄에. 두 줄 26sp 인사가 화면 윗부분을 차지하던 것을 줄였다. */
@Composable fun GreetingRow(greeting:String,date:String){Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){Text(greeting,Modifier.weight(1f),fontSize=19.sp,lineHeight=25.sp,fontWeight=FontWeight.Bold,color=Ink);Text(date,fontSize=14.sp,color=Muted,maxLines=1)}}
@Composable fun SectionHeading(title:String,action:String?=null,onAction:()->Unit={}){Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){Text(title,fontSize=18.sp,fontWeight=FontWeight.ExtraBold,color=Ink);if(action!=null)TextButton(onAction,contentPadding=PaddingValues(horizontal=0.dp)){Text(action,fontSize=14.sp,color=Muted);Spacer(Modifier.width(3.dp));SLIcon("chevron",Modifier.size(14.dp),Muted)}}}
@Composable fun Avatar(name:String,size:Int=44){Box(Modifier.size(size.dp).background(BrandSoft,SignShape),contentAlignment=Alignment.Center){Text(name.take(1),fontSize=(size*.4).sp,fontWeight=FontWeight.Bold,color=Brand)}}
@Composable fun SmallNote(text:String,amber:Boolean=false){Row(Modifier.fillMaxWidth().then(if(amber)Modifier.background(PaleAmber,SignShape).padding(12.dp)else Modifier.padding(vertical=2.dp)),horizontalArrangement=Arrangement.spacedBy(8.dp)){
 SLIcon(if(amber)"report" else "info",Modifier.size(16.dp),if(amber)Ink else Muted)
 Text(text,fontSize=14.sp,lineHeight=21.sp,color=if(amber)Ink else Muted)
}}
@Composable fun DetailRow(label:String,value:String){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){Text(label,fontSize=16.sp,color=Muted);Text(value,Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.Bold,color=Ink,maxLines=2,textAlign=TextAlign.End)}}
@Composable fun MenuRow(icon:String,title:String,subtitle:String?=null,onClick:()->Unit){Row(Modifier.fillMaxWidth().heightIn(min=62.dp).clickable(onClick=onClick).padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
 SLIcon(icon,Modifier.size(22.dp),Ink)
 Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){Text(title,fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);if(subtitle!=null)Text(subtitle,fontSize=14.sp,color=Muted,lineHeight=20.sp)}
 SLIcon("chevron",Modifier.size(17.dp),Muted)
}}
@Composable fun EmptyState(icon:String,title:String,detail:String){Column(Modifier.fillMaxWidth().padding(vertical=22.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){SLIcon(icon,Modifier.size(28.dp),tint=Muted);Text(title,fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=Ink);Text(detail,fontSize=14.sp,lineHeight=21.sp,color=Muted)}}
/** 사진 파일은 화면 스레드 밖에서 읽는다. 읽는 중이면 [PhotoLoading], 읽지 못하면 null이다. */
object PhotoLoading
@Composable fun rememberPhoto(path:String,sample:Int):Any?=produceState<Any?>(PhotoLoading,path,sample){
 value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){runCatching{BitmapFactory.decodeFile(path,BitmapFactory.Options().apply{inSampleSize=sample})?.asImageBitmap()}.getOrNull()}
}.value
@Composable fun PhotoPreview(path:String,modifier:Modifier=Modifier){
 val shape=modifier.fillMaxWidth().height(180.dp).clip(SignShape)
 when(val photo=rememberPhoto(path,3)){
  is androidx.compose.ui.graphics.ImageBitmap->Image(photo,"촬영한 현장 주변 사진",shape,contentScale=ContentScale.Crop)
  PhotoLoading->Box(shape.background(NeutralFill))
 }
}
@Composable fun PhotoCapture(path:String?,title:String="현장 사진 촬영",hint:String="위험 위치와 주변이 잘 보이게 찍어 주세요.",onCapture:()->Unit){if(path!=null){PhotoPreview(reviewPathOf(path));NoteText("기록에 저장할 때 얼굴은 자동으로 가려요.");TextButton(onCapture,Modifier.fillMaxWidth()){SLIcon("camera",Modifier.size(16.dp));Spacer(Modifier.width(6.dp));Text("사진 다시 촬영",fontSize=14.sp)}}else Surface(Modifier.fillMaxWidth().height(160.dp).clickable(onClick=onCapture),color=Color.White,shape=SignShape,border=BorderStroke(1.5.dp,OptionLine)){
 Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){SLIcon("camera",Modifier.size(30.dp),Ink);Spacer(Modifier.height(10.dp));Text(title,fontSize=16.sp,fontWeight=FontWeight.Bold,color=Ink);Spacer(Modifier.height(4.dp));Text(hint,fontSize=14.sp,color=Muted)}
}}
/**
 * 안전 상태 표지판(초록 판, 흰 글자). 움직임 감시가 켜져 있을 때 `오늘` 화면에 하나만 둔다.
 * 판 색이 상태를 말하므로 안에 상태 알약을 다시 넣지 않는다. 버튼은 흰 보조 버튼만 올린다.
 */
@Composable fun SafetySign(status:String,title:String,detail:String,action:(@Composable ColumnScope.()->Unit)?=null){
 Column(Modifier.fillMaxWidth().background(Ok,SignShape).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
  Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){SLIcon("check",Modifier.size(18.dp),Color.White);Text(status,fontSize=15.sp,fontWeight=FontWeight.Bold,color=Color.White)}
  Text(title.oneLine(),fontSize=HeadSize,lineHeight=HeadLine,fontWeight=FontWeight.Bold,color=Color.White)
  Text(detail,fontSize=16.sp,lineHeight=23.sp,color=Color.White)
  if(action!=null)action()
 }
}
/** 상단 바의 근무 상태. 모든 화면에 보이므로 판을 채우지 않고 작은 네모와 글자로만 둔다. 주의 상태는 SLPill(amber)를 쓴다. */
@Composable fun HeaderStatus(text:String,on:Boolean){val tint=tone(if(on)Ok else Muted)
 Row(Modifier.heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){Box(Modifier.size(8.dp).background(tint));Text(text,fontSize=14.sp,fontWeight=FontWeight.Bold,color=tint,maxLines=1)}
}
/**
 * [12/11 2차] 켜고 끄는 설정 한 줄. 알림 설정·움직임 감시·이름 숨기기가 모두 이 모양을 쓴다.
 * 제목 16sp SemiBold, 설명 14sp 보조 글자, 오른쪽 스위치. 줄 전체를 눌러도 바뀐다(56dp 이상, 장갑 고려).
 */
@Composable fun SettingSwitch(title:String,checked:Boolean,onChange:(Boolean)->Unit,detail:String?=null,enabled:Boolean=true){
 Row(Modifier.fillMaxWidth().heightIn(min=56.dp).toggleable(checked,enabled,role=Role.Switch,onValueChange=onChange),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
  Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){Text(title,fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=Ink);if(detail!=null)Text(detail,fontSize=14.sp,lineHeight=20.sp,color=Muted)}
  Switch(checked,null,enabled=enabled,colors=SwitchDefaults.colors(checkedTrackColor=Brand,uncheckedBorderColor=OptionLine,uncheckedThumbColor=OptionLine))
 }
}
/** [12/11 2차] 기록 한 줄의 표시. 사람이 확인 = 실선 네모 + 체크, 시스템이 추정 = 점선 네모 + 파형. SLPill과 같은 말을 쓴다. */
@Composable fun EvidenceMark(estimate:Boolean){val tint=if(estimate)Amber else Ok
 Box(Modifier.size(30.dp).background(Color.White,TagShape).then(if(estimate)Modifier.drawBehind{val w=1.5.dp.toPx();drawRoundRect(tint,topLeft=Offset(w/2,w/2),size=Size(size.width-w,size.height-w),cornerRadius=CornerRadius(3.dp.toPx()),style=Stroke(width=w,pathEffect=PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),3.dp.toPx()))))}else Modifier.border(1.5.dp,tint,TagShape)),contentAlignment=Alignment.Center){SLIcon(if(estimate)"activity" else "check",Modifier.size(16.dp),tint)}
}
// 경고 테이프. 긴급 화면에만 쓴다.
@Composable fun TapeStrip(){Canvas(Modifier.fillMaxWidth().height(8.dp)){drawRect(Color(0xFFFFC20E));val band=14.dp.toPx();var x=-size.height;while(x<size.width){drawPath(Path().apply{moveTo(x,size.height);lineTo(x+size.height,0f);lineTo(x+size.height+band,0f);lineTo(x+band,size.height);close()},Ink);x+=band*2}}}
// 119 띠. 화면 폭 전체라 장갑 낀 손으로도 누르기 쉽다. 12/10에 높이 56→48(터치 최소), 문구는 "119 전화"만 남겼다.
const val EMERGENCY_STRIP="emergency-strip"
internal val EMERGENCY_STRIP_HEIGHT=48.dp
@Composable fun EmergencyStrip(onDial:()->Unit){Row(Modifier.fillMaxWidth().height(EMERGENCY_STRIP_HEIGHT).background(Danger).clickable(onClick=onDial).testTag(EMERGENCY_STRIP),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
 SLIcon("phone",Modifier.size(20.dp),tint=Color.White)
 Spacer(Modifier.width(8.dp))
 Text("119 전화",fontSize=17.sp,fontWeight=FontWeight.Bold,color=Color.White,maxLines=1,softWrap=false)
}}

/** 긴급 시트 안 큰 119 버튼이 지금 화면에 보이는지. 보이면 시트 아래 띠를 숨겨 119가 두 번 나오지 않게 한다. */
internal val LocalDialShown=compositionLocalOf<MutableState<Boolean>?>{null}
/** 긴급 시트의 큰 119 버튼에 붙인다. 버튼이 대부분 보이면 띠를 숨기고, 스크롤로 가려지면 띠를 보인다. */
@Composable fun Modifier.dialButton():Modifier{
 val shown=LocalDialShown.current?:return this
 DisposableEffect(shown){onDispose{shown.value=false}}
 val bandPx=with(LocalDensity.current){EMERGENCY_STRIP_HEIGHT.toPx()}
 return onGloballyPositioned{c->val b=c.boundsInWindow();val top=c.positionInWindow().y
  shown.value=dialButtonMostlyVisible(c.size.height.toFloat(),b.top,b.bottom,top+c.size.height,bandPx,bandShowing=!shown.value)}
}
/**
 * 큰 119 버튼이 60% 넘게 보이는지. 띠가 떠 있으면 띠가 스크롤 영역을 [bandPx]만큼 줄이므로,
 * 아래가 잘린 버튼은 띠를 숨겼을 때 보일 높이로 판단한다. 그래야 띠가 버튼을 반쯤 덮은 채 남지 않는다.
 */
internal fun dialButtonMostlyVisible(height:Float,clippedTop:Float,clippedBottom:Float,fullBottom:Float,bandPx:Float,bandShowing:Boolean):Boolean{
 if(height<=0f)return false
 val cutAtBottom=clippedBottom>clippedTop&&clippedBottom<fullBottom-0.5f
 val bottom=if(bandShowing&&cutAtBottom)minOf(fullBottom,clippedBottom+bandPx)else clippedBottom
 return bottom-clippedTop>=height*0.6f
}

/**
 * 12/14: 한 줄에 들어가게 글자를 조금 줄인다(min까지). 그래도 넘치면 낱말 단위로 줄을 바꾼다.
 * 반쪽 버튼에서 `사진 없이 마\n무리`처럼 한 글자만 다음 줄로 떨어지던 것을 막는다. 글은 그대로라 TalkBack과 시험이 같은 말을 읽는다.
 */
@Composable fun FitText(text:String,size:Float,min:Float,color:Color,modifier:Modifier=Modifier,weight:FontWeight=FontWeight.Bold,align:TextAlign=TextAlign.Center,lineHeight:Float=size*1.25f){
 // 후보 크기를 모두 두고 한 줄에 들어가는 가장 큰 것만 놓는다. 한 번만 재고(intrinsic 너비), 칸 높이 맞춤(IntrinsicSize)과도 함께 쓸 수 있다.
 val sizes=remember(size,min){generateSequence(size){it-1.5f}.takeWhile{it>min}.toList()+min}
 Layout({sizes.forEachIndexed{i,s->val wrap=i==sizes.lastIndex;Text(text,Modifier.clearAndSetSemantics{},fontSize=s.sp,lineHeight=(lineHeight*s/size).sp,fontWeight=weight,color=color,textAlign=align,maxLines=if(wrap)Int.MAX_VALUE else 1,softWrap=wrap)}},modifier.semantics{this.text=androidx.compose.ui.text.AnnotatedString(text)}){parts,c->
  val pick=(0 until parts.lastIndex).firstOrNull{c.maxWidth==Constraints.Infinity||parts[it].maxIntrinsicWidth(Constraints.Infinity)<=c.maxWidth}?:parts.lastIndex
  val p=parts[pick].measure(c.copy(minWidth=0,minHeight=0))
  layout(maxOf(p.width,c.minWidth),maxOf(p.height,c.minHeight)){p.placeRelative((maxOf(p.width,c.minWidth)-p.width)/2,(maxOf(p.height,c.minHeight)-p.height)/2)}
 }
}

/** 12/14: 일반 시트의 주 행동을 아래 고정 줄에 둔다(엄지가 닿는 같은 자리). 시트 밖(탭 화면·화면 캡처)에서는 그 자리에 그린다. */
class SheetDock{internal var owner by mutableStateOf<Any?>(null);var action by mutableStateOf<(@Composable ColumnScope.()->Unit)?>(null);internal set}
val LocalSheetDock=staticCompositionLocalOf<SheetDock?>{null}
@Composable fun PinnedAction(content:@Composable ColumnScope.()->Unit){
 val dock=LocalSheetDock.current
 if(dock==null){Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp),content=content);return}
 val latest=rememberUpdatedState(content);val token=remember{Any()}
 DisposableEffect(dock){dock.owner=token;dock.action={latest.value(this)};onDispose{if(dock.owner===token){dock.owner=null;dock.action=null}}}
}
