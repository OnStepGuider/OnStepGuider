"""Measure PHD2 v2.6.14 and OnStepGuider on identical, stationary mono stars.

Requires g++, NumPy, JDK 17 and :app:compileDebugKotlin. Pass a local PHD2
checkout. Numerical code is extracted only after checking the upstream blob.
No cameras, motors or network operations. See docs/STAR_COMPARISON.md.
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

ROOT = Path(__file__).resolve().parents[1]
# star.cpp in 03374a8385f4f3a26c00858ffddbe94ce43f447f, normalized to LF
STAR_BLOB = "be357c17d046c76f8ee7808d280c962ca7dc095b"
W = 96
PHASES = (0.05, 0.25, 0.45, 0.65, 0.85)
LEVELS = (.85, .975, .981, 1.05, 1.2, 1.6, 2.4)
APP = "ax ay mass snr hfd sat ax100 ay100 mass100 gate accepted_at ra_px".split()
PHD = "px py pmass psnr phfd psat pflat pnear".split()

# Stub only the image, GUI and logging around the actual Star::Find function.
CPP = r"""
#include <algorithm>
#include <cmath>
#include <fstream>
#include <iostream>
#include <iomanip>
#include <string>
#include <vector>
using namespace std;
#define wxMax std::max
#define wxMin std::min
#define ERROR_INFO(x) string(x)
#define POSSIBLY_UNUSED(x) ((void)x)
#define Write(...) ignore()
struct { void ignore() {} } Debug;
using wxString = string;
struct wxPoint { int x,y; wxPoint() = default; wxPoint(int a,int b):x(a),y(b){} };
struct usImage {
    unsigned short ImageData[96*96], Pedestal=0;
    int BitsPerPixel;
    struct { int GetWidth()const{return 96;} int GetHeight()const{return 96;} } Size;
    struct { bool IsEmpty()const{return true;}
        int GetLeft()const{return 0;} int GetRight()const{return 95;}
        int GetTop()const{return 0;} int GetBottom()const{return 95;} } Subframe;
};
enum StarFindLogType { QUIET, FIND_LOGGING_VERBOSE };
struct Star {
    enum FindResult {STAR_OK,STAR_ERROR,STAR_LOWMASS,STAR_LOWSNR,STAR_LOWHFD,STAR_HIHFD,STAR_SATURATED};
    enum FindMode { FIND_CENTROID,FIND_PEAK };
    unsigned short PeakVal;
    double Mass=0, SNR=0, HFD=0, X=0, Y=0;
    FindResult m_lastFindResult;
    void SetXY(double x, double y){X=x; Y=y;}
    bool IsValid()const{return isfinite(X)&&isfinite(Y);}
    static bool WasFound(FindResult);
    bool Find(const usImage*,int,int,int,FindMode,double,double,unsigned short,StarFindLogType);
};
UPSTREAM
int main(int argc,char** argv) {
    ifstream in(argv[1],ios::binary);
    cout << setprecision(17);
    for(int bits; (bits=in.get())!=EOF; ) {
        in.get();
        usImage frame;
        frame.BitsPerPixel = bits==8 ? 8 : 16;
        int shift=bits==8 ? 0 : 16-bits;
        for(auto& p:frame.ImageData) {
            int raw=in.get();
            if(bits>8) raw+=256*in.get();
            if(!in) return 2;
            p=raw<<shift;
        }
        Star s,t,u;
        bool ok=s.Find(&frame,15,48,48,Star::FIND_CENTROID,1.5,10,((1<<bits)-1)<<shift,QUIET);
        bool ok2=t.Find(&frame,15,48,48,Star::FIND_CENTROID,1.5,10,0,QUIET);
        bool ok3=u.Find(&frame,15,48,48,Star::FIND_CENTROID,1.5,10,bits==8?250:64000,QUIET);
        auto same=[&](const Star& v) {return s.X==v.X && s.Y==v.Y && s.Mass==v.Mass;};
        if(ok!=ok2 || ok!=ok3 || !same(t) || !same(u)) return 3;
        if(!ok) cout<<"NaN,NaN,NaN,NaN,NaN,NaN,NaN,NaN\n";
        else cout<<s.X<<","<<s.Y<<","<<s.Mass<<","<<s.SNR<<","<<s.HFD<<","
            <<(s.m_lastFindResult==Star::STAR_SATURATED)<<","<<(t.m_lastFindResult==Star::STAR_SATURATED)<<","
            <<(u.m_lastFindResult==Star::STAR_SATURATED)<<"\n";
    }
}
"""


def build_reference(checkout, work):
    source = (checkout / "src/star.cpp").read_bytes().replace(b"\r\n", b"\n")
    blob = b"blob %d\0" % len(source) + source
    if hashlib.sha1(blob).hexdigest() != STAR_BLOB:
        raise ValueError("Expected PHD2 v2.6.14 src/star.cpp. Review changed functions before updating.")
    lines = source.decode().splitlines()
    # Preserve the copyright notice, WasFound(FindResult), R2M, hfr and the first Find overload.
    upstream = "\n".join(lines[47:51] + lines[72:478])
    code = "\n".join(lines[:36]) + CPP.replace("UPSTREAM", upstream)
    (work / "reference.cpp").write_text(code, encoding="utf8")
    exe = work / "reference.exe"
    subprocess.run(["g++", "-std=c++17", "-O2", "reference.cpp", "-o", exe], cwd=work, check=True)
    return exe


def build_app_probe(stdlib, work):
    if not stdlib:
        cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
        libs = cache / "caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib"
        stdlib = next((libs / "2.0.21").glob("*/kotlin-stdlib-2.0.21.jar"), None)
    if not stdlib or not stdlib.is_file():
        raise ValueError("Pass --stdlib <kotlin-stdlib.jar>")
    cp = os.pathsep.join(map(str, [ROOT / "app/build/tmp/kotlin-classes/debug", stdlib, work]))
    subprocess.run(["javac", "-cp", cp, "-d", work, ROOT / "tools/StarProbe.java"], check=True)
    return ["java", "-Xmx512m", "-cp", cp, "StarProbe"]


def make_cases(stream, sweep):
    yy, xx = np.indices((W, W))

    def emit(bits, profile, sigma, x, y, level, pixels, first):
        top = 2**bits - 1
        raw = np.clip(np.floor(pixels + .5), 0, top).astype("u1" if bits == 8 else "<u2")
        stream.write(bytes([bits, first]))
        stream.write(raw.tobytes())
        return dict(bits=bits, profile=profile, sigma=sigma, x=x, y=y, level=level,
                    peak=int(raw.max()), full=int((raw == top).sum()), first=int(first))

    # A one-ADU transition, isolated from read noise and Bayer/dark processing.
    for a in (range(231, 247) if sweep else (240, 241)):
        r2 = (xx - 48.25)**2 + (yy - 48)**2
        image = 10 + a * np.exp(-r2 / (2 * 3.25**2))
        yield emit(8, "boundary", 3.25, 48.25, 48., a, image, a == (231 if sweep else 240))
    if sweep:
        return

    rng = np.random.default_rng(26014)
    for sigma in (1.2, 1.8, 2.5, 3.25):
        for dx in PHASES:
            for dy in PHASES:
                x, y = 48 + dx, 48 + dy
                star = np.exp(-((xx - x)**2 + (yy - y)**2) / (2 * sigma**2))
                companion = np.exp(-((xx - x - 4.5)**2 + (yy - y + 1.2)**2) / (2 * 1.4**2))
                noise = rng.normal(0, .004, (W, W))
                for profile in ("isolated", "noise", "blend"):
                    shape = star + .12 * companion if profile == "blend" else star
                    sky = .04 if profile == "isolated" else .04 + noise
                    for bits in (8, 10, 12, 14, 16):
                        for i, level in enumerate(LEVELS):
                            signal = sky + (level - .04) * shape / shape.max()
                            yield emit(bits, profile, sigma, x, y, level, signal * (2**bits - 1), i == 0)


def parse(cmd, fields):
    rows = subprocess.check_output(list(cmd), text=True).splitlines()
    for line in rows:
        yield {key: value if key == "gate" else float(value)
               for key, value in zip(fields, line.split(","), strict=True)}


def compare(work, args):
    ref = build_reference(args.phd2, work)
    app = build_app_probe(args.stdlib, work)
    data = work / "stars.bin"
    with data.open("wb") as stream:
        cases = list(make_cases(stream, args.sweep))
    rows = []
    for row, a, p in zip(cases, parse([*app, data], APP), parse([ref, data], PHD), strict=True):
        row.update(a)
        row.update(p)
        if row["first"]:
            base = row
        for prefix in ("a", "p"):
            x, y = prefix + "x", prefix + "y"
            row[prefix + "_err"] = math.hypot(row[x] - row["x"], row[y] - row["y"])
            row[prefix + "_step"] = math.hypot(row[x] - base[x], row[y] - base[y])
        row["threshold_shift"] = math.hypot(row["ax"] - row["ax100"], row["ay"] - row["ay100"])
        row["base_sat"] = base["sat"]
        rows.append(row)
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phd2", type=Path)
    parser.add_argument("--stdlib", type=Path)
    parser.add_argument("--sweep", action="store_true", help="Only scan the RAW8 boundary, peaks 240 to 255")
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    if not args.out:
        args.out = ROOT / "build/phd-star" / ("sweep.csv" if args.sweep else "comparison.csv")
    with tempfile.TemporaryDirectory() as tmp:
        rows = compare(Path(tmp), args)
    args.out.parent.mkdir(exist_ok=True, parents=True)
    with args.out.open("w", encoding="utf8", newline="") as stream:
        writer = csv.DictWriter(stream, rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)
    if args.sweep:
        print("peak app_x control_x phd_x")
        for r in rows:
            print(r["peak"], r["ax"], r["ax100"], r["px"])
        print(len(rows), "frames written to", args.out)
        return
    print("Boundary:", rows[1])
    print("profile level pairs missed_app missed_phd p95_step_app p95_step_phd mass_rejected clipped")
    for profile in ("isolated", "noise", "blend"):
        for level in LEVELS[1:]:
            chunk = [r for r in rows if r["profile"] == profile and r["level"] == level]
            pairs = [r for r in chunk if math.isfinite(r["a_step"] + r["p_step"])]
            print(profile, level, len(pairs), *[sum(not math.isfinite(r[k]) for r in chunk)
                  for k in ("a_step", "p_step")],
                  *[round(float(np.percentile([r[k] for r in pairs], 95)), 5) if pairs else "-"
                    for k in ("a_step", "p_step")],
                  *[sum(r["gate"] == gate for r in chunk) for gate in ("mass", "clipped")])
    print(len(rows), "frames written to", args.out)


if __name__ == "__main__":
    main()
