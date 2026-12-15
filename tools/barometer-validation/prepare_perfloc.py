"""Extract the AS4/AS5 Android sensor streams from the official NIST archives."""

import argparse
from collections import Counter
import csv
from pathlib import Path
import re
import struct
from zipfile import ZipFile


def varint(data, offset):
    value = 0
    for shift in range(0, 70, 7):
        byte = data[offset]
        offset += 1
        value |= (byte & 127) << shift
        if byte < 128:
            return value, offset
    raise ValueError("Invalid protobuf varint")


def fields(data):
    offset = 0
    while offset < len(data):
        key, offset = varint(data, offset)
        wire_type = key & 7
        if wire_type == 0:
            value, offset = varint(data, offset)
        elif wire_type == 2:
            length, offset = varint(data, offset)
            end = offset + length
            if end > len(data):
                raise ValueError("Truncated protobuf field")
            value = data[offset:end]
            offset = end
        else:
            raise ValueError(f"Unexpected wire type {wire_type} in NIST sensor schema")
        yield key >> 3, value


def sensor_events(data):
    # NIST uses length-delimited SensorReading messages. Use the Android event
    # timestamp (nanoseconds) inside each reading for cross-sensor alignment.
    offset = 0
    while offset < len(data):
        length, offset = varint(data, offset)
        end = offset + length
        if length == 0 or end > len(data):
            raise ValueError("Invalid PerfLoc record length")
        reading = dict(fields(data[offset:end]))
        offset = end
        event = dict(fields(reading[4]))
        yield event[1], event[2], event.get(4)


def convert(archive_path, output):
    channels = {1: ("A", 3), 5: ("B", 1), 6: ("P", 1), 10: ("L", 3)}
    with ZipFile(archive_path) as archive:
        paths = [
            name for name in archive.namelist()
            if re.search(r"(?:^|/)AS[45](?:/|_)", name)
            and re.search(r"_Sensors(?:_New)?\.pbs$", name, re.IGNORECASE)
        ]
        if not paths:
            raise ValueError(f"No AS4 or AS5 sensor readings in {archive_path}")
        for name in sorted(paths):
            rows = []
            counts = Counter()
            for sensor_type, at, data in sensor_events(archive.read(name)):
                counts[sensor_type] += 1
                if sensor_type not in channels:
                    continue
                channel, size = channels[sensor_type]
                packed = dict(fields(data))[1]
                if len(packed) < size * 4 or len(packed) % 4:
                    raise ValueError(f"Incorrect value count for sensor {sensor_type} in {name}")
                # Some NIST recordings pad scalar Android events with extra values.
                values = struct.unpack_from(f"<{size}f", packed)
                rows.append((at, channel, *values, *([0.0] * (3 - size))))
            rows.sort(key=lambda row: row[0])
            first_ns = rows[0][0]
            target = output / f"{Path(name).stem}.csv"
            with target.open("w", newline="", encoding="utf-8") as stream:
                writer = csv.writer(stream)
                writer.writerow(("t", "ch", "x", "y", "z"))
                writer.writerows(((at - first_ns) // 1_000_000, *values) for at, *values in rows)
            print(f"{target.name}: {dict(sorted(counts.items()))}", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("archives", type=Path, nargs="+")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for archive_path in args.archives:
        convert(archive_path, args.output)
