import argparse
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import release_gate
import verify
from checks import STATIONARY_CASES


class ReleaseGateTests(unittest.TestCase):
    def setUp(self):
        self.repo = "owner/project"
        self.sha = "b" * 40
        self.run = dict(id=17, path=".github/workflows/ci.yml", event="push", head_branch="master",
                        head_sha=self.sha, head_repository={"full_name": self.repo},
                        run_attempt=2, status="in_progress", conclusion=None)
        self.step = dict(name="Verify JVM tests", status="completed", conclusion="success")
        self.job = dict(id=23, run_id=17, name="Android verification", head_sha=self.sha,
                        run_attempt=2, status="in_progress", conclusion=None, steps=[self.step])

    def lookup(self):
        with patch.object(Path, "exists", return_value=False), \
                patch.object(release_gate, "api", side_effect=[{"workflow_runs": [self.run]}, {"jobs": [self.job]}]):
            return release_gate.verified_job(self.repo, self.sha)

    def test_release_only_sources_force_independent_tests(self):
        with patch.object(Path, "exists", return_value=True), patch.object(release_gate, "api") as api:
            self.assertIsNone(release_gate.verified_job(self.repo, self.sha))
            api.assert_not_called()

    def test_completed_jvm_step_is_enough_even_while_lint_is_running(self):
        self.assertEqual(self.lookup(), "runs/17/job/23")
        for item in (self.run, self.job):
            item.update(status="completed", conclusion="success")
        self.assertEqual(self.lookup(), "runs/17/job/23")

    def test_wrong_source_attempt_and_unfinished_or_cancelled_steps_are_not_reused(self):
        for item, changes in [
            (self.run, dict(head_sha="a" * 40)), (self.run, dict(head_branch="ci/feature")),
            (self.run, dict(path=".github/workflows/other.yml")), (self.run, dict(event="pull_request")),
            (self.run, dict(head_repository={"full_name": "someone/fork"})),
            (self.run, dict(status="completed", conclusion="cancelled")),
            (self.job, dict(run_attempt=1)), (self.job, dict(run_id=16)),
            (self.job, dict(head_sha="a" * 40)), (self.job, dict(steps=[])),
            (self.step, dict(status="in_progress", conclusion=None)),
            (self.step, dict(conclusion="skipped")), (self.step, dict(name="Another test")),
        ]:
            with self.subTest(changes=changes), patch.dict(item, changes):
                self.assertIsNone(self.lookup())

    def test_explicit_failure_stops_release(self):
        for item in (self.step, self.job, self.run):
            with patch.dict(item, status="completed", conclusion="failure"):
                with self.assertRaises(release_gate.VerificationFailed):
                    self.lookup()

    def test_missing_run_or_unavailable_api_requests_fresh_tests(self):
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "outputs"
            env = dict(GITHUB_REPOSITORY=self.repo, GITHUB_SHA=self.sha,
                       GITHUB_OUTPUT=str(output), GITHUB_STEP_SUMMARY=str(Path(tmp) / "summary"))
            for result in ({"workflow_runs": []}, {}, subprocess.TimeoutExpired("gh", 8),
                           subprocess.CalledProcessError(1, "gh")):
                with patch.dict(os.environ, env), redirect_stdout(io.StringIO()), \
                        patch.object(release_gate, "api", side_effect=[result]):
                    release_gate.main()
                    self.assertEqual(output.read_text().strip(), "reuse=false")
                    output.unlink()


class SplitVerificationTests(unittest.TestCase):
    def test_fresh_jvm_checks_force_both_suites_and_never_compile_the_other_variant(self):
        for variant in ("Debug", "Release"):
            args = argparse.Namespace(mode="jvm", variant=variant, reuse_jvm=None)
            cmd = verify.gradle_command(args)
            start = cmd.index(f":app:test{variant}UnitTest")
            self.assertEqual(cmd[start+1:start+4], ["--rerun", ":simulator:test", "--rerun"])
            self.assertEqual(len([arg for arg in cmd if arg.startswith(":app:")]), 1)
        args = argparse.Namespace(mode="quick", variant="Debug", reuse_jvm=Path("report.json"))
        cmd = verify.gradle_command(args)
        self.assertNotIn("--rerun", cmd)
        self.assertNotIn(":app:testDebugUnitTest", cmd)
        self.assertNotIn(":simulator:test", cmd)
        for task in (":app:assembleDebug", ":app:assembleDebugAndroidTest", ":app:lintDebug"):
            self.assertIn(task, cmd)
        args.reuse_jvm = None
        self.assertEqual(verify.gradle_command(args).count("--rerun"), 2)

    def test_local_reuse_requires_a_fresh_successful_report_and_clean_identical_sources(self):
        initial = dict(commit="abc", dirty=False)
        suites = {name: dict(passed=1, failed=[], skipped=[], matrix=dict(passed=1, failed=[], skipped=[]))
                  for name in verify.JVM_SUITES}
        stationary = dict(passed=len(STATIONARY_CASES), failed=[], skipped=[], cases=STATIONARY_CASES,
                          missing=[], duplicate=[])
        app = suites["App JVM"]
        app.update(passed=1 + len(STATIONARY_CASES), stationary=stationary)
        data = dict(**initial, variant="Debug", tests=suites, ok=True)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "report.json"
            path.write_text(json.dumps(data))
            self.assertEqual(verify.reuse_jvm(path, initial), suites)
            for group in [None, dict(stationary, cases=STATIONARY_CASES[:-1] + STATIONARY_CASES[:1]),
                          dict(stationary, skipped=STATIONARY_CASES[:1])]:
                bad_app = dict(app, stationary=group)
                if group is None:
                    del bad_app["stationary"]  # Report produced before the regression was mandatory.
                path.write_text(json.dumps(dict(data, tests={**suites, "App JVM": bad_app})))
                with self.subTest(group=group), self.assertRaisesRegex(ValueError, "固定星"):
                    verify.reuse_jvm(path, initial)
            for matrix in [{}, dict(passed=1, failed=[], skipped=["missing"]), dict(passed=2, failed=[], skipped=[])]:
                bad = {name: dict(suite, matrix=matrix) for name, suite in suites.items()}
                path.write_text(json.dumps(dict(data, tests=bad)))
                with self.subTest(matrix=matrix), self.assertRaises(ValueError):
                    verify.reuse_jvm(path, initial)
            path.write_text(json.dumps(data))
            with self.assertRaises(ValueError):
                verify.reuse_jvm(path, dict(initial, dirty=True))
            for changes in [dict(commit="def"), dict(dirty=True), dict(ok=False), dict(variant="Release"),
                            dict(reused_jvm="old"), dict(tests={}), dict(tests={name: dict(passed=0, failed=[])
                                                                             for name in suites})]:
                with self.subTest(changes=changes), self.assertRaises((ValueError, KeyError)):
                    path.write_text(json.dumps(dict(data, **changes)))
                    verify.reuse_jvm(path, initial)


if __name__ == "__main__":
    unittest.main()
