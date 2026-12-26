"""Compare DefectMapBuilder and per-pixel repair against PHD2 v2.6.14.

Run python tools/phd2_defect_compare.py <phd2-checkout> after :app:compileDebugKotlin.
Requires Python 3.10+, NumPy, JDK 17 and g++. All files stay local.

Parity cases use isolated defects with distinct residuals. PHD2's set compares
only residual magnitude, so equal-residual samples have a separate regression.
The App's cluster exclusion, density cap and quantization floor are covered by
its JVM tests. This probe exercises full images, not subframes or UI settings.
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
# Git blobs from 03374a8385f4f3a26c00858ffddbe94ce43f447f, stored as CRLF.
BLOBS = {
    "image_math.h": "982a5ad83c30f71f7a907b6ec0e4b1e00ec4697c",
    "image_math.cpp": "0406e39384d63472a49c23db86dfd5a68be2a2e0",
}

# Stand in for wxWidgets, image storage and debug logging. Statistics, median
# filters, candidate sorting, threshold selection and repair use upstream code.
CPP = r"""
#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <set>
#include <vector>

struct wxPoint {
    int x, y;
    wxPoint(int x, int y) : x(x), y(y) {}
};
struct wxRect {
    int w, h;
    wxRect(int = 0, int = 0, int w = 0, int h = 0) : w(w), h(h) {}
    int GetLeft() const { return 0; }
    int GetTop() const { return 0; }
    int GetWidth() const { return w; }
    int GetHeight() const { return h; }
    bool IsEmpty() const { return !w || !h; }
    bool Contains(wxPoint p) const { return p.x >= 0 && p.y >= 0 && p.x < w && p.y < h; }
};
using DefectMap = std::vector<wxPoint>;
struct usImage {
    wxRect Size, Subframe;
    std::vector<unsigned short> pixels;
    unsigned short* ImageData = nullptr;
    int NPixels, ImgExpDur = 1000, ImgStackCnt = 20;
    void Init(wxRect size) {
        Size = size;
        NPixels = size.w * size.h;
        pixels.resize(NPixels);
        ImageData = pixels.data();
    }
    unsigned short& Pixel(int x, int y) const { return ImageData[y * Size.w + x]; }
};
struct wxString { static wxString Format(const char*, ...) { return {}; } };
struct wxArrayString { void Clear() {} void push_back(wxString) {} };
struct wxDateTime {
    static wxDateTime UNow() { return {}; }
    const char* FormatISOCombined(char) { return ""; }
};
struct { const char* Name = "test"; } camera, *pCamera = &camera;
struct { void AddLine(const char*) {} void Write(wxString) {} } Debug;
UPSTREAM

