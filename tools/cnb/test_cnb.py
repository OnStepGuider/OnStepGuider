import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

import publish
import sync


class DistributionTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.remote = self.root / "api.git"
        self.enterContext(patch.dict(os.environ, {"CNB_TOKEN": "test"}))
        for module in (sync, publish):
            self.enterContext(patch.object(module, "WEB", self.root.as_uri()))

    def bootstrap(self):
        sync.git(self.root, "init", "--bare", "-b", "main", "api.git")
        sync.initialize("api")

    def read(self, channel):
        return json.loads(sync.git(self.remote, "show", f"main:app/{channel}.json"))

    def simulate(self, channel, tag, code, content=b"fixture"):
        file = self.root / f"OnStepGuider-{tag}.apk"
        file.write_bytes(content)
        sha = hashlib.sha256(content).hexdigest()
        file.with_suffix(".apk.sha256").write_bytes(f"{sha}  {file.name}\n".encode())
        with tempfile.TemporaryDirectory() as checkout:
            publish.publish(Path(checkout), channel, tag, code, file, "test")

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
        result = publish.release_for(base, "test", "v0.1", True)
        publish.upload(base, "test", result, file)
        self.assertTrue(request.call_args_list[1].args[2]["prerelease"])
        self.assertFalse(request.call_args_list[2].args[2]["overwrite"])
        put = opener.return_value.open.call_args.args[0]
        self.assertEqual(put.method, "PUT")
        self.assertFalse(put.has_header("Authorization"))
        request.assert_called_with(verify, "test", {})
        publish.upload(base, "test", {"assets": [{"name": "file"}]}, file)
        self.assertEqual(request.call_count, 4)
