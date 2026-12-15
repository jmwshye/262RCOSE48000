"""기압 높이 시험 분석. 시험 계획: docs/시험-기압-높이.md

앱(개발용 빌드) "감지 시험 기록 > 기압 시험 CSV 내보내기"로 받은 CSV를 읽어 세 방식을 비교한다.

  A  두 폰, 보정 없음      : 시험 폰과 기준 폰의 같은 순간 기압 차이만 쓴다. 기종마다 다른 절대값이 그대로 남는다.
  B  기상청 + 출근 보정    : 보정값 = 시험 폰(출근) - 기상청(출근). 지금 출근한 곳의 기압 = 기상청(지금) + 보정값.
                             서버 backend/src/weather/height.ts와 같은 계산이다.
  C  현장 기준 폰 + 보정   : 보정값 = 시험 폰(출근) - 기준 폰(출근). 지금 출근한 곳의 기압 = 기준 폰(지금) + 보정값.

높이는 기압 고도 공식으로 바꾼다. 기온은 같은 줄의 기상청 기온(없으면 15도).
정답은 사람이 앱에서 고른 층과 그 건물에서 잰 층 높이다(label_height_m, 1층 바닥 기준).
출근(보정)도 1층에서 했다고 보고, 폰을 드는 높이는 시험 내내 같다고 본다(손 또는 같은 주머니).

결과는 팀원이 정해진 건물에서 만든 기록이다. 현장 성능이라고 말하지 않는다.
표준 라이브러리만 쓴다. 실행: python analyze.py 시험폰.csv 기준폰.csv [--out 결과폴더]
"""

from __future__ import annotations

import argparse
import csv
import math
import statistics
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

RD_OVER_G = 287.05 / 9.80665
KELVIN = 273.15
DEFAULT_TA_C = 15.0
# 서버 phoneReadingProblem과 같은 기준
MAX_SPREAD_HPA = 0.3
MIN_SAMPLES = 3
# 기준 폰 값과 짝지을 때 허용하는 시각 차이(초). 두 폰 모두 10초마다 남긴다.
PAIR_GAP_S = 30
WITHIN_M = 3.0


def height_above(ref_hpa: float, p_hpa: float, ta_c: float | None) -> float:
    """기준 기압(ref_hpa)인 높이보다 p_hpa인 곳이 몇 m 위인지"""
    t = (DEFAULT_TA_C if ta_c is None else ta_c) + KELVIN
    return RD_OVER_G * t * math.log(ref_hpa / p_hpa)


def num(value: str) -> float | None:
    try:
        v = float(value)
    except (TypeError, ValueError):
        return None
    return v if math.isfinite(v) else None


@dataclass
class Row:
    at: float  # epoch 초
    role: str
    event: str
    device: str
    hpa: float
    samples: int
    spread: float
    kma_hpa: float | None
    kma_ta: float | None
    floor: str
    truth_m: float | None

    @property
    def usable(self) -> bool:
        return self.samples >= MIN_SAMPLES and self.spread <= MAX_SPREAD_HPA


def read_rows(paths: list[Path]) -> list[Row]:
    rows: list[Row] = []
    for path in paths:
        with path.open(encoding="utf-8", newline="") as f:
            for r in csv.DictReader(f):
                hpa = num(r.get("phone_hpa", ""))
                if hpa is None:
                    continue
                rows.append(
                    Row(
                        at=datetime.fromisoformat(r["time"]).timestamp(),
                        role=r.get("role", ""),
                        event=r.get("event", ""),
                        device=r.get("device", ""),
                        hpa=hpa,
                        samples=int(num(r.get("samples", "")) or 0),
                        spread=num(r.get("spread_hpa", "")) or 0.0,
                        kma_hpa=num(r.get("kma_hpa", "")),
                        kma_ta=num(r.get("kma_ta", "")),
                        floor=r.get("label_floor", ""),
                        truth_m=num(r.get("label_height_m", "")),
                    )
                )
    rows.sort(key=lambda x: x.at)
    return rows


def nearest(rows: list[Row], at: float, gap_s: float) -> Row | None:
    best = min(rows, key=lambda r: abs(r.at - at), default=None)
    return best if best is not None and abs(best.at - at) <= gap_s else None


def calibration_row(test: list[Row]) -> Row | None:
    """출근 때 읽은 값. 없으면 1층(정답 0m)에서 남긴 첫 줄"""
    for r in test:
        if r.event == "check_in" and r.usable:
            return r
    for r in test:
        if r.event == "log" and r.usable and r.truth_m == 0:
            return r
    return None


def estimates(test: list[Row], ref: list[Row]):
    cal = calibration_row(test)
    if cal is None:
        raise SystemExit("보정에 쓸 줄이 없습니다. 출근(check_in) 줄이나 1층에서 남긴 줄이 필요합니다.")
    ref_cal = nearest(ref, cal.at, PAIR_GAP_S) if ref else None
    out = []
    for r in test:
        if r is cal or r.event != "log" or not r.usable or r.truth_m is None:
            continue
        hours = (r.at - cal.at) / 3600
        ta = r.kma_ta
        e: dict[str, float | None] = {"A": None, "B": None, "C": None}
        now_ref = nearest(ref, r.at, PAIR_GAP_S) if ref else None
        if now_ref is not None and now_ref.usable:
            e["A"] = height_above(now_ref.hpa, r.hpa, ta)
            if ref_cal is not None and ref_cal.usable:
                e["C"] = height_above(now_ref.hpa + (cal.hpa - ref_cal.hpa), r.hpa, ta)
        if r.kma_hpa is not None and cal.kma_hpa is not None:
            e["B"] = height_above(r.kma_hpa + (cal.hpa - cal.kma_hpa), r.hpa, ta)
        out.append((r, hours, e))
    return cal, ref_cal, out


