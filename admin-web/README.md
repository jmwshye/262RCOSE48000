# 안전고리 관리자 웹

현장 반장이 PC나 폰 브라우저에서 보는 화면. React + Vite + Leaflet. `backend/`(NestJS) API에 연결한다.

## 실행

```powershell
cd admin-web
npm install
npm run dev
```

브라우저에서 http://localhost:5173 을 연다. 처음에는 **시연 데이터**(지어낸 현장·이름)로 뜬다.

## 서버에 연결

1. `backend` 서버를 실행한다(backend/README.md).
2. 서버 `.env`의 `ADMIN_WEB_ORIGIN=http://localhost:5173`
3. 웹 왼쪽 아래 `시연 데이터` → 서버 주소와 **반장** 계정으로 로그인

폰에서 보기(USB 연결): `adb reverse tcp:5173 tcp:5173`, 서버도 쓰면 `adb reverse tcp:3000 tcp:3000` 뒤 폰 브라우저에서 http://localhost:5173 . 폭이 좁으면 메뉴가 위쪽 한 줄로 바뀌고, 119 버튼이 있는 윗줄은 스크롤해도 붙어 있다. 표는 옆으로 밀어서 본다.

서버에 아직 없는 것(화면에 표시됨):

- v1 판정: 서버가 받기 전에는 판정 종류별 수가 "판정 없음"
- 현장 테두리·동 경계: 이 브라우저(localStorage)에만 저장. `서버 형식으로 내보내기`로 JSON을 받을 수 있음

## 화면

| 메뉴 | 와이어프레임 |
| --- | --- |
| 현장 대시보드 | W-1 |
| 동 현황판 | W-9 (이름 없이 숫자만, 점 지도·히트맵 없음) |
| 호출 기록 · 상세 | W-7 |
| 위험 신고 · 조치 | W-3 (익명 신고자 비표시) |
| 작업자 관리 | W-2 (위치 이력 없음) |
| 안전 타임라인 | W-4 (정정만 추가) |
| 근로 기록 | W-5 (예상 일당은 실지급 아님, 오늘 퇴근 전은 "근무 중") |
| 보고서 | W-6 (월간 집계·사고 경위, 법적 판단 아님) |
| 현장 경계 | W-8 |

내려받기: 서버 연결 시 근로 CSV·PDF, 월간 PDF·집계 CSV, 사고 경위 PDF. 시연 데이터는 근로 기록 CSV만(브라우저에서 생성).

쓰기 동작(서버 규칙 그대로, 끝나면 화면을 다시 읽음):

| 동작 | 화면 | 서버 | 조건 |
| --- | --- | --- | --- |
| 다시 호출 | 호출 상세(응답 없음일 때만, 확인 한 번 더) | `PUT /incidents/{id}/retry` | 거절하지 않은 사람에게 다시 알림. 직접 확인 안내는 그대로 |
| 담당 지정 | 위험 신고 · 조치 | `PUT /sites/{id}/risks/{riskId}/request` | 미조치 신고만. 담당자에게 알림 |
| 동료 바꾸기 | 작업자 관리 | `PUT /sites/{id}/buddy-assignment` | 지금 출근한 사람끼리 또는 반장. 원래 짝은 반장이 확인, 교차 확인은 새로 |

재확인(위험 조치 확인)은 웹에 두지 않는다. 신고자·조치자가 아닌 동료가 현장에서 앱으로 한다.
시연 데이터에서는 이 탭에만 반영되고 알림이 없다. 시연 데이터에는 응답 없는 호출이 없어 다시 호출은 서버 연결에서만 볼 수 있다.

응답 없는 호출 만들기(시험 서버): `node .devdb/unanswered.mjs` (약 45초 뒤 응답 없음)

## 검사

```powershell
npm test        # 동 집계, 근로 집계, 시연 쓰기 동작 규칙
npm run build   # 타입 검사 + 빌드
```

## 시험 서버 (PostgreSQL 없이)

`.devdb/`에 포터블 PostgreSQL 18(embedded-postgres)이 있다. 데이터는 `.devdb/data`에만 남는다.

```powershell
# 1) DB (포트 5433)
cd admin-web\.devdb; npm install; node start.mjs   # 처음 실행 때 .pw(DB 비밀번호)를 만든다
# 2) 백엔드 (backend\에서, .env 파일 없이 환경변수로)
$pw = Get-Content ..\admin-web\.devdb\.pw
$env:DATABASE_URL = "postgresql://postgres:$pw@127.0.0.1:5433/safeloop"; $env:ADMIN_WEB_ORIGIN = "http://localhost:5173"
npm run db:migrate; node dist/main.js
# 3) 가짜 반장·작업자·출근·위험·호출 만들기 → .devdb/accounts.json
cd admin-web\.devdb; node seed.mjs
```

- 윈도 사용자 이름에 한글이 있으면 UTF8 틀이 만들어지지 않아 DB 틀은 EUC_KR, 앱 DB(`safeloop`)는 UTF8로 따로 만든다.
- `.devdb/data`, `.pw`, `accounts.json`(시험 계정·토큰)은 git에 올리지 않는다.
- FCM 설정이 없어 호출 푸시는 실제로 나가지 않는다(화면에 "푸시 보내지 못함").
- 동 경계는 서버에 칸이 없어 브라우저에만 있다. 시험 현장에는 경계를 따로 그려야 동 현황판에 숫자가 나뉜다.
