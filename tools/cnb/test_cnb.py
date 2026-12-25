import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from zipfile import ZipFile, ZipInfo

import notes
import publish
import retry
import sync
import versioning


class DistributionTests(unittest.TestCase):
    def test_retry_checks_github_and_signed_apk(self):
        tag = "v1.5.40-beta.1"
        release = {"tag_name": tag, "draft": False, "prerelease": True}
        certs = "Signer #1 certificate SHA-256 digest: " + retry.SIGNER.lower()
        info = "package: name='com.beichen.guider' versionCode='164' versionName='1.5.40-beta.1'"
        resources = 'resource 0x1 integer/update_generation\n  () 0\nresource 0x2 string/update_channel\n  () "beta"\n'
        args = [tag, release, certs, info, resources, 0]
        self.assertEqual(retry.validate(*args), ("beta", 164, False))
        for label in ("V2 Signer:", "V3.0 Signer:"):
            with self.subTest(label=label):
                line = certs.replace("Signer #1", label)
                self.assertEqual(retry.validate(tag, release, line, *args[3:]), ("beta", 164, False))
                with self.assertRaises(ValueError):
                    retry.check_certificate(line[:-64] + "0" * 64)
                with self.assertRaises(ValueError):
                    retry.check_certificate(line + "\n" + certs)
        for index, value in [(1, dict(release, draft=True)), (1, dict(release, prerelease=False)),
                             (2, certs + "\n" + certs), (2, certs[:-1]), (3, info.replace("guider", "other")),
                             (3, info.replace("beta.1", "beta.2")), (3, info + "\napplication-debuggable"),
                             (4, resources.replace("beta", "stable")), (5, 1)]:
            with self.subTest(index=index), self.assertRaises(ValueError):
                retry.validate(*args[:index], value, *args[index+1:])

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.remote = self.root / "api.git"
        self.enterContext(patch.dict(os.environ, {"CNB_TOKEN": "test"}))
        for module in (sync, publish, versioning):
            self.enterContext(patch.object(module, "WEB", self.root.as_uri()))

    def bootstrap(self):
        sync.git(self.root, "init", "--bare", "-b", "main", "api.git")
        sync.initialize("api")

    def read(self, channel):
        return json.loads(sync.git(self.remote, "show", f"main:app/{channel}.json"))

    def simulate(self, channel, tag, code, release_notes=None, **options):
        file = self.root / f"OnStepGuider-{tag}.apk"
        # Fixed entry timestamps keep retries byte-identical.
        with ZipFile(file, "w") as archive:
            archive.writestr(ZipInfo("classes.dex"), b"fixture")
            if release_notes is not None:
                archive.writestr(ZipInfo(notes.ASSET), release_notes)
        sha = hashlib.sha256(file.read_bytes()).hexdigest()
        file.with_suffix(".apk.sha256").write_bytes(f"{sha}  {file.name}\n".encode())
        with tempfile.TemporaryDirectory() as checkout:
            publish.publish(Path(checkout), channel, tag, code, file, "test", **options)

    @patch("publish.release_for")
    @patch("publish.upload")
    @patch("publish.verify_download")
    def test_notes_follow_the_apk_and_its_channel_on_retry(self, verify, upload, release):
        self.bootstrap()
        self.simulate("stable", "v1.0.0", 1)
        self.assertNotIn("releaseNotes", self.read("stable"))
        self.assertEqual(release.call_args.args[-1], "")
        self.simulate("beta", "v1.0.1-beta.1", 2, "\ufeff 改进暗场 \r\n\r\n更新提示\n")
        self.assertEqual(self.read("beta")["releaseNotes"], "改进暗场\n更新提示")
        self.assertEqual(release.call_args.args[-1], "改进暗场\n更新提示")
        self.simulate("stable", "v1.0.1", 3, "正式版说明")
        head = sync.git(self.remote, "rev-parse", "main")
        self.simulate("beta", "v1.0.1-beta.1", 2, "\ufeff 改进暗场 \r\n\r\n更新提示\n")
        self.assertEqual(sync.git(self.remote, "rev-parse", "main"), head)
        self.assertEqual(self.read("stable")["releaseNotes"], "正式版说明")
        with self.assertRaises(ValueError):
            self.simulate("stable", "v1.1.0", 4, "星" * 1366)
        self.assertEqual(release.call_count, 4)
        self.assertEqual(sync.git(self.remote, "rev-parse", "main"), head)

    def test_routing_and_floors(self):
        for tag in ("v0.1.0", "v0.1-rc.1", "v1.0.0-beta.2"):
            self.assertEqual(versioning.channel_for(tag), "beta")
        self.assertEqual(versioning.channel_for("v1.0.0"), "stable")
        self.assertEqual(versioning.channel_for("v0.1.0", True), "stable")
        for tag in ("v1.0.0", "v0.1.0-rc", "v0.1\n", "../../v0.1", "v0.1/evil"):
            with self.assertRaises(ValueError):
                versioning.channel_for(tag, True)
        blank = {channel: {"versionCode": 0} for channel in sync.CHANNELS}
        self.assertEqual(versioning.allocate(162, 0, 1, blank), 163)
        self.assertEqual(versioning.allocate(20, 0, 200, blank), 294)
        self.assertEqual(versioning.allocate(1, 1, 200, blank), 1)
        with self.assertRaises(ValueError):
            versioning.allocate(versioning.MAX_CODE, 0, 1, blank)

    @patch("publish.release_for")
    @patch("publish.upload")
    @patch("publish.verify_download")
    def test_stable_after_high_beta_and_racing_publisher(self, verify, upload, release):
        self.bootstrap()
        self.simulate("beta", "v1.5.40-beta", 501)
        with patch("versioning.project_versions", return_value=(162, 0)):
            self.assertEqual(versioning.resolve("v1.0.0", False, 30), ("stable", 502))
        self.simulate("beta", "v1.5.41-beta", 502)
        with self.assertRaises(ValueError):
            self.simulate("stable", "v1.0.0", 502)
        self.assertFalse(self.read("stable")["available"])
        self.assertEqual(release.call_count, 2)
        self.simulate("stable", "v1.0.0", 503)
        self.assertEqual(self.read("stable")["versionName"], "1.0.0")
        with self.assertRaises(ValueError):
            self.simulate("beta", "v0.2.0", 503)

    @patch("publish.release_for")
    @patch("publish.upload")
    @patch("publish.verify_download")
    def test_explicit_new_generation_requires_both_fresh_manifests(self, verify, upload, release):
        self.bootstrap()
        self.simulate("beta", "v1.5.40-beta", 501)
        with self.assertRaises(ValueError):
            self.simulate("stable", "v1.0.0", 1, generation=1)
        # Local Git fixture only. Never reset a public manifest in the release workflow.
        work = self.root / "cutover"
        sync.git(self.root, "clone", self.remote.as_uri(), str(work))
        for channel in sync.CHANNELS:
            sync.write_json(work / "app" / f"{channel}.json", {
                "schema": 1, "channel": channel, "generation": 1, "available": False, "versionCode": 0,
            })
            if channel == "stable":
                with self.assertRaises(ValueError):
                    versioning.read_channels(work, 1)
                with self.assertRaises(ValueError):
                    versioning.read_channels(work, 0)
        sync.git(work, "commit", "-am", "Fixture only")
        sync.push(work, self.remote.as_uri(), "main")
        with patch("versioning.project_versions", return_value=(1, 1)):
            self.assertEqual(versioning.resolve("v0.1.0", True, 99), ("stable", 1))
            self.simulate("stable", "v0.1.0", 1, stable_zero=True, generation=1)
            self.assertEqual(self.read("stable")["generation"], 1)
            self.assertEqual(versioning.resolve("v0.2.0-beta", False, 100), ("beta", 2))
        with self.assertRaises(ValueError):
            self.simulate("beta", "v1.5.42-beta", 510)

    @patch("sync.push")
    @patch("sync.request")
    def test_private_only(self, request, push):
        for path, visibility in [("OnStepGuider/app", "Public"), ("other/app", "Private")]:
            request.return_value = dict(path=path, visibility_level=visibility)
            with self.assertRaises(RuntimeError):
                sync.mirror()
        push.assert_not_called()

    @patch("publish.release_for")
    @patch("publish.upload")
    @patch("publish.verify_download")
    def test_channels_retry_and_rollback(self, verify, upload, release):
        self.bootstrap()
        self.assertEqual(sync.git(self.remote, "ls-tree", "-r", "--name-only", "main").split(),
                         ["README.md", "app/beta.json", "app/stable.json"])
        self.simulate("stable", "v1.2.0", 12)
        self.assertFalse(self.read("beta")["available"])
        self.assertIn("/releases/-/releases/download/v1.2.0/", self.read("stable")["url"])
        self.assertEqual(verify.call_count, 2)
        self.simulate("beta", "v1.3.0-rc.1", 13)
        self.assertIn("/beta/-/releases/download/v1.3.0-rc.1/", self.read("beta")["url"])
        head = sync.git(self.remote, "rev-parse", "main")
        self.simulate("stable", "v1.2.0", 12)
        sync.initialize("api")
        for channel, tag, code in [("stable", "v1.1.0", 11), ("stable", "v1.2.1", 12),
                                   ("beta", "v1.3.0", 14), ("stable", "v0.9.0", 15)]:
            with self.assertRaises(ValueError):
                self.simulate(channel, tag, code)
        verify.side_effect = [None, RuntimeError("checksum download failed")]
        with self.assertRaises(RuntimeError):
            self.simulate("stable", "v1.3.0", 14)
        self.assertEqual(sync.git(self.remote, "rev-parse", "main"), head)

    @patch("publish.build_opener")
    @patch("publish.request")
    def test_upload_flow(self, request, opener):
        base = sync.API + "/beta/-/releases"
        verify = base + "/12/asset-upload-confirmation/ticket/file"
        file = self.root / "file"
        file.write_bytes(b"fixture")
        request.side_effect = [
            HTTPError(base, 404, "missing", {}, None),
            dict(id="12", draft=False, tag_name="v0.1", prerelease=True),
            dict(upload_url="https://storage.example/file", verify_url=verify), None,
        ]
        result = publish.release_for(base, "test", "v0.1", True, "改进暗场\n更新提示")
        publish.upload(base, "test", result, file)
        self.assertTrue(request.call_args_list[1].args[2]["prerelease"])
        self.assertIn("### 更新内容\n\n- 改进暗场\n- 更新提示\n\n", request.call_args_list[1].args[2]["body"])
        self.assertFalse(request.call_args_list[2].args[2]["overwrite"])
        put = opener.return_value.open.call_args.args[0]
        self.assertEqual(put.method, "PUT")
        self.assertFalse(put.has_header("Authorization"))
        request.assert_called_with(verify, "test", {})
        publish.upload(base, "test", {"assets": [{"name": "file"}]}, file)
        self.assertEqual(request.call_count, 4)
