"""Compare PHD2 v2.6.14 AutoFind and the actual Android debug classes on identical frames.

Offline. Requires g++, NumPy, JDK 17, :app:compileDebugKotlin and a local PHD2 checkout.
No network, camera, or mount access. See docs/STAR_COMPARISON.md.
"""
import argparse
import csv
import hashlib
import math
import os
from pathlib import Path
import subprocess
import tempfile

import numpy as np

from phd2_star_compare import ROOT, STAR_BLOB

PROBE = ROOT / "tools/phd2_probe"
IMAGE_BLOB = "14562bd5f5a8e52094b92857b23044295ab9e1b2"


def verified(path, expected):
    source = path.read_bytes().replace(b"\r\n", b"\n")
    if hashlib.sha1(b"blob %d\0" % len(source) + source).hexdigest() != expected:
        raise ValueError(f"Expected PHD2 v2.6.14 {path.name}. Review the upstream diff first.")
    return source.decode().splitlines()


def build(checkout, work, stdlib):
    star = verified(checkout / "src/star.cpp", STAR_BLOB)
    image = verified(checkout / "src/image_math.cpp", IMAGE_BLOB)
    # Original notices, Median3, WasFound, hfr, Star::Find, FloatImg through AutoFind.
    upstream = image[:33] + image[149:505] + star[:36] + star[47:51] + star[72:478] + star[484:]
    (work / "autofind.inc").write_text("\n".join(upstream), encoding="utf8")
    exe = work / "reference.exe"
    subprocess.run(["g++", "-std=c++17", "-O2", "-I", work, PROBE / "AutoFindReference.cpp", "-o", exe],
                   check=True)
    if not stdlib:
        cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
        libs = cache / "caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.0.21"
        stdlib = next(libs.glob("*/kotlin-stdlib-2.0.21.jar"), None)
    if not stdlib or not stdlib.is_file():
        raise ValueError("Pass --stdlib <kotlin-stdlib.jar>")
    cp = os.pathsep.join(map(str, [ROOT / "app/build/tmp/kotlin-classes/debug", stdlib, work]))
    subprocess.run(["javac", "-cp", cp, "-d", work, PROBE / "AutoFindProbe.java"], check=True)
    return [exe], ["java", "-Xmx512m", "-cp", cp, "AutoFindProbe"]


def cases(stream):
    y, x = np.indices((192, 256))
    a = (122.3, 88.1, .73, 1.8)
    b = (73.1, 120.2, .48, 2.0)
    c = (194.2, 62.3, .33, 1.7)
    scenes = [
        ("isolated", [a, b, c], 15, 0, 9),
        ("single", [a, b, c], 15, 0, 1),
        ("pair", [a, (140.3, 90.1, .6, 1.7), b], 15, 0, 9),
        ("diagonal", [a, (139, 105, .63, 1.8), b], 15, 0, 9),
        ("contrast", [a, (140.3, 90.1, .09, 1.8), b], 15, 0, 9),
        ("psf", [(113.1, 65.2, .80, 1.0), (80.1, 124.2, .60, 1.9), c], 15, 0, 9),
        ("spacing", [a, b, (96, 120.3, .42, 1.7), c], 15, 0, 9),
        ("calibrating", [(37, 87, .81, 1.9), b, c], 18, 28, 9),
        ("calibrated", [(37, 87, .81, 1.9), b, c], 18, 0, 9),
        ("first-pass", [(154, 84, .9, 1.8), b, c], 15, 0, 9),
        ("second-pass", [(154, 84, .9, 1.8)], 15, 0, 9),
        ("clipped", [(145, 92, 1.6, 1.9), b, c], 15, 0, 9),
        ("all-clipped", [(145, 92, 1.6, 1.9)], 15, 0, 9),
        ("blank", [], 15, 0, 9),
    ]
    for name, stars, search, extra, count in scenes:
        for seed in range(4):
            rng = np.random.default_rng(seed)
            field = .04 + rng.normal(0, .002, x.shape)
            for cx, cy, flux, sigma in stars:
                field += flux * np.exp(-((x - cx)**2 + (y - cy)**2) / (2 * sigma**2))
            field[46, 63] = 1  # isolated hot pixel
            for bits in (8, 10, 12, 14, 16):
                raw = np.rint(np.clip(field, 0, 1) * (2**bits - 1)).astype("u1" if bits == 8 else "<u2")
                for factor in (1, 2):
                    stream.write(bytes((bits, factor, search, extra, count)))
                    stream.write(raw.tobytes())
                    yield dict(scene=name, seed=seed, bits=bits, bin=factor, search=search)


