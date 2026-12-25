import os
from pathlib import Path
import re
import unittest
from unittest.mock import patch

import require_master
from release_gate import VerificationFailed, verified_job


class SigningGateTests(unittest.TestCase):
    repo = "tifisht/OnStepGuider"
    sha = "a" * 40
    owner = {"login": "tifisht"}

    def test_manual_requires_master_and_unused_tag(self):
        args = self.repo, self.sha, "workflow_dispatch", "refs/heads/master", "v0.1.1"
        head = {"commit": {"sha": self.sha}}
        with patch("require_master.api", side_effect=[head, [{"ref": "refs/tags/v0.1.10"}]]):
            require_master.check_refs(*args)
        with patch("require_master.api", side_effect=[head, [{"ref": "refs/tags/v0.1.1"}]]):
            with self.assertRaises(VerificationFailed):
                require_master.check_refs(*args)
        with patch("require_master.api", return_value=head):
            for ref in ("refs/heads/other", "refs/tags/v0.1.1"):
                with self.assertRaises(VerificationFailed):
                    require_master.check_refs(*args[:3], ref, args[-1])

    def test_tag_must_resolve_to_the_exact_current_master(self):
        args = self.repo, self.sha, "push", "refs/tags/v0.1.1", "v0.1.1"
        head = {"commit": {"sha": self.sha}}
        target = {"object": {"type": "commit", "sha": self.sha}}
        annotated = {"object": {"type": "tag", "sha": "b" * 40}}
        for calls in ([head, target], [head, annotated, target]):
            with patch("require_master.api", side_effect=calls):
                require_master.check_refs(*args)
        for calls in ([{"commit": {"sha": "older"}}], [head, {"object": {"type": "commit", "sha": "other"}}]):
            with patch("require_master.api", side_effect=calls), self.assertRaises(VerificationFailed):
                require_master.check_refs(*args)

    def signing_env(self):
        return dict(GITHUB_REPOSITORY=self.repo, GITHUB_REPOSITORY_ID="1494665246", GITHUB_SHA=self.sha,
                    GITHUB_ACTOR="tifisht", GITHUB_ACTOR_ID="134150901", GITHUB_TRIGGERING_ACTOR="tifisht",
                    GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_REF="refs/heads/master", TAG="v0.1.1")

    def test_other_repository_actor_or_rerun_is_rejected_before_lookup(self):
        env = self.signing_env()
        for key in ("GITHUB_REPOSITORY_ID", "GITHUB_ACTOR_ID", "GITHUB_ACTOR", "GITHUB_TRIGGERING_ACTOR"):
            with self.subTest(key=key), patch.dict(os.environ, dict(env, **{key: "other"})), self.assertRaises(VerificationFailed):
                require_master.main()

    def test_original_repository_uses_its_current_path_after_transfer(self):
        for repo in (self.repo, "OnStepGuider/OnStepGuider"):
            with self.subTest(repo=repo), patch.dict(os.environ, dict(self.signing_env(), GITHUB_REPOSITORY=repo)), \
                    patch("require_master.check_refs") as refs, patch("require_master.check_review") as review, \
                    patch("require_master.verified_job", return_value="runs/1/job/2") as job:
                require_master.main()
                refs.assert_called_with(repo, self.sha, "workflow_dispatch", "refs/heads/master", "v0.1.1")
                job.assert_called_once_with(repo, self.sha, complete=True)
                review.assert_called_once_with(repo, self.sha)

    def test_release_and_cnb_jobs_require_the_original_repository_and_publisher(self):
        workflows = Path(__file__).resolve().parents[2] / ".github/workflows"
        for name, count in (("release", 2), ("cnb", 2), ("cnb-retry", 1)):
            text = (workflows / (name + ".yml")).read_text(encoding="utf-8")
            for key, value in (("repository_id", "1494665246"), ("actor_id", "134150901"),
                               ("actor", "tifisht"), ("triggering_actor", "tifisht")):
                self.assertEqual(text.count(f"github.{key} == '{value}'"), count, name)

    def test_only_last_owner_decision_on_current_pr_head_counts(self):
        pr = dict(number=7, base={"ref": "master"}, merged_at="now", user={"login": "other"},
                  head={"sha": self.sha})
        review = dict(user=self.owner, state="APPROVED", commit_id=self.sha)
        for changes in ({"commit_id": "old"}, {"state": "DISMISSED"}, {"state": "CHANGES_REQUESTED"},
                        {"user": {"login": "other"}}):
            batch = [dict(review, **changes)]
            if "state" in changes:
                batch.insert(0, review)
            with patch("require_master.api", side_effect=[[pr], batch]), self.assertRaises(VerificationFailed):
                require_master.check_review(self.repo, self.sha)
        with patch("require_master.api", side_effect=[[pr], [review, dict(review, state="COMMENTED")]]):
            require_master.check_review(self.repo, self.sha)

    def test_early_jvm_success_never_authorizes_signing(self):
        done = dict(status="completed", conclusion="success")
        run = dict(done, id=42, path=".github/workflows/ci.yml", event="push", head_branch="master",
                   head_sha=self.sha, head_repository={"full_name": self.repo}, run_attempt=1,
                   actor=self.owner, triggering_actor=self.owner)
        lint = dict(done, name="Verify lint and APK, including JVM tests if needed")
        job = dict(done, id=12, run_id=42, run_attempt=1, head_sha=self.sha, name="Android verification",
                   steps=[dict(done, name="Verify JVM tests"), lint])

        def check():
            with patch("release_gate.api", side_effect=[{"workflow_runs": [run]}, {"jobs": [job]}]):
                return verified_job(self.repo, self.sha, complete=True)

        self.assertEqual(check(), "runs/42/job/12")
        with patch.dict(run, status="in_progress", conclusion=None):
            self.assertIsNone(check())
        for item, change in ((run, dict(conclusion="cancelled")), (run, dict(triggering_actor={"login": "other"})),
                             (job, dict(conclusion="failure")), (lint, dict(conclusion="skipped")),
                             (lint, dict(name="other"))):
            with patch.dict(item, change), self.assertRaises(VerificationFailed):
                check()

    def test_external_actions_are_pinned_and_build_has_no_release_credentials(self):
        root = Path(__file__).resolve().parents[2] / ".github"
        for path in root.rglob("*.yml"):
            for action in re.findall(r"(?m)^\s*(?:- )?uses:\s+([^\s]+)", path.read_text(encoding="utf-8")):
                if not action.startswith("./"):
                    self.assertRegex(action, r"@[a-f0-9]{40}$")
        build, sign = (root / "workflows/release.yml").read_text(encoding="utf-8").split("\n  sign:\n")
        self.assertNotIn("secrets.", build)
        self.assertNotIn("contents: write", build)
        self.assertNotIn("./gradlew", sign)
        self.assertLess(sign.index("require_master.py"), sign.index("secrets.RELEASE_"))
        self.assertNotIn("assembleDebug", build)