def percentile(values: list[float], q: float) -> float:
    s = sorted(values)
    if not s:
        return float("nan")
    k = (len(s) - 1) * q
    lo, hi = math.floor(k), math.ceil(k)
    return s[lo] + (s[hi] - s[lo]) * (k - lo)


def summary(errors: list[float]) -> dict[str, float]:
    if not errors:
        return {"n": 0}
    absolute = [abs(x) for x in errors]
    return {
        "n": len(errors),
        "within_3m": sum(a <= WITHIN_M for a in absolute) / len(absolute),
        "mean_error_m": statistics.fmean(errors),
        "median_abs_m": statistics.median(absolute),
        "p95_abs_m": percentile(absolute, 0.95),
        "max_abs_m": max(absolute),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="기압 높이 시험 분석 (A: 두 폰, B: 기상청+출근 보정, C: 기준 폰+보정)")
    parser.add_argument("csv", nargs="+", type=Path, help="앱에서 내보낸 CSV. 시험 폰과 기준 폰 파일을 함께 준다")
    parser.add_argument("--out", type=Path, default=Path("result"), help="결과 폴더")
    parser.add_argument("--device", help="시험 폰이 여러 대면 기종 이름으로 고른다")
    args = parser.parse_args()

    rows = read_rows(args.csv)
    test = [r for r in rows if r.role == "test" and (args.device is None or r.device == args.device)]
    ref = [r for r in rows if r.role == "reference"]
    devices = sorted({r.device for r in test})
    if len(devices) > 1:
        raise SystemExit(f"시험 폰이 여러 대입니다: {devices}. --device로 하나를 고르세요.")
    cal, ref_cal, est = estimates(test, ref)

    args.out.mkdir(parents=True, exist_ok=True)
    with (args.out / "errors.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["time", "hours_since_calibration", "label_floor", "truth_m", "A_m", "B_m", "C_m", "A_err", "B_err", "C_err"])
        for r, hours, e in est:
            def fmt(v):
                return "" if v is None else f"{v:.2f}"
            errs = [None if e[k] is None else e[k] - r.truth_m for k in "ABC"]
            w.writerow([datetime.fromtimestamp(r.at).isoformat(timespec="seconds"), f"{hours:.2f}", r.floor, fmt(r.truth_m),
                        *[fmt(e[k]) for k in "ABC"], *[fmt(x) for x in errs]])

    lines = [
        "# 기압 높이 시험 결과",
        "",
        "팀원이 정해진 건물에서 만든 기록입니다. 현장 성능이 아닙니다.",
        "",
        f"- 시험 폰: {devices[0] if devices else '-'} · 쓴 줄 {len(est)}",
        f"- 보정: {datetime.fromtimestamp(cal.at).isoformat(timespec='seconds')} ({'출근' if cal.event == 'check_in' else '1층 첫 줄'})"
        + ("" if cal.kma_hpa is not None else " · 기상청 값 없음, B 계산 불가")
        + ("" if ref_cal is not None else " · 기준 폰 값 없음, C 계산 불가"),
        "",
        "| 방식 | 줄 수 | ±3m 안 | 평균 오차 | 절대 오차 중앙값 | 절대 오차 95% | 절대 오차 최대 |",
        "| --- | --- | --- | --- | --- | --- | --- |",
    ]
    names = {"A": "A 두 폰, 보정 없음", "B": "B 기상청 + 출근 보정", "C": "C 기준 폰 + 보정"}
    for k in "ABC":
        s = summary([e[k] - r.truth_m for r, _, e in est if e[k] is not None])
        if s["n"] == 0:
            lines.append(f"| {names[k]} | 0 | - | - | - | - | - |")
            continue
        lines.append(f"| {names[k]} | {s['n']} | {s['within_3m']:.0%} | {s['mean_error_m']:+.2f}m | {s['median_abs_m']:.2f}m"
                     f" | {s['p95_abs_m']:.2f}m | {s['max_abs_m']:.2f}m |")

    lines += ["", "## 보정 뒤 시간에 따른 오차 (±3m 안 비율 / 절대 오차 중앙값 (줄 수))", "", "| 보정 뒤 | A | B | C |", "| --- | --- | --- | --- |"]
    last_hour = int(max((h for _, h, _ in est), default=0))
    for hour in range(last_hour + 1):
        cells = []
        for k in "ABC":
            s = summary([e[k] - r.truth_m for r, h, e in est if e[k] is not None and hour <= h < hour + 1])
            cells.append("-" if s["n"] == 0 else f"{s['within_3m']:.0%} / {s['median_abs_m']:.1f}m ({s['n']})")
        lines.append(f"| {hour}~{hour + 1}시간 | " + " | ".join(cells) + " |")
    lines += ["", "자세한 줄별 값은 errors.csv에 있습니다."]
    (args.out / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
