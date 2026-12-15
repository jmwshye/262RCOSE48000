"""Compare Android barometers with surveyed NIST AS4/AS5 reference points."""

import argparse
from bisect import bisect_left, bisect_right
import csv
from pathlib import Path
import statistics
import struct
from zipfile import ZipFile

from prepare_perfloc import fields, varint


def records(data):
    offset = 0
    while offset < len(data):
        length, start = varint(data, offset)
        offset = start + length
        if not length or offset > len(data):
            raise ValueError("Invalid delimited record")
        yield dict(fields(data[start:offset]))


def pressure_samples(data):
    for record in records(data):
        event = dict(fields(record[4]))
        if event[1] == 6:
            packed = dict(fields(event[4]))[1]
            yield record[2], struct.unpack_from("<f", packed)[0]


def read_routes(archive_path, half_window_ms):
    with ZipFile(archive_path) as archive:
        names = [name for name in archive.namelist() if not name.startswith("__MACOSX/")]
        for scenario in ("AS4", "AS5"):
            route_file, = (name for name in names if Path(name).name.startswith(f"{scenario}_Scenario_Description_"))
            route = {
                int(row["Index"]): float(row["Elevation (m)"])
                for row in csv.DictReader(archive.read(route_file).decode("utf-8-sig").splitlines())
            }
            for name in sorted(name for name in names if Path(name).name.startswith(f"{scenario}_") and name.endswith("_Dots_New.pbs")):
                device = Path(name).stem.removeprefix(f"{scenario}_").removesuffix("_Dots_New")
                hits = [(record.get(1, 0), record[2]) for record in records(archive.read(name))]
                if [index for index, _ in hits] != sorted(route) or any(a >= b for (_, a), (_, b) in zip(hits, hits[1:])):
                    raise ValueError(f"Dot IDs or timestamp order mismatch in {name}")
                raw = list(pressure_samples(archive.read(name.replace("_Dots_New", "_Sensors_New"))))
                samples = sorted((time, pressure) for time, pressure in raw if 800 <= pressure <= 1100)
                timestamps = [time for time, _ in samples]
                dots = []
                for index, at in hits:
                    window = samples[bisect_left(timestamps, at - half_window_ms):bisect_right(timestamps, at + half_window_ms)]
                    median = statistics.median(pressure for _, pressure in window) if len(window) >= 2 else None
                    dots.append((index, at, route[index], median, len(window)))
                print(scenario, device, f"raw={len(raw)} removed={len(raw) - len(samples)} matched={sum(d[3] is not None for d in dots)}/{len(dots)}")
                yield scenario, device, dots


def compare(scenario, device, dots):
    # Five-dot stair windows add longer changes near the app's threshold.
    # Keep them separate from the adjacent comparisons because the windows overlap.
    for stride in ((1, 4) if scenario == "AS4" else (1,)):
        for before, after in zip(dots, dots[stride:]):
            start, start_ms, z_before, p_before, n_before = before
            end, end_ms, z_after, p_after, n_after = after
            if p_before is None or p_after is None:
                continue
            reference = z_after - z_before
            estimated = (p_before - p_after) * 8.3
            yield dict(scenario=scenario, device=device, dot_stride=stride, start_dot=start, end_dot=end,
                       duration_s=(end_ms - start_ms) / 1000, samples_before=n_before, samples_after=n_after,
                       pressure_before_hpa=p_before, pressure_after_hpa=p_after, reference_m=reference,
                       estimated_m=estimated, error_m=estimated - reference,
                       reference_down_at_least_2m=int(reference <= -2), estimated_down_at_least_2m=int(estimated <= -2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archives", type=Path, nargs="+")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--half-window-ms", type=int, default=500)
    args = parser.parse_args()
    rows = [row for path in args.archives for route in read_routes(path, args.half_window_ms) for row in compare(*route)]
    with args.output.open("w", newline="", encoding="utf-8") as output:
        writer = csv.DictWriter(output, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


if __name__ == "__main__":
    main()
