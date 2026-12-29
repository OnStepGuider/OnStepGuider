"""Run the opt-in serial/TCP integration suite on an isolated Android emulator."""
import argparse
import contextlib
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[2]
LAB = ROOT / "build/mount-lab"
PORT = "tcp:19762"
sys.path.insert(0, str(ROOT / "tools/ci"))
from checks import instrumentation


def run(*args, **kwargs):
    return subprocess.run(args, cwd=ROOT, check=True, **kwargs)


@contextlib.contextmanager
def bridge(python, adb, out):
    stop = LAB / "bridge.stop"
    log = out / "wire.log"
    with log.open("wb") as stream:
        server = subprocess.Popen([*python, "tools/mount_lab/bridge.py"], cwd=ROOT,
                                  stdout=stream, stderr=subprocess.STDOUT)
        try:
            for _ in range(150):
                if server.poll() is not None:
                    raise RuntimeError(f"Bridge failed to start, see {log}")
                if b"Ready on " in log.read_bytes():
                    try:
                        with socket.create_connection(("127.0.0.1", 19762), timeout=1):
                            break
                    except OSError:
                        pass
                time.sleep(.1)
            else:
                raise RuntimeError("Check WSL localhost forwarding")
            run(*adb, "reverse", "--no-rebind", PORT, PORT)
            try:
                yield
            finally:
                run(*adb, "reverse", "--remove", PORT)
        finally:
            if server.poll() is None:
                stop.touch()
                server.wait(timeout=30)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="dedicated emulator-NNNN")
    parser.add_argument("--wsl", default="Ubuntu-22.04", help="Windows only")
    parser.add_argument("--probes", action=argparse.BooleanOptionalAction, default=True,
                        help="run the four compatibility regressions (default: enabled)")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only emulator-NNNN is supported")
    windows = os.name == "nt"
    adb_path = shutil.which("adb") or str(Path(os.environ["ANDROID_HOME"]) /
                                           "platform-tools" / ("adb.exe" if windows else "adb"))
    adb = [adb_path, "-s", args.serial]
    hardware = run(*adb, "shell", "getprop", "ro.hardware", capture_output=True).stdout.strip()
    if hardware not in (b"ranchu", b"goldfish"):
        parser.error("Only an isolated Android emulator is supported")
    python = (["wsl.exe", "-d", args.wsl, "--"] if windows else []) + ["python3", "-B"]
    run(*python, "tools/mount_lab/prepare.py")
    run(str(ROOT / ("gradlew.bat" if windows else "gradlew")), "--init-script",
        "tools/mount_lab/external.init.gradle", ":app:assembleDebug", ":app:assembleDebugAndroidTest")
    for package in ("debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"):
        run(*adb, "install", "-r", "-t", str(ROOT / "app/build/outputs/apk" / package))

    out = LAB / time.strftime("%Y%m%d-%H%M%S")
    out.mkdir()
    print("Logs:", out, flush=True)
    results = {}
    suites = ["ExternalMountTest"]
    if args.probes:
        suites.append("MountCompatibilityProbe")
    with bridge(python, adb, out):
        for suite in suites:
            print(suite, flush=True)
            log = out / (suite + ".log")
            with log.open("wb") as stream:
                run(*adb, "shell", "am", "instrument", "-w", "-r", "-e", "class",
                    "com.beichen.guider.onstep." + suite,
                    "com.beichen.guider.test/androidx.test.runner.AndroidJUnitRunner",
                    stdout=stream, stderr=subprocess.STDOUT, timeout=240)
            data = log.read_text("utf-8", errors="replace")
            prefix = "INSTRUMENTATION_STATUS: mountLab="
            with (out / "samples.log").open("a", encoding="utf-8") as stream:
                for line in data.splitlines():
                    if line.startswith(prefix):
                        print(line.removeprefix(prefix), file=stream)
            results[suite] = instrumentation(data)
            print(results[suite], flush=True)
            (out / "results.json").write_text(json.dumps(results, indent=2), "utf-8")
    return int(any(row["failed"] or row["skipped"] for row in results.values()))


if __name__ == "__main__":
    sys.exit(main())
