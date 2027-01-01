"""Run UI cases in separate AndroidJUnitRunner processes on a verified, dedicated emulator."""
from pathlib import Path
import os
import re
import subprocess
import time

from checks import instrumentation

GUI_PACKAGE = "com.beichen.guider.gui"
FLOWS = {
    "tour": "首次导览、章节、跳过续看、逐步高亮与完成",
    "mount": "连接帮助、赤道仪与高级设置",
    "astroMain": "天文相机用途、预览与 FITS 拍摄",
    "uvcMain": "UVC 主相机用途、预览、拍照与录像",
    "dslr": "主相机、定时与设备",
    "sky": "星图、搜索与显示设置",
    "observationHome": "观测首页、主相机空列表、全屏跟手下滑、误触与在线设备保护",
    "preparationTools": "三点极轴、相机来源、设备档案",
    "guidingTools": "星点侦测、校准数据、导星助手",
    "diagnostics": "链路总览、相机诊断、指令监视",
    "shortcuts": "工具中心、关于与核心开发者、分享、应用更新、使用引导、问题反馈、外观配色",
    "cameraPanels": "暗场、冷热像素缺陷图和 UVC 降噪面板",
    "saveSettings": "导星菜单、选星阈值与五页设置",
    "reopenSettings": "重启后读回与恢复设置",
    "developer": "开发者十连点、抓帧、选星与诊断包",
    "backgroundGuide": "UVC 后台与熄屏导星、锁星保持、前台服务和唤醒锁释放",
    "observationBoard": "双相机工作台、导星小窗、导星丢失与恢复、通知和温控",
    "uvcSampling": "UVC 切换分辨率、星场倍率、搜索范围与旧校准失效",
    "guide": "演示选星、校准、导星和停止",
}


def selected_cases(scenario):
    if scenario in ("saveSettings", "reopenSettings"):
        return ["saveSettings", "reopenSettings"]
    return [scenario] if scenario else list(FLOWS)


def capture(adb, package, out: Path, name, *, failed=True):
    """Best effort. A crash can leave no window to capture. Never dump unrelated apps."""
    for suffix, args in (
        ("png", ["exec-out", "run-as", package, "cat", "cache/ci-gui-screen.png"]),
        ("logcat.txt", ["logcat", "-d", "-t", "300", "OnStepGuiTest:I", "AndroidRuntime:E", "*:S"]),
    ):
        if not failed and suffix != "png":
            continue
        try:
            data = subprocess.check_output([*adb, *args], timeout=15, stderr=subprocess.DEVNULL)
            if suffix == "png" and not data.startswith(b"\x89PNG\r\n\x1a\n"):
                continue
            (out / f"gui-{name}.{suffix}").write_bytes(data)
        except (OSError, subprocess.SubprocessError):
            pass


def run_case(adb, package, out: Path, name):
    path = out / f"gui-{name}.log"
    print(f"[GUI] {name} · {FLOWS.get(name, name)}", flush=True)
    soak = name == "backgroundGuide" and os.environ.get("ONSTEP_UVC_SOAK") == "1"
    expand = name == "observationBoard" and os.environ.get("ONSTEP_PIP_EXPAND") == "1"
    command = [*adb, "shell", "am", "instrument", "-w", "-r", "-e", "ciGui", "1",
               *(["-e", "uvcSoak", "1"] if soak else []),
               *(["-e", "ciPipExpand", "1"] if expand else []),
               "-e", "class", f"{GUI_PACKAGE}.GuiFlowsTest#{name}",
               f"{package}.test/androidx.test.runner.AndroidJUnitRunner"]
    with path.open("wb") as log:
        subprocess.run(command, check=True, timeout=310 if soak or name in ("guide", "tour") else 120,
                       stdout=log, stderr=subprocess.STDOUT)
    log = path.read_text(encoding="utf-8", errors="replace")
    result = instrumentation(log)
    if (result != {"passed": 1, "failed": [], "skipped": []}
            or f"INSTRUMENTATION_STATUS: test={name}\n" not in log):
        reason = re.search(r"(?m)^INSTRUMENTATION_STATUS: stack=(.*)$", log)
        raise ValueError(reason.group(1) if reason else f"缺少 {name} 的成功记录")


def run_gui(adb, package, out: Path, report, scenario=None):
    # Each am instrument invocation restarts the target app. Do not launch MainActivity from
    # the host between saving and reopening, and never count a missing/ignored case as a pass.
    suite = report["tests"]["GUI"] = {"passed": 0, "failed": [], "skipped": []}
    details = report["gui"] = []
    cases = selected_cases(scenario)
    try:
        run_case(adb, package, out, "prepare")
        for name in cases:
            case = {"name": name, "title": FLOWS[name]}
            details.append(case)
            if name == "reopenSettings" and "saveSettings" in suite["failed"]:
                suite["skipped"].append(name)
                case["status"] = "上一步保存失败，未执行"
                continue
            start = time.monotonic()
            try:
                run_case(adb, package, out, name)
                if name in ("guide", "astroMain", "uvcMain", "shortcuts", "cameraPanels", "reopenSettings", "developer",
                            "observationBoard"):
                    capture(adb, package, out, name, failed=False)
                suite["passed"] += 1
                case["status"] = "通过"
            except (OSError, ValueError, KeyError, subprocess.SubprocessError) as exc:
                capture(adb, package, out, name)
                suite["failed"].append(name)
                case["status"] = "失败"
                report["errors"].append(f"GUI {name} · {exc}")
            case["seconds"] = round(time.monotonic() - start, 1)
            path = out / f"gui-{name}.log"
            if path.is_file():
                case["steps"] = re.findall(r"(?m)^INSTRUMENTATION_STATUS: gui=(.*)$",
                                           path.read_text(encoding="utf-8", errors="replace"))
            print(f"[GUI] {name} · {case['status']} · {case['seconds']} s", flush=True)
    finally:
        try:
            run_case(adb, package, out, "restore")
        except (OSError, ValueError, KeyError, subprocess.SubprocessError) as exc:
            report["errors"].append(f"恢复模拟器设置失败，保留备份供下次重试 · {exc}")
