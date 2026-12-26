"""Read Gradle, AndroidJUnitRunner and APK results. No dependency on Android or Gradle here."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET
import zipfile

ARM64 = (
    "libtoupcam.so", "libtoupcam_guide.so", "libASICamera2.so", "libzwo_camera.so",
    "libusb-1.0.so", "libPlayerOneCamera.so", "libusb-1.0-po.so", "libUVCCamera.so",
    "libuvc.so", "libfrelit_d5100.so", "libastap_cli.so",
)
STATIONARY_CASES = sorted(f"com.beichen.guider.guide.StationaryStarTest.{method}" for method in (
    "raw8NoFalsePulse", "raw8CentroidAcrossThreshold", "effectiveBitDepthsStayContinuous",
    "thresholdOnlyChangesClassification", "realMotionStillTracked", "clippedBlendHoldsLockUntilRecovery",
))


def check_native(apk: Path):
    """Catch e.g. CMake silently skipping ToupTek because the vendor binary is missing."""
    with zipfile.ZipFile(apk) as archive:
        for name in ARM64:
            with archive.open("lib/arm64-v8a/" + name) as f:
                header = f.read(20)
            # ELF64, little-endian, AArch64 (EM_AARCH64).
            if header[:6] != b"\x7fELF\x02\x01" or header[18:20] != b"\xb7\x00":
                raise ValueError(f"无效的 ARM64 库 {name}")
    return list(ARM64)


def counts(cases, *, allow_empty=False):
    if not cases and not allow_empty:
        raise ValueError("没有测试结果")
    return {"passed": sum(status == "passed" for _, status in cases),
            "failed": [name for name, status in cases if status == "failed"],
            "skipped": [name for name, status in cases if status == "skipped"]}


def junit(directory: Path, started_ns: int, matrix_class=None, *, stationary=False):
    cases = []
    matrix = []
    for path in sorted(directory.glob("TEST-*.xml")):
        # The two JVM tasks use --rerun. A failed compilation can leave old XML behind.
        if path.stat().st_mtime_ns < started_ns:
            continue
        suite = ET.parse(path).getroot()
        tests = suite.findall("testcase")
        if len(tests) != int(suite.attrib["tests"]):
            raise ValueError(f"测试记录不完整 {path.name}")
        for case in tests:
            name = case.attrib["classname"] + "." + case.attrib["name"]
            if case.find("failure") is not None or case.find("error") is not None:
                status = "failed"
            else:
                status = "skipped" if case.find("skipped") is not None else "passed"
            cases.append((name, status))
            if case.attrib["classname"] == matrix_class:
                matrix.append((name, status))
    result = counts(cases)
    if matrix_class:
        if not matrix:
            raise ValueError(f"未运行模拟场景 {matrix_class}")
        if len({name for name, _ in matrix}) != len(matrix):
            raise ValueError(f"模拟场景名称重复 {matrix_class}")
        result["matrix"] = counts(matrix)
    if stationary:
        # Keep the names so reused reports can prove which cases actually ran.
        selected = [(name, status) for name, status in cases if name in STATIONARY_CASES]
        names = sorted(name for name, _ in selected)
        result["stationary"] = dict(counts(selected, allow_empty=True), cases=names,
                                    missing=sorted(set(STATIONARY_CASES) - set(names)),
                                    duplicate=sorted({name for name in names if names.count(name) > 1}))
    return result


def stationary_passed(suite):
    group = suite.get("stationary")
    return (group == dict(passed=len(STATIONARY_CASES), failed=[], skipped=[], cases=STATIONARY_CASES,
                          missing=[], duplicate=[])
            and suite["passed"] >= suite["matrix"]["passed"] + len(STATIONARY_CASES))


def instrumentation(log: str):
    # 'OK (14 tests)' can include assumptions (-4) and ignored tests (-3).
    cases, fields = [], {}
    expected = None
    for line in log.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, _, val = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            fields[key] = val
            if key == "numtests":
                expected = int(val)
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(": ")[1])
            if code <= 0:
                name = fields["class"] + "." + fields["test"]
                status = {0: "passed", -3: "skipped", -4: "skipped"}.get(code, "failed")
                cases.append((name, status))
            fields = {}
    if (len(cases) != expected or not re.search(r"(?m)^INSTRUMENTATION_CODE: -1\s*\Z", log)
            or "INSTRUMENTATION_FAILED:" in log or "INSTRUMENTATION_RESULT: shortMsg=" in log):
        raise ValueError(f"Android 测试中断或结果不完整（收到 {len(cases)} / {expected}）")
    return counts(cases)
