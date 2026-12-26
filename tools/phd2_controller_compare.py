"""Compare App guide controllers to local PHD2 v2.6.14 numerical code offline.

Run python tools/phd2_controller_compare.py <phd2-checkout> after compiling
the App (:app:compileDebugKotlin). Requires Python 3.10+, JDK 17 and g++.
Exit nonzero for any difference over 1e-8 px, output veto or sign mismatch.
No mount, pulse-duration conversion, Gradle invocation or network access.
"""
import argparse
import hashlib
import math
import os
from pathlib import Path
import random
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
NAMES = ("Hysteresis", "ResistSwitch", "Lowpass", "Lowpass2", "ZFilter", "ZFilter-1.25x")
# Git blobs in 03374a8385f4f3a26c00858ffddbe94ce43f447f, normalized to LF.
BLOBS = {
    "guide_algorithm_hysteresis.cpp": "de33932577f077593bc970aa799fa46a658386de",
    "guide_algorithm_resistswitch.cpp": "4f4f172fedb30f78c8a24daa2b1efa37b4e01e10",
    "guide_algorithm_lowpass.cpp": "ebf0837805490ff5b4942b0341db76390d1454d6",
    "guide_algorithm_lowpass2.cpp": "3ef27d2c57de183fb5490eef9b2c9446822efcda",
    "guide_algorithm_zfilter.cpp": "32da50aab4ce694cde6891fad23895cfab655eb8",
    "guiding_stats.cpp": "78f700754f28a95b9c2bd8091ae84556bac9528e",
    "guiding_stats.h": "29412c23176ef6ae3fa97560894b35a79137e036",
    "zfilterfactory.cpp": "e37c15dfa61f31e05aa9bead82fbd0e346acc701",
    "zfilterfactory.h": "015c52fe393f205eec62e7e9af2786c8fdd90428",
}

# Replace wx logging, the history container and profile loading only.
CPP = r"""
#include <cassert>
#include <cmath>
#include <iomanip>
#include <iostream>
#include <limits>
#include <string>
#include <vector>
using namespace std;
#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif
struct wxString {
    template<class... Args> static wxString Format(const Args&...) { return {}; }
    void Append(wxString) {}
};
struct { template<class T> void Write(const T&) {} } Debug;
#define THROW_INFO(x) wxString{}
#define ERROR_INFO(x) wxString{}
#define POSSIBLY_UNUSED(x) ((void)x)
struct History : vector<double> {
    void Empty() { clear(); }
    unsigned GetCount() const { return size(); }
    void Add(double x) { push_back(x); }
    void RemoveAt(int i) { erase(begin() + i); }
};
#include "guiding_stats.cpp"
#include "zfilterfactory.cpp"
struct GuideAlgorithmHysteresis {
    double m_lastMove, m_minMove=.2, m_hysteresis=.1, m_aggression=.7;
    void reset(); double result(double);
};
struct GuideAlgorithmResistSwitch {
    static constexpr unsigned HISTORY_SIZE=10;
    History m_history;
    int m_currentSide;
    bool m_fastSwitchEnabled=true;
    double m_minMove=.2, m_aggression=1.;
    void reset(); double result(double);
};
struct GuideAlgorithmLowpass {
    static constexpr unsigned HISTORY_SIZE=10;
    WindowedAxisStats m_axisStats{0};
    int m_timeBase;
    double m_minMove=.2, m_slopeWeight=5.;
    void reset(); double result(double);
};
struct GuideAlgorithmLowpass2 {
    WindowedAxisStats m_axisStats{10};
    int m_timeBase, m_rejects;
    double m_minMove=.2, m_aggressiveness=80.;
    void reset(); double result(double);
};
struct GuideAlgorithmZFilter {
    vector<double> m_xv, m_yv, m_xcoeff, m_ycoeff;
    double m_gain, m_sumCorr, m_minMove=.1, m_expFactor=2.;
    int m_order=4;
    FILTER_DESIGN m_design=BESSEL;
    ZFilterFactory *m_pFactory=nullptr;
    ~GuideAlgorithmZFilter() { delete m_pFactory; }
    bool BuildFilter(); void reset(); double result(double);
};
UPSTREAM
int main() {
    GuideAlgorithmHysteresis h;
    GuideAlgorithmResistSwitch r;
    GuideAlgorithmLowpass l;
    GuideAlgorithmLowpass2 m;
    GuideAlgorithmZFilter z, butter;
    butter.m_expFactor=1.25;
    if (z.BuildFilter() || butter.BuildFilter()) return 2;
    cout << setprecision(17);
    for (string s; cin >> s; ) {
        if (s=="reset") {
            h.reset(); r.reset(); l.reset(); m.reset(); z.reset(); butter.reset();
            continue;
        }
        double x=stod(s);
        cout << h.result(x) << ' ' << r.result(x) << ' ' << l.result(x) << ' '
             << m.result(x) << ' ' << z.result(x) << ' ' << butter.result(x) << '\n';
    }
}
"""


