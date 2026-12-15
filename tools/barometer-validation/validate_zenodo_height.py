"""Compare Zenodo 15046577 raw pressure with optical height at labeled transitions."""

import argparse
from bisect import bisect_left, bisect_right
import csv
import hashlib
import math
from pathlib import Path
import statistics
import struct
import sys
from urllib.request import urlopen
import zlib


SOURCE_MD5 = "3b38f971420292c96a8a2971456282ee"


def read_mat(stream):
    # This record contains one little-endian MATLAB v5 compressed struct.
    header = stream.read(136)
    if header[126:128] != b"IM" or struct.unpack_from("<I", header, 128)[0] != 15:
        raise ValueError("Expected the compressed little-endian MAT file for Zenodo 15046577")
    digest = hashlib.md5(header)
    decoder = zlib.decompressobj()
    payload = bytearray()
    while chunk := stream.read(1024 * 1024):
        digest.update(chunk)
        payload.extend(decoder.decompress(chunk))
    if not decoder.eof or digest.hexdigest() != SOURCE_MD5:
        raise ValueError("Zenodo download is incomplete or differs from the published checksum")
    return memoryview(payload)


def mat_elements(data):
    offset = 0
    while offset < len(data):
        kind, size = struct.unpack_from("<II", data, offset)
        if kind >> 16:  # Small data element, stored in the tag word's second half.
            yield kind & 0xFFFF, data[offset + 4:offset + 4 + (kind >> 16)]
            offset += 8
        else:
            yield kind, data[offset + 8:offset + 8 + size]
            offset += 8 + (size + 7) // 8 * 8


def mat_fields(matrix):
    flags, dims, name, width, names, *values = mat_elements(matrix)
    if flags[1][0] != 2 or struct.unpack("<ii", dims[1]) != (1, 1):
        raise ValueError("Expected a scalar MATLAB struct")
    width, = struct.unpack("<i", width[1])
    for offset, (kind, value) in zip(range(0, len(names[1]), width), values, strict=True):
        if kind != 14:
            raise ValueError("Expected a MATLAB matrix field")
        yield bytes(names[1][offset:offset + width]).rstrip(b"\0").decode("ascii"), value


def mat_vector(matrix):
    _, dims, _, (kind, values) = mat_elements(matrix)
    if 1 not in struct.unpack("<ii", dims[1]):
        raise ValueError("Expected a MATLAB vector")
    code = {3: "h", 4: "H", 5: "i", 6: "I", 9: "d"}[kind]
    return [item for (item,) in struct.iter_unpack(f"<{code}", values)]


def comparisons(payload, half_window_s):
    (kind, subjects), = mat_elements(payload)
    if kind != 14:
        raise ValueError("Invalid top-level MATLAB matrix")
    for subject, subject_data in mat_fields(subjects):
        for session, session_data in mat_fields(subject_data):
            fields = dict(mat_fields(session_data))
            time, height, pressure, transitions = (mat_vector(fields[key]) for key in (
                "time", "referenceHeight", "barometerRaw", "referenceTransitions"))
            decreasing = sum(a > b for a, b in zip(time, time[1:]))
            if len(time) != len(height) or len(time) != len(pressure) or decreasing:
                print(f"Skipped {subject} {session}: time={len(time)}, height={len(height)}, "
                      f"pressure={len(pressure)}, backwards timestamps={decreasing}, "
                      f"annotated transitions={len(transitions) // 2}", file=sys.stderr)
                continue
            for trial, (start, end) in enumerate(zip(transitions[::2], transitions[1::2], strict=True), 1):
                if not 1 <= start < end <= len(time):
                    raise ValueError(f"Invalid MATLAB transition indices in {subject} {session}")
                endpoints = []
                for at in (time[start - 1], time[end - 1]):
                    first = bisect_left(time, at - half_window_s)
                    stop = bisect_right(time, at + half_window_s)
                    valid = [(h, p) for h, p in zip(height[first:stop], pressure[first:stop])
                             if math.isfinite(h) and 80000 <= p <= 110000]
                    if len(valid) < 2:
                        raise ValueError(f"Missing endpoint measurements in {subject} {session} transition {trial}")
                    hs, ps = zip(*valid)
                    endpoints.append((statistics.median(hs), statistics.median(ps)))
                (h_before, p_before), (h_after, p_after) = endpoints
                reference = h_after - h_before
                estimated = (p_before - p_after) * (8.3 / 100)
                yield dict(subject=subject, session=session, transition=trial, start_sample=start,
                           end_sample=end, duration_s=time[end - 1] - time[start - 1],
                           pressure_before_pa=p_before, pressure_after_pa=p_after, reference_m=reference,
                           estimated_m=estimated, error_m=estimated - reference)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", help="Path to data.mat or its HTTPS file URL")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--half-window-s", type=float, default=0.25)
    args = parser.parse_args()
    source = urlopen(args.source, timeout=60) if args.source.startswith("https://") else Path(args.source).open("rb")
    with source:
        rows = list(comparisons(read_mat(source), args.half_window_s))
    with args.output.open("w", newline="", encoding="utf-8") as output:
        writer = csv.DictWriter(output, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    print(f"Verified Zenodo checksum and wrote {len(rows)} transitions")


if __name__ == "__main__":
    main()
