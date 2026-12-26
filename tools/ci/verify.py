"""One entry point for Windows, Linux and GitHub Actions. Produces no public release."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
import zipfile

from checks import check_native, instrumentation, junit, stationary_passed
from gui import GUI_PACKAGE, FLOWS, run_gui
from report import write_report

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "app/build"
PACKAGE = "com.beichen.guider"
JVM_SUITES = {
    "App JVM": "com.beichen.guider.guide.GuideSensorMatrixTest",
    "Simulator JVM": "com.beichen.guider.sim.ObservatoryMatrixTest",
}


def output(*args, timeout=60):
    return subprocess.check_output(args, cwd=ROOT, encoding="utf-8", errors="replace",
                                   timeout=timeout).strip()


def source_info():
    tracked = output("git", "status", "--porcelain", "--untracked-files=no")
    new = output("git", "ls-files", "--others", "--exclude-standard", "--", "app", "simulator",
                 "tools", "gradle", ".github", "*.gradle.kts", "verify.ps1")
    return {"commit": output("git", "rev-parse", "HEAD"),
            "dirty": bool(tracked or new), "untracked_inputs": len(new.splitlines())}


def gradle_command(args):
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    command = [str(wrapper), "--continue", "--console=plain", "-PciLintBaseline"]
    if not args.reuse_jvm:
        command += [f":app:test{args.variant}UnitTest", "--rerun", ":simulator:test", "--rerun"]
    if args.mode != "jvm":
        command += [":app:lintDebug", ":app:assembleDebug", ":app:assembleDebugAndroidTest"]
    if os.getenv("GITHUB_ACTIONS"):
        # On master the two verification steps share the same Gradle daemon.
        command += ["--max-workers=2"]
    return command


def gradle(out, args):
    command = gradle_command(args)
    with (out / "gradle.log").open("w", encoding="utf-8") as log:
        print(" ".join(command), flush=True)
        with subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                log.write(line)
                print(line, end="", flush=True)
        return process.returncode


def reuse_jvm(path, initial):
    previous = json.loads(path.read_text(encoding="utf-8"))
    if (not isinstance(previous, dict) or initial["dirty"] or previous.get("dirty") is not False
            or previous.get("commit") != initial["commit"] or previous.get("ok") is not True
            or previous.get("variant") != "Debug" or previous.get("reused_jvm")):
        raise ValueError("只能复用同一干净提交上实际通过的 Debug 单测报告")
    suites = {name: previous["tests"][name] for name in JVM_SUITES}
    for suite in suites.values():
        if (type(suite["passed"]) is not int or suite["passed"] < 1 or suite["failed"] != []
                or not isinstance(suite["skipped"], list)):
            raise ValueError("不能复用缺失或失败的单测结果")
        matrix = suite.get("matrix", {})
        if (not isinstance(matrix, dict) or type(matrix.get("passed")) is not int
                or not 0 < matrix["passed"] <= suite["passed"]
                or matrix.get("failed") != [] or matrix.get("skipped") != []):
            raise ValueError("不能复用未完整通过模拟场景的单测报告")
    if not stationary_passed(suites["App JVM"]):
        raise ValueError("不能复用未完整通过固定星回归的单测报告")
    return suites


def sdk_dir():
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    properties = ROOT / "local.properties"
    if not sdk and properties.is_file():
        for line in properties.read_text(encoding="utf-8").splitlines():
            if line.startswith("sdk.dir="):
                sdk = line.partition("=")[2].strip().replace(r"\:", ":").replace("\\\\", "\\")
    if not sdk:
        raise ValueError("请设置 ANDROID_HOME")
    return Path(sdk)


def inspect_apk(out):
    apk_dir = APP / "outputs/apk/debug"
    metadata = json.loads((apk_dir / "output-metadata.json").read_text(encoding="utf-8"))
    element, = metadata["elements"]
    apk = apk_dir / element["outputFile"]
    libs = check_native(apk)
    # Use the SDK's own verifier, including when the local SDK only has a newer build-tools.
    tools = sdk_dir() / "build-tools"
    versions = sorted((p for p in tools.iterdir() if re.fullmatch(r"\d+\.\d+\.\d+", p.name)),
                      key=lambda p: tuple(map(int, p.name.split("."))), reverse=True)
    build_tools = next((p for p in versions if (p / "lib/apksigner.jar").is_file()), None)
    if not build_tools:
        raise ValueError("缺少 Android SDK build-tools 或 apksigner.jar")
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.getenv("JAVA_HOME") else "java"
    info = output(java, "-jar", build_tools / "lib/apksigner.jar", "verify", "--print-certs", apk)
    (out / "signature.txt").write_text(info, encoding="utf-8")
    badging = output(build_tools / ("aapt.exe" if os.name == "nt" else "aapt"), "dump", "badging", apk)
    package = dict(re.findall(r"(\w+)='([^']*)'", badging.splitlines()[0]))
    if (package["name"] != PACKAGE or package["versionName"] != element["versionName"]
            or package["versionCode"] != str(element["versionCode"])):
        raise ValueError("APK 包名或版本与构建记录不符")
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    (out / "apk.sha256").write_text(f"{digest}  {apk.name}\n", encoding="utf-8")
    return {"version": element["versionName"], "code": element["versionCode"], "sha256": digest,
            "arm64": libs, "file": apk.relative_to(ROOT).as_posix(), "build_tools": build_tools.name}


def check_home(adb, out):
    # A successful am start alone can be followed by a crash before the first layout.
    component = PACKAGE + "/.ui.MainActivity"
    log = out / "launch.log"

    def query(*args):
        try:
            return output(*adb, "shell", *args)
        except (OSError, subprocess.SubprocessError) as exc:
            # A dead emulator and a failed activity query need different fixes.
            try:
                state = output(*adb, "get-state", timeout=5)
            except (OSError, subprocess.SubprocessError):
                state = "unreachable"
            reason = "模拟器仍在线" if state == "device" else "ADB 无法连接模拟器"
            with log.open("a", encoding="utf-8") as stream:
                stream.write(f"\n{exc}\nadb get-state: {state}\n")
            raise ValueError(f"首页检查 {args[0]} 失败，{reason}，详见 launch.log") from exc

    launch = query("am", "start", "-W", "-S", "-n", component)
    log.write_text(launch, encoding="utf-8")
    if "Status: ok" not in launch:
        raise ValueError("首页启动失败，详见 launch.log")
    ready = False
    for _ in range(10):
        state = query("dumpsys", "activity", component)
        visible = all(key in state for key in ("mResumed=true", ":id/pageStage", ":id/previewBox"))
        if visible and ready:
            return
        ready = visible
        time.sleep(1)
    raise ValueError("首页未能保持前台状态或未加载导星预览控件")


def device_tests(out, report, serial, *, mode="device", scenario=None):
    apk = report["apk"]
    adb = [str(sdk_dir() / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))]
    if not serial:
        candidates = re.findall(r"(?m)^(emulator-\d+)\s+device\b", output(*adb, "devices"))
        if len(candidates) != 1:
            raise ValueError("请启动一个测试用 Android 模拟器，或使用 --serial 指定")
        serial = candidates[0]
    adb += ["-s", serial]
    if not re.fullmatch("emulator-[0-9]+", serial) or output(*adb, "shell", "getprop", "ro.kernel.qemu") != "1":
        raise ValueError("设备测试只安装到 Android 模拟器")
    for package in (ROOT / apk["file"], APP / "outputs/apk/androidTest/debug/app-debug-androidTest.apk"):
        print(output(*adb, "install", "-r", "-t", package, timeout=180))
    installed = output(*adb, "shell", "pm", "path", PACKAGE).removeprefix("package:")
    if output(*adb, "shell", "sha256sum", installed).split()[0] != apk["sha256"]:
        raise ValueError("模拟器安装包与本次构建的文件不一致")
    if mode == "gui":
        run_gui(adb, PACKAGE, out, report, scenario)
        return
    print("Running AndroidJUnitRunner…", flush=True)
    log = out / "android.log"
    with log.open("wb") as stream:
        subprocess.run([*adb, "shell", "am", "instrument", "-w", "-r", "-e", "notPackage", GUI_PACKAGE,
                        PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"],
                       check=True, timeout=600, stdout=stream, stderr=subprocess.STDOUT)
    report["tests"]["Android"] = instrumentation(log.read_text(encoding="utf-8", errors="replace"))
    if mode == "full":
        check_home(adb, out)
        report["home"] = True
        run_gui(adb, PACKAGE, out, report)


def verify(args, out, report):
    initial = source_info()
    report.update(initial)
    report["variant"] = args.variant
    if report["dirty"]:
        if args.clean:
            raise ValueError("检测到未提交的改动或未跟踪的构建输入")
        print("工作区有改动，报告中的提交号只代表基准版本。", flush=True)

    if args.reuse_jvm:
        report["tests"].update(reuse_jvm(args.reuse_jvm, initial))
        report["reused_jvm"] = args.reuse_jvm.parent.name
    started_ns = time.time_ns()
    result = gradle(out, args)
    errors = report["errors"]
    if result:
        errors.append(f"Gradle 退出码 {result}，详见 gradle.log")
    if not args.reuse_jvm:
        directories = (APP / f"test-results/test{args.variant}UnitTest", ROOT / "simulator/build/test-results/test")
        for name, directory in zip(JVM_SUITES, directories):
            try:
                report["tests"][name] = junit(directory, started_ns, JVM_SUITES[name],
                                              stationary=name == "App JVM")
            except (ValueError, ET.ParseError) as exc:
                errors.append(f"{name} · {exc}")
    if args.mode != "jvm":
        verify_debug(args, out, report, started_ns, result)
    for suite, tests in report["tests"].items():
        if tests["failed"] or not tests["passed"]:
            errors.append(f"{suite} 有失败项或没有通过的测试")
        if suite in JVM_SUITES:
            matrix = tests.get("matrix", {})
            if not matrix.get("passed") or matrix.get("skipped"):
                errors.append(f"{suite} 模拟场景缺失或有跳过项")
        if suite == "App JVM" and not stationary_passed(tests):
            errors.append("固定星回归未全部通过，请检查缺失、重复、失败或跳过的用例")
    if (args.clean or args.reuse_jvm) and source_info() != initial:
        errors.append("验证期间工作区或提交发生变化")


def verify_debug(args, out, report, started_ns, result):
    errors = report["errors"]
    lint = APP / "reports/lint-results-debug.xml"
    if lint.is_file() and (not result or lint.stat().st_mtime_ns >= started_ns):
        issues = ET.parse(lint).getroot()
        report["lint"] = {
            "errors": sum(i.get("severity") in ("Error", "Fatal") for i in issues),
            "warnings": sum(i.get("severity") == "Warning" for i in issues),
            "baseline": [i.get("message") for i in issues if i.get("id") == "LintBaseline"],
        }
        if report["lint"]["errors"]:
            errors.append("Android Lint 有新增错误")
        shutil.copyfile(lint.with_suffix(".html"), out / "lint.html")
    elif not result:
        errors.append("缺少 Lint 报告")
    if not errors:
        report["apk"] = inspect_apk(out)
        if args.mode in ("device", "full", "gui"):
            device_tests(out, report, args.serial, mode=args.mode, scenario=args.scenario)


def main():
    parser = argparse.ArgumentParser(description="OnStepGuider CI")
    parser.add_argument("mode", choices=("jvm", "quick", "device", "full", "gui"), default="quick", nargs="?",
                        help="jvm: app and simulator tests only; quick: add lint and APK; device: add non-UI instrumentation; "
                             "full: add home and GUI tests locally; gui: local scenario")
    parser.add_argument("--variant", choices=("Debug", "Release"), default="Debug", help="jvm mode only")
    parser.add_argument("--reuse-jvm", type=Path, metavar="REPORT", help="reuse verified JVM results on the same clean commit")
    parser.add_argument("--scenario", choices=FLOWS, help="run a single GUI flow after quick checks")
    parser.add_argument("--serial", default=os.getenv("ANDROID_SERIAL"), help="emulator-5554")
    parser.add_argument("--clean", action="store_true", help="require a clean Git checkout")
    args = parser.parse_args()
    if (args.mode == "jvm" and args.reuse_jvm) or (args.mode != "jvm" and args.variant != "Debug"):
        parser.error("jvm runs fresh tests, other modes require Debug")
    if (args.mode == "gui") != bool(args.scenario):
        parser.error("use gui --scenario NAME for an individual flow, or full for all checks")
    start = time.monotonic()
    now = datetime.now(timezone.utc)
    out = ROOT / "build/verify" / now.strftime("%Y%m%d-%H%M%S-%fZ")
    out.mkdir(parents=True)
    report = {"mode": args.mode, "utc": now.isoformat(), "tests": {}, "errors": []}
    try:
        verify(args, out, report)
    except (OSError, ValueError, KeyError, IndexError, TypeError, subprocess.SubprocessError,
            ET.ParseError, zipfile.BadZipFile) as exc:
        report["errors"].append(str(exc))
    report["seconds"] = round(time.monotonic() - start, 1)
    write_report(out, report)
    if args.mode == "jvm" and report["ok"] and os.getenv("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
            print(f"report={(out / 'report.json').relative_to(ROOT).as_posix()}", file=stream)
    return 1 if report["errors"] else 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.exit(main())