def build_reference(checkout, work):
    methods = []
    for name, expected in BLOBS.items():
        data = (checkout / "src" / name).read_bytes().replace(b"\r\n", b"\n")
        if hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest() != expected:
            raise ValueError(f"Expected PHD2 v2.6.14 src/{name}. Review upstream changes first.")
        if not name.startswith("guide_algorithm_"):
            (work / name).write_bytes(data)
            continue
        # Retain the license and exact reset/result functions, including sign and BuildFilter.
        text = data.decode()
        cls = "GuideAlgorithm" + next(k for k in NAMES if f"guide_algorithm_{k.lower()}.cpp" == name)
        methods.append(text[:text.index('#include "phd.h"')] +
                       text[text.index(f"void {cls}::reset"):text.index(f"bool {cls}::SetMinMove")])
    (work / "phd.h").touch()
    (work / "reference.cpp").write_text(CPP.replace("UPSTREAM", "\n".join(methods)), encoding="utf8")
    exe = work / "reference.exe"
    subprocess.run(["g++", "-std=c++17", "-O2", "-ffp-contract=off", "reference.cpp", "-o", exe],
                   cwd=work, check=True)
    return [exe]


def build_app_probe(classes, stdlib, work):
    if not (classes / "com/beichen/guider/guide/GuideAlgorithm.class").is_file():
        raise ValueError("Compile :app:compileDebugKotlin first or pass --classes <compiled classes>")
    if not stdlib:
        cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
        libs = cache / "caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.0.21"
        stdlib = next(libs.glob("*/kotlin-stdlib-2.0.21.jar"), None)
    if not stdlib or not stdlib.is_file():
        raise ValueError("Pass --stdlib <kotlin-stdlib.jar>")
    cp = os.pathsep.join(map(str, [classes, stdlib, work]))
    subprocess.run(["javac", "-cp", cp, "-d", work, ROOT / "tools/ControllerProbe.java"], check=True)
    return ["java", "-cp", cp, "ControllerProbe"]


def inputs():
    # 200 boundary cases, 800 reversals/drift samples, 9000 noisy periodic samples with spikes.
    rng = random.Random(2614)
    yield "reset"
    yield from [0., .1, -.1, .2, -.2, .199999, -.199999, .200001, -.200001, .6, -.6, .600001,
                -.600001, .8, -.8, .800001, -.800001, 5., -5., 0.] * 10
    yield "reset"
    for i in range(800):
        yield (.3 if i // 18 % 2 else -.3) + .1 * math.sin(.11 * i)
    yield "reset"
    for i in range(9000):
        x = .58 * math.sin(.091 * i) + .12 * math.sin(.49 * i) + rng.gauss(0, .13)
        yield x + (rng.choice([-3., 3.]) if i % 79 == 0 else 0.)


def run(cmd, samples):
    lines = subprocess.check_output(cmd, input=samples, text=True).splitlines()
    rows = [list(map(float, line.split())) for line in lines]
    if len(rows) != 10000 or any(len(r) != len(NAMES) or not all(map(math.isfinite, r)) for r in rows):
        raise ValueError(f"Invalid output from {cmd[0]}")
    return zip(*rows, strict=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phd2", type=Path)
    parser.add_argument("--classes", type=Path, default=ROOT / "app/build/tmp/kotlin-classes/debug")
    parser.add_argument("--stdlib", type=Path)
    args = parser.parse_args()
    samples = "".join(f"{v}\n" for v in inputs())
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        app = run(build_app_probe(args.classes, args.stdlib, work), samples)
        ref = run(build_reference(args.phd2, work), samples)
    failed = False
    print("controller samples max_abs_px worst_index over_1e-8 veto_mismatch opposite_sign")
    for name, a, b in zip(NAMES, app, ref, strict=True):
        diffs = [abs(x - y) for x, y in zip(a, b)]
        over = sum(d > 1e-8 for d in diffs)
        veto = sum((x == 0) != (y == 0) for x, y in zip(a, b))
        opposite = sum(x * y < 0 for x, y in zip(a, b))
        print(name, len(a), max(diffs), diffs.index(max(diffs)), over, veto, opposite)
        if over or veto or opposite:
            failed = True
    return int(failed)


if __name__ == "__main__":
    raise SystemExit(main())
