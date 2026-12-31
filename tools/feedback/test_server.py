"""Offline WSGI, SQLite and administrator CLI checks."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import uuid

import server


DEVICE = dict(driver="PTP", role="MAIN", vid=0x04B0, pid=0x0452, stages=["OPEN", "CONNECTED"])
MOUNT = dict(driver="BLE", role="MOUNT", vid=0, pid=0, stages=["FAILED"])


class ServerTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(dir=Path(__file__).parent)
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "test.sqlite3"
        self.app = server.create_app(self.path)
        self.usage = dict(schema=1, id=str(uuid.uuid4()), version="0.2.2", api=35, devices=[DEVICE, MOUNT])
        self.bug = dict(self.usage, id=str(uuid.uuid4()), category="CAMERA", description="  首行\n连接不上  ")

    def cli(self, *args):
        with redirect_stdout(io.StringIO()) as output:
            server.main(["--db", str(self.path), *args])
        return output.getvalue()

    def post(self, data, route="/v1/usage", **overrides):
        raw = data if isinstance(data, bytes) else json.dumps(data, ensure_ascii=False).encode()
        env = {"REQUEST_METHOD": "POST", "PATH_INFO": route, "CONTENT_TYPE": "application/json; charset=UTF-8",
               "CONTENT_LENGTH": str(len(raw)), "wsgi.input": io.BytesIO(raw),
               "REMOTE_ADDR": "192.0.2.123", "HTTP_USER_AGENT": "not-for-storage", **overrides}
        statuses = []
        body = b"".join(self.app(env, lambda status, headers: statuses.append(int(status[:3]))))
        self.assertEqual(len(statuses), 1)
        expected = {"id": json.loads(raw)["id"]} if statuses == [200] else {}
        self.assertEqual(json.loads(body), expected)
        return statuses[0]

    def test_transport(self):
        for expected, options in [
            (404, {"PATH_INFO": "/admin"}), (405, {"REQUEST_METHOD": "GET"}),
            (400, {"QUERY_STRING": "x=y"}), (415, {"HTTP_CONTENT_ENCODING": "gzip"}),
            (415, {"CONTENT_TYPE": "text/plain"}), (415, {"CONTENT_TYPE": "application/json;charset=UTF-16"}),
            (411, {"CONTENT_LENGTH": ""}), (400, {"CONTENT_LENGTH": "-1"}),
            (400, {"CONTENT_LENGTH": "65536"}), (413, {"CONTENT_LENGTH": "65537", "wsgi.input": None}),
        ]:
            with self.subTest(options=options):
                self.assertEqual(self.post(self.usage, **options), expected)
        self.assertEqual(self.post(self.bug), 400)
        self.assertEqual(self.post(self.usage, "/v1/bugs"), 400)
        self.assertEqual(self.post(b"[" * 2000 + b"]" * 2000), 400)
        self.assertEqual(self.post(b"\xff"), 400)
        exact_limit = json.dumps(self.usage).encode().ljust(65536)
        self.assertEqual(self.post(exact_limit, CONTENT_TYPE="application/json"), 200)
        self.assertEqual(self.post(exact_limit + b" "), 413)

    def test_same_id_concurrent_retries_and_conflicts(self):
        retry = dict(self.usage, devices=[MOUNT, dict(DEVICE, stages=["CONNECTED", "OPEN"])])
        with ThreadPoolExecutor(max_workers=4) as pool:
            self.assertEqual(list(pool.map(self.post, [self.usage, retry] * 4)), [200] * 8)
        self.assertEqual(self.post(dict(self.usage, version="1")), 409)
        self.assertEqual(self.post(dict(self.bug, id=self.usage["id"]), "/v1/bugs"), 409)
        self.assertEqual(self.post(dict(self.usage, id=str(uuid.uuid4()))), 200)
        rows = self.cli("summary").splitlines()
        self.assertEqual(len(rows), 4)
        self.assertTrue(all(row.split("\t")[6] == "2" for row in rows[1:]))
        selected = self.cli("summary", "--usb", "04b0:0452")
        self.assertIn("0.2.2\t35\tPTP\tMAIN\t04B0:0452\tCONNECTED\t2\tNikon Z30", selected)
        self.assertNotIn("MOUNT", selected)
        self.assertEqual(self.cli("bugs"), "")
        for excluded in (b"192.0.2.123", b"not-for-storage", b'"devices"'):
            self.assertNotIn(excluded, self.path.read_bytes())

    def test_db_failure_rolls_back_all_increments_and_receipt(self):
        with closing(server.connect(self.path)) as db:
            db.execute("""CREATE TRIGGER fail BEFORE INSERT ON usage WHEN NEW.stage='OPEN'
                          BEGIN SELECT RAISE(ABORT, 'test'); END""")
            self.assertEqual(self.post(self.usage), 503)
            self.assertEqual(db.execute("SELECT COUNT(*) FROM receipts").fetchone(), (0,))
            self.assertEqual(db.execute("SELECT COUNT(*) FROM usage").fetchone(), (0,))
            db.execute("DROP TRIGGER fail")
        self.assertEqual(self.post(self.usage), 200)

    def test_bug_listing_delete_and_retry(self):
        for _ in range(2):
            self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
        self.assertEqual(self.post(dict(self.bug, description="changed"), "/v1/bugs"), 409)
        self.assertEqual(len(self.cli("summary").splitlines()), 1)
        listing = self.cli("bugs")
        self.assertEqual(listing.count(self.bug["id"]), 1)
        self.assertNotIn("连接不上", listing)
        self.assertIn('"description":"首行\\n连接不上"', self.cli("bugs", self.bug["id"]))
        self.cli("delete", self.bug["id"])
        self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
        self.assertEqual(self.cli("bugs"), "")

    def test_expired_receipts_and_bug_content_purged_together(self):
        with patch("server.time.time", return_value=1):
            self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
            self.assertEqual(self.post(self.usage), 200)
        recent = dict(self.bug, id=str(uuid.uuid4()), devices=[])
        self.assertEqual(self.post(recent, "/v1/bugs"), 200)
        self.cli("purge")
        self.assertNotIn(self.bug["id"], self.cli("bugs"))
        self.assertIn(recent["id"], self.cli("bugs"))
        with closing(server.connect(self.path)) as db:
            self.assertEqual(db.execute("SELECT id FROM receipts").fetchall(), [(recent["id"],)])
        self.assertIn("Nikon Z30", self.cli("summary"))
        self.cli("purge", "--clear-usage")
        self.assertEqual(len(self.cli("summary").splitlines()), 1)


if __name__ == "__main__":
    unittest.main()
