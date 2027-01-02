"""Offline WSGI, SQLite and administrator CLI checks."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stdout
import base64
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import uuid

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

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
        expected = {}
        if statuses == [200]:
            parsed = json.loads(raw)
            expected = {"id": (json.loads(parsed["payload"]) if parsed["schema"] == 3 else parsed)["id"]}
        self.assertEqual(json.loads(body), expected)
        return statuses[0]

    def signed(self, key, devices=None, **params):
        if devices is None:
            devices = [dict(driver="PTP", role="MAIN", vid=0x04cb, pid=0x02dd,
                            counts={"OPEN": 2, "CONNECTED": 1, "FAILED": 1, "LIVE_RESUMED": 1})]
        payload = dict(schema=3, id=str(uuid.uuid4()), version="0.2.8", api=35,
                       day=server.day_at(int(server.time.time())), devices=devices)
        payload.update(params)
        text = json.dumps(payload, separators=(",", ":"))
        der = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        signature = key.sign(b"OnStepGuider /v1/usage schema=3\n" + text.encode(), ec.ECDSA(hashes.SHA256()))
        return dict(schema=3, payload=text, publicKey=base64.b64encode(der).decode(),
                    signature=base64.b64encode(signature).decode())

    def test_signed_activity_deduplicates_across_restart_versions_and_days(self):
        key = ec.generate_private_key(ec.SECP256R1())
        other = ec.generate_private_key(ec.SECP256R1())
        today = server.day_at(int(server.time.time()))
        first = self.signed(key, day=today - 1)
        same_id = json.loads(first["payload"])["id"]
        again = self.signed(key, day=today - 1, id=same_id)
        with ThreadPoolExecutor(max_workers=3) as pool:
            self.assertEqual(list(pool.map(self.post, [first, first, again])), [200] * 3)
        self.app = server.create_app(self.path)
        self.assertEqual(self.post(self.signed(other, day=today - 1, id=same_id)), 409)
        self.assertEqual(self.post(self.signed(key, id=same_id)), 409)
        self.assertEqual(self.post(self.signed(key, version="0.2.9", api=36)), 200)
        self.assertEqual(self.post(self.signed(key, devices=[])), 200)
        self.assertEqual(self.post(self.signed(other, devices=[], day=today - 7)), 200)
        self.assertEqual(self.post(self.usage), 200)
        self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
        stats = self.cli("stats")
        self.assertIn("active_installs\ttoday\t1\t7d\t1\t30d\t2", stats)
        self.assertIn("MAIN\tPTP\t04CB:02DD\t1\t1\t1\t0\t4\t2\t2\t50.0%\t0\t0\t0\t2\t0\tFujifilm X-T3", stats)
        self.assertIn("04CB:02DD\t1\t1\t1\t0\t2\t1\t1\t50.0%", self.cli("stats", "--days", "1"))
        self.assertNotIn("04CB:02DD", self.cli("stats", "--usb", "04b0:0452"))
        self.assertNotIn("04B0:0452", stats)
        self.assertNotIn("04CB:02DD", self.cli("summary"))
        self.assertIn("today\t1\t7d\t1\t30d\t1", self.cli("stats", "--version", "0.2.9"))
        for field in ("publicKey", "payload", "signature"):
            self.assertNotIn(first[field].encode(), self.path.read_bytes())
            self.assertNotIn(first[field], stats)
        self.assertNotIn(server.parse("usage", json.dumps(first).encode())["tag"], stats)

    def test_signature_required_and_strictly_bound_to_install_and_contents(self):
        key = ec.generate_private_key(ec.SECP256R1())
        first = self.signed(key)
        other = self.signed(ec.generate_private_key(ec.SECP256R1()))
        for invalid in (json.loads(first["payload"]), dict(first, payload=first["payload"].replace("0.2.8", "0.3.0")),
                        dict(first, publicKey=other["publicKey"]), dict(first, signature=other["signature"]),
                        dict(first, publicKey="!"), dict(first, signature="A" * 1024), dict(first, signature=False),
                        dict(first, schema=3.0), dict(first, install="fake"), self.signed(key, schema=1),
                        self.signed(key, tag="forged"), self.signed(key, install=str(uuid.uuid4())),
                        self.signed(key, day=True), self.signed(key, devices=[DEVICE]), self.signed(key, devices=[{}]),
                        self.signed(ec.generate_private_key(ec.SECP384R1()))):
            self.assertEqual(self.post(invalid), 400)
        self.assertEqual(self.post(first, "/v1/bugs"), 400)
        self.assertEqual(self.post(dict(self.bug, publicKey=first["publicKey"]), "/v1/bugs"), 400)
        self.assertEqual(self.post(first), 200)

    def test_split_outcomes_have_to_match_an_open_and_unsigned_data_cannot_supply_it(self):
        key = ec.generate_private_key(ec.SECP256R1())
        def batch(**counts):
            return self.signed(key, devices=[dict(driver="PTP", role="MAIN", vid=0x04b0, pid=0x0452, counts=counts)])
        self.assertEqual(self.post(self.usage), 200)
        self.assertEqual(self.post(batch(CONNECTED=1)), 400)
        self.assertEqual(self.post(batch(OPEN=1)), 200)
        self.assertEqual(self.post(batch(FAILED=1)), 200)
        self.assertEqual(self.post(batch(CONNECTED=1)), 400)
        with patch.object(server, "MAX_DAILY_OPENS", 1):
            self.assertEqual(self.post(batch(OPEN=1)), 400)
        self.assertIn("04B0:0452\t1\t0\t1\t0\t1\t0\t1\t0.0%", self.cli("stats"))

    def test_daily_limits_failed_attempts_and_expiration_are_transactional(self):
        key = ec.generate_private_key(ec.SECP256R1())
        mount = dict(driver="TCP", role="MOUNT", vid=0, pid=0, counts={"OPEN": 1})
        today = server.day_at(int(server.time.time()))
        for day in (today + 1, today - 8):
            self.assertEqual(self.post(self.signed(key, day=day)), 400)
        for counts in ({}, {"OPEN": -1}, {"OPEN": True}, {"OPEN": 1001}, {"OPEN": 1.0}, {"CAPTURED": 1},
                       {"serial": 1}, {"LIVE_RESUMED": 1}, {"LOST": "2"}):
            self.assertEqual(self.post(self.signed(key, devices=[dict(mount, counts=counts)])), 400)
        self.assertEqual(self.post(self.signed(key, devices=[mount, mount])), 400)
        first = self.signed(key, devices=[mount], day=today - 7)
        with patch.object(server, "MAX_DAILY_ROWS", 1):
            self.assertEqual(self.post(first), 429)
        self.assertEqual(self.post(first), 200)
        self.assertIn("TCP\t0000:0000\t1\t0\t0\t0\t1\t0\t0\t-", self.cli("stats"))
        with patch.object(server, "MAX_INSTALL_BATCHES", 1):
            self.assertEqual(self.post(first), 200)
            self.assertEqual(self.post(self.signed(key, version="new", day=today - 7)), 429)
        with patch.object(server, "MAX_INSTALL_DEVICES", 1):
            self.assertEqual(self.post(self.signed(key, day=today - 7)), 429)
        with patch("server.time.time", return_value=(today + 23) * server.DAY):
            self.assertEqual(self.post(first), 200)  # Old receipt still valid.
            self.cli("purge")
        with closing(server.connect(self.path)) as db:
            for table in ("activity", "daily_devices"):
                self.assertEqual(db.execute(f"SELECT count(*) FROM {table}").fetchone()[0], 0)
        self.assertEqual(self.post(self.signed(key)), 200)
        self.cli("purge", "--clear-usage")
        self.assertNotIn("04CB:02DD", self.cli("stats"))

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

    def test_diagnostic_preview_stays_in_bug_report_and_retries_do_not_duplicate_it(self):
        body = "试拍失败" * 375
        events = "-4000ms activity visible=true\n-1000ms ptp_link state=CAPTURE_FAILED failures=2"
        report = dict(self.bug, schema=2, description=body, diagnostics=events, category="CAPTURE", devices=[])
        self.assertEqual(self.post(report, "/v1/bugs"), 200)
        self.assertEqual(self.post(report, "/v1/bugs"), 200)
        self.assertEqual(self.cli("bugs").count(report["id"]), 1)
        # The CLI prefixes the JSON with a UTC date and time.
        saved = self.cli("bugs", report["id"]).split(" ", 2)[2]
        self.assertEqual(json.loads(saved), report)
        self.assertNotIn("CAPTURE_FAILED", self.cli("bugs"))
        self.assertEqual(self.post(dict(report, diagnostics="-0ms activity visible=false"), "/v1/bugs"), 409)
        self.assertEqual(self.post(dict(report, log=body), "/v1/bugs"), 400)
        self.assertEqual(self.post(report), 400)
        self.assertEqual(len(self.cli("summary").splitlines()), 1)

    def test_write_limits_survive_restart_allow_same_id_and_do_not_cross_routes(self):
        later = dict(self.bug, id=str(uuid.uuid4()))
        third = dict(self.bug, id=str(uuid.uuid4()))
        with patch.dict(server.WRITE_LIMITS, bugs=(1, 2)), patch("server.time.time") as clock:
            clock.return_value = 100000
            self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
            self.app = server.create_app(self.path)
            self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
            self.assertEqual(self.post(dict(self.bug, description="changed"), "/v1/bugs"), 409)
            self.assertEqual(self.post(later, "/v1/bugs", REMOTE_ADDR="198.51.100.2"), 429)
            self.assertEqual(self.post(self.usage), 200)
            clock.return_value += 3600
            self.assertEqual(self.post(later, "/v1/bugs"), 200)
            clock.return_value += 3600
            self.assertEqual(self.post(third, "/v1/bugs"), 429)
            clock.return_value = 100000 + 86400
            self.assertEqual(self.post(third, "/v1/bugs"), 200)

    def test_budgeted_bytes_and_usage_dimensions_roll_back_on_rejection(self):
        large = dict(self.bug, description="测" * 1500)
        with patch.object(server, "BUG_SPACE", (4096, 8192)):
            self.assertEqual(self.post(large, "/v1/bugs"), 429)
            self.assertEqual(self.post(self.bug, "/v1/bugs"), 200)
        with patch.object(server, "MAX_COUNTERS", 1):
            self.assertEqual(self.post(self.usage), 429)
            self.assertEqual(self.post(dict(self.usage, devices=[MOUNT])), 200)
            self.assertEqual(self.post(dict(self.usage, id=str(uuid.uuid4()), devices=[MOUNT])), 200)
        with closing(server.connect(self.path)) as db:
            self.assertEqual(db.execute("SELECT count(*) FROM receipts").fetchone(), (3,))
            self.assertEqual(db.execute("SELECT sum(requests) FROM write_budget").fetchone(), (3,))
            self.assertEqual(db.execute("SELECT sum(total) FROM usage").fetchone(), (2,))

    def test_simultaneous_unique_reports_cannot_overrun_shared_budget(self):
        reports = [dict(self.bug, id=str(uuid.uuid4())) for _ in range(6)]
        with patch.dict(server.WRITE_LIMITS, bugs=(2, 2)), ThreadPoolExecutor(max_workers=3) as pool:
            result = list(pool.map(lambda data: self.post(data, "/v1/bugs"), reports))
        self.assertEqual(sorted(result), [200, 200, 429, 429, 429, 429])
        self.assertEqual(len(self.cli("bugs").splitlines()), 2)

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
