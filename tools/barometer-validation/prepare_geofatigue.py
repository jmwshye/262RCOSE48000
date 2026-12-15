"""Extract the recorded time, linear acceleration and pressure for local replay."""

import argparse
import csv
import gzip
import hashlib
from pathlib import Path


def prepare(path, output_dir):
    with path.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    print(f"{path.name}: SHA-256 {digest}")

    with path.open(encoding="utf-8-sig", newline="") as source:
        reader = csv.reader(source)
        header = next(reader)
        columns = [header.index(name) for name in ("time", "ax", "ay", "az")]
        if "P(Pa)" in header:
            columns.append(header.index("P(Pa)"))
        output = output_dir / f"{path.stem}.tab.gz"
        with gzip.open(output, "wt", encoding="utf-8", newline="", compresslevel=2) as target:
            writer = csv.writer(target, lineterminator="\n")
            writer.writerow([header[index] for index in columns])
            writer.writerows([row[index] for index in columns] for row in reader)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("inputs", type=Path, nargs="+")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for original in args.inputs:
        prepare(original, args.output)