def results(cmd, path):
    lines = subprocess.check_output([*cmd, path], text=True).splitlines()
    return [[tuple(map(float, point.split(","))) for point in line.split()] for line in lines]


def same(a, b):
    return len(a) == len(b) and all(math.hypot(p[0] - q[0], p[1] - q[1]) < .1 for p, q in zip(a, b))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phd2", type=Path)
    parser.add_argument("--stdlib", type=Path)
    parser.add_argument("--out", type=Path, default=ROOT / "build/phd-star/autofind.csv")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        reference, app = build(args.phd2, work, args.stdlib)
        path = work / "frames.bin"
        with path.open("wb") as stream:
            rows = list(cases(stream))
        expected = results(reference, path)
        actual = results(app, path)
    for row, p, a in zip(rows, expected, actual, strict=True):
        row.update(primary=same(p[:1], a[:1]), group=same(p, a), phd2=p, app=a)
        # Ground truth is known independently of either detector. A noise seed
        # looking at the star's wing may report a peak outside the clipped core.
        outside = bool(p) and max(abs(p[0][0] - p[0][3]), abs(p[0][1] - p[0][4])) > row["search"]
        row["protected"] = (row["scene"] == "all-clipped" and len(p) == 1 and not a
                            and math.hypot(p[0][0] - 145, p[0][1] - 92) < .1 and (p[0][2] == 1 or outside))
        row["wing"] = (row["scene"] == "second-pass" and outside and not row["group"] and len(a) == len(p) == 1
                       and math.hypot(a[0][0] - 154, a[0][1] - 84) < .1
                       and math.hypot(p[0][0] - 154, p[0][1] - 84) > .1)
        # Require the isolated star and no companions in either double-star field.
        # PHD2 may reintroduce one of the excluded pair through a second noise seed.
        pair = row["scene"] in ("pair", "diagonal")
        row["isolated"] = pair and len(a) == 1 and math.hypot(a[0][0] - 73.1, a[0][1] - 120.2) < .1
        row["pair_removed"] = (row["isolated"] and row["primary"] and len(p) == 2 and
                               any(math.hypot(p[1][0] - x, p[1][1] - y) < 1.0 for x, y in
                                   [(122.3, 88.1), (140.3, 90.1) if row["scene"] == "pair" else (139, 105)]))
        if pair:
            row["verified"] = row["isolated"] and (row["group"] or row["pair_removed"])
        elif row["scene"] == "all-clipped":
            row["verified"] = row["protected"]
        elif row["scene"] == "second-pass":
            row["verified"] = (len(a) == 1 and math.hypot(a[0][0] - 154, a[0][1] - 84) < .1
                               and (row["group"] or row["wing"]))
        else:
            row["verified"] = row["group"] and (bool(a) == (row["scene"] != "blank"))
    args.out.parent.mkdir(exist_ok=True, parents=True)
    with args.out.open("w", encoding="utf8", newline="") as stream:
        writer = csv.DictWriter(stream, rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)
    print(len(rows), "frames,", sum(r["primary"] for r in rows), "matching primaries,",
          sum(r["group"] for r in rows), "matching groups,", sum(r["protected"] for r in rows),
          "clipped locks blocked,", sum(r["wing"] for r in rows), "wing differences,",
          sum(r["pair_removed"] for r in rows), "confused secondaries removed. Report:", args.out)
    unexpected = [r for r in rows if not r["verified"]]
    if unexpected:
        for row in unexpected[:3]:
            print(row)
        raise SystemExit(f"Review {len(unexpected)} unexpected differences")


if __name__ == "__main__":
    main()
