"""Estimate event times independently of SafeLoop and match them to its replay."""

import argparse
from bisect import bisect_right
import csv
from datetime import datetime
import math
from pathlib import Path


START = datetime(2025, 1, 21, 2, 0)
MATCH_MS = 1000


def read_acceleration(path):
    with path.open(encoding="utf-8", newline="") as stream:
        for row in csv.reader(stream):
            time = datetime.fromisoformat("2025-" + row[1].strip())
            axes = [int(row[i]) + int(row[i + 1]) / 1_000_000 for i in (2, 4, 6)]
            yield round((time - START).total_seconds() * 1000), math.hypot(*axes) / 9.81


def candidate_impacts(samples, low_duration_ms=300):
    # Use raw acceleration only. Neither pressure nor the app's output picks the candidates.
    low_runs = []
    start = None
    for time, magnitude in samples:
        if magnitude >= 0.5:
            if start is not None:
                low_runs.append((start, end))
                start = None
            continue
        if start is None:
            start = time
        end = time
    if start is not None:
        low_runs.append((start, end))

    times = [time for time, _ in samples]
    groups = []
    for start, end in low_runs:
        if end - start < low_duration_ms:
            continue
        after = samples[bisect_right(times, end):bisect_right(times, end + 500)]
        peak = next((time for time, magnitude in after if magnitude >= 3.0), None)
        if peak is None:
            continue
        if not groups or peak - groups[-1][-1] > 3000:
            groups.append([])
        groups[-1].append(peak)
    return groups


def match(groups, windows):
    matched = [[] for group in groups]
    unmatched = []
    for window in windows:
        time = int(window["impact_ms"])
        distances = [min(abs(time - impact) for impact in group) for group in groups]
        closest = min(range(len(groups)), key=distances.__getitem__)
        if distances[closest] <= MATCH_MS:
            matched[closest].append(window)
        else:
            unmatched.append(time)
    return matched, unmatched


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("acceleration", type=Path)
    parser.add_argument("windows", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    samples = list(read_acceleration(args.acceleration))
    groups = candidate_impacts(samples)
    with args.windows.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        on_body = "pressure_accepted" in reader.fieldnames
        windows = list(reader)
    with args.output.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        header = ("accel_period_ms", "high_risk", "candidate_id", "reference_impacts_ms",
                  "app_impacts_ms", "motion_detected", "pressure_accepted", "both", "first_impact_in_cooldown")
        writer.writerow(header + ("height_drop", "alert_and_height_drop") if on_body else header)
        for period, high_risk in dict.fromkeys((r["accel_period_ms"], r["high_risk"]) for r in windows):
            run = [r for r in windows if (r["accel_period_ms"], r["high_risk"]) == (period, high_risk)]
            matches, unmatched = match(groups, run)
            alerts = [int(r["end_ms"]) for r in run if r["motion_detected"] == "true"]
            for case_id, (reference, app) in enumerate(zip(groups, matches), 1):
                motion = any(r["motion_detected"] == "true" for r in app)
                pressure_col = "pressure_accepted" if on_body else "phone_only"
                pressure = any(r[pressure_col] == "true" for r in app)
                both = any(r["motion_detected"] == r[pressure_col] == "true" for r in app)
                cooldown = any(at <= reference[0] < at + 20_000 for at in alerts)
                row = (period, high_risk, case_id, " ".join(map(str, reference)),
                       " ".join(r["impact_ms"] for r in app), motion, pressure, both, cooldown)
                if on_body:
                    height = any(r["assessment"] == "HEIGHT_DROP" for r in app)
                    alerted_height = any(r["motion_detected"] == "true" and r["assessment"] == "HEIGHT_DROP" for r in app)
                    row += (height, alerted_height)
                writer.writerow(row)
            print(f"period={period}, high_risk={high_risk}, unmatched app impacts={unmatched}")
    print("Candidate counts by minimum low-acceleration duration:",
          {ms: len(candidate_impacts(samples, ms)) for ms in (250, 300, 350, 400)})


if __name__ == "__main__":
    main()