int main() {
    static_assert(sizeof(int) == 4 && sizeof(unsigned short) == 2);
    std::ifstream input("frames.bin", std::ios::binary);
    std::ofstream output("reference.bin", std::ios::binary);
    int header[6];
    while (input.read((char*)header, sizeof header)) {
        wxRect size(0, 0, header[0], header[1]);
        const int n = size.w * size.h;
        DefectMapDarks darks;
        usImage light;
        darks.masterDark.Init(size);
        light.Init(size);
        if (!input.read((char*)darks.masterDark.ImageData, 2*n) ||
            !input.read((char*)light.ImageData, 2*n)) return 1;
        darks.BuildFilteredDark();
        DefectMapBuilder builder;
        builder.Init(darks);
        builder.SetAggressiveness(header[4], header[3]);
        DefectMap map;
        builder.BuildDefectMap(map, false);
        // BuildDefectMap emits cold pixels first, then hot pixels.
        int counts[] = {builder.GetColdPixelCnt(), builder.GetHotPixelCnt()};
        if (map.size() != counts[0] + counts[1]) return 1;
        output.write((char*)counts, sizeof counts);
        for (auto p : map) {
            int index = p.y * size.w + p.x;
            output.write((char*)&index, sizeof index);
        }
        if (RemoveDefects(light, map) || !output.write((char*)light.ImageData, 2*n)) return 1;
    }
    return !input.eof();
}
"""


def upstream(checkout, name):
    data = (checkout / "src" / name).read_bytes().replace(b"\r\n", b"\n")
    original = data.replace(b"\n", b"\r\n")
    if hashlib.sha1(b"blob %d\0" % len(original) + original).hexdigest() != BLOBS[name]:
        raise ValueError(f"Expected PHD2 v2.6.14 src/{name}. Review upstream changes first.")
    return data.decode()


def build_reference(checkout, work):
    header = upstream(checkout, "image_math.h")
    math = upstream(checkout, "image_math.cpp")
    notices = header[:header.index("#ifndef IMAGE_MATH_INCLUDED")] + math[:math.index('#include "phd.h"')]

    def block(start, end):
        return math[math.index(start):math.index(end)]

    methods = (header[header.index("struct DefectMapBuilderImpl;"):header.index("inline static double norm(")] +
               block("inline static void swap(", "void Median3(unsigned short *dst") +
               block("static unsigned short MedianBorderingPixels(", "bool SquarePixels(") +
               block("inline static unsigned short histo_median(", "static wxString DefectMapMasterPath(") +
               block("struct BadPx\n", "wxString DefectMap::DefectMapFileName("))
    (work / "reference.cpp").write_text(notices + CPP.replace("UPSTREAM", methods), encoding="utf8")
    exe = work / "reference.exe"
    subprocess.run(["g++", "-std=c++17", "-O2", "reference.cpp", "-o", exe], cwd=work, check=True)
    return exe


def write_frames(path):
    rng = np.random.default_rng(2614)
    with path.open("wb") as out:
        for bits in (0, 8, 10, 12, 14, 16):
            # All files use host byte order. 0 denotes Y8, other inputs are left aligned.
            scale = 1 << (max(bits, 8) - 8)
            shift = 16 - bits if bits else 0

            def emit(dark, light, hot, cold, paired):
                h, w = dark.shape
                out.write(struct.pack("=6i", w, h, bits, hot, cold, paired))
                for plane in (dark, light):
                    out.write((plane.astype(np.uint16) << shift).tobytes())

            for width, height in ((96, 88), (97, 89)):
                y, x = np.indices((height, width))
                cx, cy = width // 2, height // 2
                noise = rng.integers(-2 * scale, 2 * scale + 1, size=x.shape)
                dark = 120 * scale + (9*x + 8*y) * scale // 96 + noise
                # Four corners, four edges, central positions and threshold probes.
                locations = [(0, 0), (-1, -1), (0, -1), (-1, 0), (0, cy), (-1, cy),
                             (cx, 0), (cx, -1), (cx, cy), (cx+4, cy), (25, 25), (25, 55)]
                for (px, py), delta in zip(locations, [119, -115, 106, -104, 91, -90,
                                                        78, -77, 65, -62, 25, -25], strict=True):
                    dark[py, px] = (128 + delta) * scale
                for offset in (-3, -1, 0, 2, 4):
                    r2 = (x - cx - offset)**2 + (y - cy - 0.2)**2
                    star = np.rint(177 * scale * np.exp(-r2 / 4.0)).astype(int)
                    light = 40 * scale + star + rng.integers(-3*scale, 3*scale + 1, size=x.shape)
                    for px, py in locations:
                        light[py, px] = 0 if dark[py, px] < 128*scale else 256*scale - 1
                    for hot, cold in ((10, 10), (0, 20), (20, 0)):
                        emit(dark, light, hot, cold, 0)

            # Two equally hot and two equally cold pixels on a flat background.
            # PHD2's std::set<BadPx> collapses ties. The App must repair all four.
            dark = np.full((64, 64), 128 * scale)
            dark[10, [10, 20]] = 255 * scale
            dark[20, [10, 20]] = 0
            emit(dark, dark, 10, 10, 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phd2", type=Path)
    parser.add_argument("--classes", type=Path, default=ROOT / "app/build/tmp/kotlin-classes/debug")
    parser.add_argument("--stdlib", type=Path)
    args = parser.parse_args()
    if not (args.classes / "com/beichen/guider/guide/DefectMapBuilder.class").is_file():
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
        subprocess.run(["javac", "-cp", cp, "-d", work, ROOT / "tools/DefectMapProbe.java"], check=True)
        write_frames(work / "frames.bin")
        subprocess.run([exe], cwd=work, check=True)
        subprocess.run(["java", "-cp", cp, "DefectMapProbe", work], check=True)


if __name__ == "__main__":
    main()
