# 기압계 공개 데이터 평가 재현

원본 파일의 버전과 해시는 [검증 문서](../../docs/기압계-성능-평가.md)에 있다. 먼저 [사용 현황](../../docs/공개-데이터셋.md#사용-현황)을 확인하고, 이미 받은 원본을 사용한다. 명령은 저장소 루트 기준이며 입력과 결과를 저장소 밖에 둔다. 아래 예의 `$data`는 데이터 폴더이고 `$out`은 이번 재생 전용 출력 폴더다.

## 기압 높이 비교

Python 3.11 이상과 표준 라이브러리를 사용한다. NIST의 2m 판정 비교는 결과 CSV에서 `scenario=AS4`, `dot_stride=4`, `-2 < reference_m <= -1.5`인 행을 선택한 다음 `estimated_down_at_least_2m`을 집계한다. 상승을 양수로 표현한다.

```powershell
$data = 'C:\datasets\safeloop'
$out = 'C:\datasets\safeloop-replay-pr34'
$tools = 'tools/barometer-validation'
New-Item -ItemType Directory -Force -Path $out | Out-Null
python "$tools/validate_perfloc_height.py" "$data/Google_Pixel_XL.zip" "$data/Four_Phones.zip" --output "$out/perfloc-height.csv"
python "$tools/validate_zenodo_height.py" "$data/data.mat" --output "$out/zenodo-height.csv"
python "$tools/validate_zenodo_height.py" "$data/data.mat" --half-window-s 0.011 --output "$out/zenodo-height-short-window.csv"
```

## PR #34 앱 재생

JDK, Kotlin/JVM 컴파일러, Maven Central의 `org.json:json:20240303` JAR를 사용한다. `$app34`에는 앱 코드가 검증 커밋 `1051aba80b545ca46f6f4eaa3af7d477aabae21a`로 체크아웃된 폴더를 지정한다.

```powershell
$app34 = 'C:\work\safeloop-app-pr34'
$json = "$data/json-20240303.jar"
$appSources = @('MotionDetector', 'PostureConfirmation', 'FallAssessment', 'SensorTrace', 'TraceReplay') |
    ForEach-Object { "$app34/app/src/main/java/com/safeloop/app/$_.kt" }
$replayers = @('ReplayFfh', 'ReplayBarometer', 'ReplayGeoFatigue') |
    ForEach-Object { "$tools/$_.kt" }
kotlinc @appSources @replayers -cp $json -include-runtime -d "$out/replay.jar"
$classpath = "$out/replay.jar;$json"

java -cp $classpath com.safeloop.app.ReplayFfhKt "$data/0120_FFH1_ACC.txt" "$data/0120_FFH1_ENV.txt" --on-body > "$out/ffh-windows.csv"
python "$tools/summarize_ffh_candidates.py" "$data/0120_FFH1_ACC.txt" "$out/ffh-windows.csv" "$out/ffh-candidates.csv"

python "$tools/prepare_perfloc.py" "$out/nist" "$data/Google_Pixel_XL.zip" "$data/Four_Phones.zip"
$nist = (Get-ChildItem "$out/nist/*.csv").FullName
java -cp $classpath com.safeloop.app.ReplayBarometerKt @nist > "$out/perfloc-replay.csv"

$geoOriginals = @('p0-ramp', 'p0-stairs', 'p1-ramp', 'p1-stairs', 'p2-ramp', 'p2-stairs') |
    ForEach-Object { "$data/$_.csv" }
python "$tools/prepare_geofatigue.py" "$out/geo" @geoOriginals
$geo = (Get-ChildItem "$out/geo/*.tab.gz").FullName
java -cp $classpath com.safeloop.app.ReplayGeoFatigueKt @geo > "$out/geofatigue-replay.csv"
```

FFH의 후보별 CSV는 입력 간격별로 `motion_detected`, `height_drop`, `alert_and_height_drop`을 집계한다. `first_impact_in_cooldown`은 후보의 첫 충격이 직전 감지 뒤 20초 이내였음을 뜻한다. NIST는 `summary` 레코드에서 기기별로 `detections`, `height_drops`, `height_drops_at_detection`을 집계한다. GeoFatigue 정상 이동의 분모에는 `pressure_rows`가 0보다 큰 기록을 사용한다. 재생기 CSV의 `high_risk=false`는 구버전 집계 스크립트와 호환하기 위한 값이며 PR #34 코드는 양쪽 모드에 같은 감지기를 사용한다.
