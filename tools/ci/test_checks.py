import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from checks import ARM64, check_native, instrumentation, junit
from report import write_report


class ChecksTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)

    def test_junit_counts_and_previous_build_are_separate(self):
        path = self.root / "TEST-example.xml"
        path.write_text("""<testsuite tests="4">
            <testcase classname="A" name="one"/>
            <testcase classname="A" name="two"><skipped/></testcase>
            <testcase classname="B" name="three"><failure/></testcase>
            <testcase classname="B" name="four"><error/></testcase></testsuite>""")
        self.assertEqual(junit(self.root, 0),
                         dict(passed=1, skipped=["A.two"], failed=["B.three", "B.four"]))
        with self.assertRaises(ValueError):
            junit(self.root, path.stat().st_mtime_ns + 1)

    @staticmethod
    def android_log(*codes):
        parts = []
        for i, code in enumerate(codes):
            for status in [1, code]:
                parts.append(f"""INSTRUMENTATION_STATUS: class=Test
INSTRUMENTATION_STATUS: test=test{i}
INSTRUMENTATION_STATUS: numtests={len(codes)}
INSTRUMENTATION_STATUS_CODE: {status}
""")
        return "".join(parts) + f"OK ({len(codes)} tests)\nINSTRUMENTATION_CODE: -1\n"

    def test_android_ok_can_include_ignored_tests_and_missing_catalogs(self):
        self.assertEqual(instrumentation(self.android_log(0, -3, -4)),
                         dict(passed=1, skipped=["Test.test1", "Test.test2"], failed=[]))

    def test_android_failure_even_if_adb_succeeds(self):
        self.assertEqual(instrumentation(self.android_log(-1, -2))["failed"],
                         ["Test.test0", "Test.test1"])

    def test_incomplete_android_runs_do_not_pass(self):
        log = self.android_log(0)
        for text in ("", log[:-5], log.replace("numtests=1", "numtests=2"),
                     log.replace("OK", "INSTRUMENTATION_RESULT: shortMsg=Process crashed")):
            with self.subTest(log=text), self.assertRaises(ValueError):
                instrumentation(text)

    def test_missing_or_wrong_cpu_native_library(self):
        path = self.root / "app.apk"
        header = b"\x7fELF\x02\x01" + bytes(12) + b"\xb7\x00"
        with zipfile.ZipFile(path, "w") as lib:
            for name in ARM64[:-1]:
                lib.writestr("lib/arm64-v8a/" + name, header)
        with self.assertRaises(KeyError):
            check_native(path)
        with zipfile.ZipFile(path, "a") as lib:
            lib.writestr("lib/arm64-v8a/" + ARM64[-1], header[:-2] + b"\x3e\x00")
        with self.assertRaises(ValueError):
            check_native(path)

    def test_report_on_build_failure(self):
        from unittest.mock import patch
        data = dict(errors=["missing <input>"], tests={}, utc="0", mode="quick", seconds=1)
        with patch.dict("os.environ", {"GITHUB_STEP_SUMMARY": str(self.root / "summary.md")}), \
                patch("builtins.print"):
            write_report(self.root, data)
        self.assertFalse(json.loads((self.root / "report.json").read_text(encoding="utf-8"))["ok"])
        self.assertIn("missing &lt;input&gt;", (self.root / "index.html").read_text(encoding="utf-8"))
        self.assertIn("失败", (self.root / "summary.md").read_text(encoding="utf-8"))

    def test_report_distinguishes_excluded_checks_from_missing_results(self):
        from unittest.mock import patch
        for mode, excluded in (("quick", 2), ("device", 1), ("full", 0)):
            data = dict(errors=["build failed"], tests={}, utc="0", mode=mode, seconds=1)
            with self.subTest(mode=mode), patch("builtins.print"), \
                    patch.dict("os.environ", {"GITHUB_STEP_SUMMARY": ""}):
                write_report(self.root, data)
                html = (self.root / "index.html").read_text(encoding="utf-8")
                self.assertEqual(html.count("本模式不运行"), excluded)
                self.assertEqual(html.count("未运行或无结果"), 4 - excluded)
