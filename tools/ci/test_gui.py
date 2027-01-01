import json
from pathlib import Path
import re
from subprocess import CalledProcessError, TimeoutExpired
import tempfile
import unittest
from unittest.mock import patch

import gui
from report import write_report


class GuiTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.out = Path(folder.name)
        self.report = dict(errors=[], tests={}, utc="0", mode="full", seconds=12)
        printing = patch("builtins.print")
        printing.start()
        self.addCleanup(printing.stop)

    def run_flows(self, scenario=None):
        gui.run_gui(["adb", "-s", "emulator-5554"], "com.beichen.guider", self.out, self.report, scenario)

    def test_all_ui_methods_are_registered(self):
        root = Path(__file__).resolve().parents[2]
        spec = root / "app/src/androidTest/java" / gui.GUI_PACKAGE.replace(".", "/") / "GuiFlowsTest.kt"
        methods = re.findall(r"(?m)^\s*@Test\s+fun\s+(\w+)\(", spec.read_text(encoding="utf-8"))
        self.assertCountEqual(methods, [*gui.FLOWS, "prepare", "restore"])

    def test_real_device_rejected_before_install(self):
        import verify
        with patch("verify.sdk_dir", return_value=self.out), patch("verify.output") as adb:
            with self.assertRaises(ValueError):
                verify.device_tests(self.out, {"apk": {}}, "physical-device")
            adb.assert_not_called()
            adb.return_value = "0"
            with self.assertRaises(ValueError):
                verify.device_tests(self.out, {"apk": {}}, "emulator-5554")
            adb.assert_called_once()
            self.assertEqual(adb.call_args.args[-2:], ("getprop", "ro.kernel.qemu"))

    def test_device_runs_instrumentation_without_opening_home_or_running_gui(self):
        import verify
        report = {"tests": {}, "apk": {"file": "debug.apk", "sha256": "abc"}}
        replies = ["1", "Success", "Success", "package:/data/app/base.apk", "abc  base.apk"]
        with patch("verify.sdk_dir", return_value=self.out), patch("verify.output", side_effect=replies), \
                patch("verify.subprocess.run") as runner, patch("verify.instrumentation") as parse, \
                patch("verify.check_home") as home, patch("verify.run_gui") as flows:
            verify.device_tests(self.out, report, "emulator-5554", mode="device")
        runner.assert_called_once()
        command = runner.call_args.args[0]
        self.assertIn("instrument", command)
        i = command.index("notPackage")
        self.assertEqual(command[i-1:i+2], ["-e", "notPackage", gui.GUI_PACKAGE])
        self.assertNotIn("ciGui", command)
        self.assertIs(report["tests"]["Android"], parse.return_value)
        home.assert_not_called()
        flows.assert_not_called()

    def test_local_full_and_single_scenario_still_run_gui(self):
        import verify
        for mode, scenario in [("full", None), ("gui", "guide")]:
            report = {"tests": {}, "apk": {"file": "debug.apk", "sha256": "abc"}}
            replies = ["1", "Success", "Success", "package:/data/app/base.apk", "abc  base.apk"]
            with self.subTest(mode=mode), patch("verify.sdk_dir", return_value=self.out), \
                    patch("verify.output", side_effect=replies), patch("verify.subprocess.run") as runner, \
                    patch("verify.instrumentation"), patch("verify.check_home") as home, \
                    patch("verify.run_gui") as flows:
                verify.device_tests(self.out, report, "emulator-5554", mode=mode, scenario=scenario)
                self.assertEqual(runner.called, mode == "full")
                self.assertEqual(home.called, mode == "full")
                flows.assert_called_once()
                if scenario:
                    self.assertEqual(flows.call_args.args[-1], scenario)

    def test_home_query_failure_reports_device_state_and_keeps_launch_log(self):
        import verify
        for state, reason in [("device", "仍在线"), ("offline", "无法连接"),
                              (CalledProcessError(1, "get-state"), "无法连接")]:
            replies = ["Status: ok", CalledProcessError(255, "dumpsys"), state]
            with self.subTest(state=state), patch("verify.output", side_effect=replies) as cmd:
                with self.assertRaisesRegex(ValueError, reason):
                    verify.check_home(["adb", "-s", "emulator-5554"], self.out)
                cmd.assert_called_with("adb", "-s", "emulator-5554", "get-state", timeout=5)
                log = (self.out / "launch.log").read_text(encoding="utf-8")
                self.assertIn("Status: ok", log)
                self.assertIn("255", log)
                self.assertIn("adb get-state", log)

    def test_home_still_requires_two_consecutive_ready_frames(self):
        import verify
        ready = "mResumed=true :id/pageStage :id/previewBox"
        with patch("verify.time.sleep"), patch("verify.output", side_effect=[
            "Status: ok", ready, "mResumed=false", ready, ready
        ]) as cmd:
            verify.check_home(["adb"], self.out)
            self.assertEqual(cmd.call_count, 5)

    def test_capture_filters_missing_image_and_links_valid_evidence(self):
        png = b"\x89PNG\r\n\x1a\nimage"
        with patch("subprocess.check_output", side_effect=[b"cat: missing", b"report", png]):
            gui.capture(["adb"], "app", self.out, "sky")
            gui.capture(["adb"], "app", self.out, "guide", failed=False)
        self.assertFalse((self.out / "gui-sky.png").exists())
        self.assertFalse((self.out / "gui-guide.logcat.txt").exists())
        self.report["gui"] = [dict(name=k, title=k, status="通过") for k in ("sky", "guide")]
        with patch.dict("os.environ", {"GITHUB_STEP_SUMMARY": ""}):
            write_report(self.out, self.report)
        html = (self.out / "index.html").read_text(encoding="utf-8")
        self.assertIn('href="gui-sky.logcat.txt"', html)
        self.assertIn('href="gui-guide.png"', html)

    def test_system_pip_controls_are_opt_in_and_only_used_on_the_board(self):
        for flag, method, enabled in (("1", "observationBoard", True), ("0", "observationBoard", False),
                                      ("1", "backgroundGuide", False)):
            with patch.dict("os.environ", {"ONSTEP_PIP_EXPAND": flag}), \
                    patch("gui.subprocess.run", side_effect=TimeoutExpired("adb", 10)) as launch:
                with self.assertRaises(TimeoutExpired):
                    gui.run_case(["adb"], "app", self.out, method)
                self.assertEqual("ciPipExpand" in launch.call_args.args[0], enabled)

    def test_uvc_soak_only_applies_to_background_guiding(self):
        for flag, method, enabled in (("1", "backgroundGuide", True), ("0", "backgroundGuide", False),
                                      ("1", "prepare", False)):
            with patch.dict("os.environ", {"ONSTEP_UVC_SOAK": flag}), \
                    patch("gui.subprocess.run", side_effect=TimeoutExpired("adb", 10)) as launch:
                with self.assertRaises(TimeoutExpired):
                    gui.run_case(["adb"], "app", self.out, method)
                self.assertEqual("uvcSoak" in launch.call_args.args[0], enabled)
                self.assertEqual(launch.call_args.kwargs["timeout"], 310 if enabled else 120)

    def test_two_android_processes_for_settings(self):
        with patch("gui.run_case") as launch:
            self.run_flows("reopenSettings")
        self.assertEqual([args.args[-1] for args in launch.call_args_list],
                         ["prepare", "saveSettings", "reopenSettings", "restore"])
        self.assertEqual(self.report["tests"]["GUI"]["passed"], 2)

    def test_failed_save_skips_readback_but_still_tests_guiding_and_restores(self):
        attempts = []

        def fake_case(adb, package, out, name):
            attempts.append(name)
            if name == "saveSettings":
                (out / "gui-saveSettings.log").write_text("INSTRUMENTATION_STATUS: gui=click <save>\n")
                raise TimeoutExpired("adb", 120)

        with patch("gui.run_case", side_effect=fake_case), patch("gui.capture") as capture:
            self.run_flows()
        self.assertEqual([c.args[-1] for c in capture.call_args_list],
                         ["astroMain", "uvcMain", "shortcuts", "cameraPanels", "saveSettings", "developer",
                          "observationBoard", "guide"])
        self.assertEqual(attempts[-2:], ["guide", "restore"])
        self.assertEqual(self.report["tests"]["GUI"]["skipped"], ["reopenSettings"])
        self.assertEqual(self.report["tests"]["GUI"]["failed"], ["saveSettings"])
        with patch.dict("os.environ", {"GITHUB_STEP_SUMMARY": str(self.out / "summary.md")}):
            write_report(self.out, self.report)
        self.assertFalse(json.loads((self.out / "report.json").read_text(encoding="utf-8"))["ok"])
        self.assertIn("click &lt;save&gt;", (self.out / "index.html").read_text(encoding="utf-8"))

    def test_skip_or_wrong_method_can_never_pass_a_requested_flow(self):
        for method, code in [("guide", -4), ("mount", 0)]:
            def fake_run(cmd, **kwargs):
                kwargs["stdout"].write(f"""INSTRUMENTATION_STATUS: numtests=1
INSTRUMENTATION_STATUS: class=GuiFlowsTest
INSTRUMENTATION_STATUS: test={method}
INSTRUMENTATION_STATUS_CODE: {code}
INSTRUMENTATION_CODE: -1
""".encode())
            with self.subTest(method=method), patch("subprocess.run", side_effect=fake_run), \
                    self.assertRaises(ValueError):
                gui.run_case(["adb"], "com.beichen.guider", self.out, "guide")

    def test_restore_runs_even_if_prepare_aborts(self):
        with patch("gui.run_case", side_effect=[ValueError("prepare failed"), None]) as launch:
            with self.assertRaises(ValueError):
                self.run_flows("guide")
        self.assertEqual(launch.call_args.args[-1], "restore")

    def test_restore_failure_blocks_success(self):
        with patch("gui.run_case", side_effect=[None, None, ValueError("restore failed")]):
            self.run_flows("sky")
        self.assertIn("restore failed", self.report["errors"][0])
