"""Regenerate assistant test vectors using a local PHD2 checkout and g++.

python tools/phd2_ga_reference.py <path-to-phd2>
Pinned upstream: https://github.com/OpenPHDGuiding/phd2/tree/9174a18034f2423a5365bffea421b282a08f280c
No dependence on the Android build or on network access. Only the numerical
functions are compiled. The mock scope and camera supply known capabilities.
"""

import argparse
from hashlib import sha1
from pathlib import Path
import subprocess
import tempfile


def read(src, filename, expected):
    data = (src / filename).read_bytes().replace(b"\r\n", b"\n")
    blob = b"blob %d\0" % len(data) + data
    if sha1(blob).hexdigest() != expected:
        raise ValueError(f"{filename} changed. Review function boundaries before updating fixtures.")
    return data.decode()


HARNESS = r"""
#include <cassert>
#include <cmath>
#include <cstdio>
#include <limits>
#include <vector>
#include "guiding_stats.cpp"

#define wxMin std::min
#define wxMax std::max
#define wxString int
#define Write(...) discard()
struct Log { void discard() {} } Debug;

struct Equipment {
    double scale;
    bool hp;
    bool HasHPEncoders() { return hp; }
    double GetCameraPixelScale() { return scale; }
    int GetBinning() { return 1; }
    int GetFocalLength() { return 500; }
    double GetCameraPixelSize() { return scale * 500 / 206.265; }
} rig, *pCamera = &rig, *pMount = &rig, *pFrame = &rig;

struct MyFrame {
    static double GetPixelScale(double pixel, int focal, int bin) {
        return pixel * 206.265 * bin / focal;
    }
};
struct GuideAlgorithm {
    static double SmartDefaultMinMove(int, double, int);
};
SMART_DEFAULT
struct GuidingAsstWin {
    AxisStats m_decAxisStats;
    DescriptiveStats m_hpfRAStats, m_hpfDecStats;
    bool origMultistarMode;
    void GetMinMoveRecs(double&, double&);
    void run(int seconds, double dt, double scale, double noise, bool multi, bool hp) {
        rig = {scale, hp};
        origMultistarMode = multi;
        HighPassFilter ra(1, dt), dec(1, dt);
        LowPassFilter smooth(std::max(6., 3 * dt), dt);
        DescriptiveStats filtered;
        double maxRateRA = 0;
        for (int i = 0; i * dt <= seconds; ++i) {
            double t = i * dt;
            double x = t / 60, y = -t / 30;
            if (noise > 0) {
                x += 1.8 * sin(t * .023) + noise * sin(1.8 * i);
                y += noise * sin(2.17 * i) * (t < 90 ? 1.7 : 1.);
            }
            m_decAxisStats.AddGuideInfo(t, y, 0);
            m_hpfRAStats.AddValue(ra.AddValue(x));
            m_hpfDecStats.AddValue(dec.AddValue(y));
            double prev = smooth.GetCurrentLPF(), val = smooth.AddValue(x);
            if (i) maxRateRA = std::max(maxRateRA, fabs(val - prev) / dt);
            filtered.AddValue(val);
        }
        double r, d, m_min_exp_rec, m_max_exp_rec;
        GetMinMoveRecs(r, d);
        EXPOSURE
        printf("%d,%g,%g,%g,%d,%d,%.13g,%.13g,%.13g,%.13g,%.13g,%.13g,%g,%g\n",
               seconds, dt, scale, noise, multi, hp, m_hpfRAStats.GetSigma(), m_hpfDecStats.GetSigma(),
               filtered.GetMaximum() - filtered.GetMinimum(), maxRateRA, r, d,
               hp ? ideal_min_exposure : m_min_exp_rec, hp ? ideal_max_exposure : m_max_exp_rec);
    }
};
MIN_MOVES
int main() {
    puts("seconds,dt,scale,noise,multi,hp,raRms,decRms,raRange,raRate,raMin,decMin,expLow,expHigh");
    GuidingAsstWin{}.run(120, 1, 2, 0, false, false);
    for (bool hp : {false, true})
        for (bool multi : {false, true}) {
            GuidingAsstWin{}.run(120, 1, 1.2, .17, multi, hp);
            GuidingAsstWin{}.run(144, 2, 1.5, .08, multi, hp);
            GuidingAsstWin{}.run(218, 2, 1.9, .25, multi, hp);
            GuidingAsstWin{}.run(300, 1, 3.8, .56, multi, hp);
            GuidingAsstWin{}.run(600, 4, .4, .22, multi, hp);
        }
}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phd2", type=Path)
    src = parser.parse_args().phd2 / "src"
    ga = read(src, "guiding_assistant.cpp", "db34d5ed27434990be46219594b24a1aa57c9fa4").splitlines()
    algo = read(src, "guide_algorithm.cpp", "1b21a315717bb580f25a49aee79630b6049f2bfe").splitlines()
    code = HARNESS.replace("MIN_MOVES", "\n".join(ga[1143:1278]))
    code = code.replace("SMART_DEFAULT", "\n".join(algo[63:69]))
    code = code.replace("EXPOSURE", "\n".join(ga[1358:1383]))
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        for file, expected in [("guiding_stats.h", "29412c23176ef6ae3fa97560894b35a79137e036"),
                               ("guiding_stats.cpp", "78f700754f28a95b9c2bd8091ae84556bac9528e")]:
            (folder / file).write_text(read(src, file, expected), encoding="utf-8")
        (folder / "phd.h").touch()
        (folder / "ref.cpp").write_text(code, encoding="utf-8")
        exe = folder / "reference.exe"
        subprocess.run(["g++", "-std=c++17", "ref.cpp", "-o", str(exe)], cwd=folder, check=True)
        rows = subprocess.check_output([str(exe)], cwd=folder, text=True, timeout=10)
    out = Path(__file__).resolve().parents[1] / "app/src/test/resources/phd2-assistant.csv"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(rows, encoding="ascii", newline="\n")
    print(out)


if __name__ == "__main__":
    main()
