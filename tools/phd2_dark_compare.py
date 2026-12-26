"""Compare App master-dark subtraction against PHD2 v2.6.14, pixel by pixel.

Run python tools/phd2_dark_compare.py <phd2-checkout> after :app:compileDebugKotlin.
Requires Python 3.10+, NumPy, JDK 17 and g++. No devices or network access.
Tests full-frame Y8 and left-aligned RAW8/10/12/14/16, not subframes or defect maps.
"""
import argparse
import hashlib
import os
from pathlib import Path
import struct
import subprocess
import tempfile

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
# Both Git blobs in 03374a8385f4f3a26c00858ffddbe94ce43f447f use CRLF.
BLOBS = {
    "usImage.cpp": "79ccb2462eb27f256f9ec43cd59a979f30c09b38",
    "image_math.cpp": "0406e39384d63472a49c23db86dfd5a68be2a2e0",
}

# Replace wx image storage only. Both medians and the subtraction use the original C++.
CPP = r"""
#include <algorithm>
#include <cstring>
#include <fstream>
#include <vector>
struct Rect {
    int w, h;
    bool operator!=(const Rect& r) const { return w != r.w || h != r.h; }
    int GetWidth() const { return w; }
    int GetHeight() const { return h; }
    int GetLeft() const { return 0; }
    int GetTop() const { return 0; }
    bool IsEmpty() const { return !w || !h; }
};
struct usImage {
    unsigned short* ImageData;
    Rect Size, Subframe;
    unsigned short MedianADU, Pedestal = 0;
    unsigned short& Pixel(int x, int y) const { return ImageData[x + y * Size.w]; }
};
UPSTREAM
int main() {
    static_assert(sizeof(int) == 4 && sizeof(unsigned short) == 2);
    std::ifstream input("frames.bin", std::ios::binary);
    std::ofstream output("reference.bin", std::ios::binary);
    int header[3];
    while (input.read((char*)header, sizeof header)) {
        Rect size{header[0], header[1]};
        int n = size.w * size.h;
        std::vector<unsigned short> light(n), dark(n);
        if (!input.read((char*)light.data(), 2*n) || !input.read((char*)dark.data(), 2*n)) return 1;
        HistogramBuilder a, b;
        a.scan(light.data(), n);
        b.scan(dark.data(), n);
        usImage f{light.data(), size, {}, a.median()}, d{dark.data(), size, {}, b.median()};
        if (Subtract(f, d) || !output.write((char*)light.data(), 2*n)) return 1;
    }
    return !input.eof();
}
"""


def build_reference(checkout, work):
    sources = {}
    for name, expected in BLOBS.items():
        data = (checkout / "src" / name).read_bytes().replace(b"\r\n", b"\n")
        original = data.replace(b"\n", b"\r\n")
        if hashlib.sha1(b"blob %d\0" % len(original) + original).hexdigest() != expected:
            raise ValueError(f"Expected PHD2 v2.6.14 src/{name}. Review upstream changes first.")
        sources[name] = data.decode()
    notices = "".join(src[:src.index('#include "phd.h"')] for src in sources.values())
    image, math = sources["usImage.cpp"], sources["image_math.cpp"]
    methods = (image[image.index("class HistogramBuilder"):image.index("bool usImage::Init")] +
               math[math.index("bool Subtract(usImage&"):math.index("inline static unsigned short histo_median")])
    (work / "reference.cpp").write_text(notices + CPP.replace("UPSTREAM", methods), encoding="utf8")
    exe = work / "reference.exe"
    subprocess.run(["g++", "-std=c++17", "-O2", "reference.cpp", "-o", exe], cwd=work, check=True)
    return exe


def write_frames(path):
    # Native-endian header and two unsigned 16-bit planes, all consumed on this same host.
    rng = np.random.default_rng(2614)
    with path.open("wb") as out:
        for bits in (0, 8, 10, 12, 14, 16):
            cap = 1 << (bits or 8)
            for width in (256, 257):  # Even and odd pixel counts.
                for bias in (-1, 0, 1):  # Darker light frame, same distribution, brighter light frame.
                    out.write(struct.pack("=iii", width, 257, bits))
                    for level, ends in ((bias, (0, cap - 1)), (-bias, (cap - 1, 0))):
                        plane = rng.integers(0, cap if level >= 0 else cap // 2, width * 257)
                        plane[:2] = ends
                        out.write((plane << (16 - bits if bits else 0)).astype(np.uint16).tobytes())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phd2", type=Path)
    parser.add_argument("--classes", type=Path, default=ROOT / "app/build/tmp/kotlin-classes/debug")
    parser.add_argument("--stdlib", type=Path)
    args = parser.parse_args()
    if not (args.classes / "com/beichen/guider/guide/DarkFrameManager.class").is_file():
        parser.error("Compile :app:compileDebugKotlin first or pass --classes <compiled classes>")
    if not args.stdlib:
        cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
        libs = cache / "caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.0.21"
        args.stdlib = next(libs.glob("*/kotlin-stdlib-2.0.21.jar"), None)
    if not args.stdlib or not args.stdlib.is_file():
        parser.error("Pass --stdlib <kotlin-stdlib.jar>")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        exe = build_reference(args.phd2, work)
        cp = os.pathsep.join(map(str, [args.classes, args.stdlib, work]))
        subprocess.run(["javac", "-cp", cp, "-d", work, ROOT / "tools/DarkFrameProbe.java"], check=True)
        write_frames(work / "frames.bin")
        subprocess.run([exe], cwd=work, check=True)
        subprocess.run(["java", "-cp", cp, "DarkFrameProbe", work], check=True)


if __name__ == "__main__":
    main()
