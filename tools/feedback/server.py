"""Write-only feedback WSGI app and local SQLite administration."""
import argparse
import base64
from contextlib import closing
from datetime import date, timedelta
import hashlib
from http import HTTPStatus
import json
import os
from pathlib import Path
import re
import sqlite3
import time

from cryptography.exceptions import InvalidSignature, UnsupportedAlgorithm
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


MAX_BODY = 65536
MAX_DIAGNOSTICS = 32768
MAX_EVENTS = 160
# Shared by all workers, across process restarts. Leave space for receipts, indexes and cleanup.
WRITE_LIMITS = {"bugs": (90, 600), "usage": (500, 4000), "signed": (500, 4000)}
BUG_SPACE = (768 * 1024, 3 * 1024 * 1024)
MAX_COUNTERS = 80000
MAX_DAILY_ROWS = 150000
MAX_INCREMENT = 1000
MAX_INSTALL_BATCHES = 720
MAX_INSTALL_DEVICES = 48
MAX_DAILY_OPENS = 1440
MAX_DAILY_SHOTS = 86400
SIGNING_CONTEXT = b"OnStepGuider /v1/usage schema=3\n"
DAY = 86400
USAGE_DAYS = 30
EVENTS = frozenset("""
    activity settings health device camera2 usb uvc_link uvc_session uvc_sampling uvc_interrupted
    ptp_link astro_link astro_settings astro_frame toup_stream toup_brightness mount_io mount_status
    mount_link selection candidate guide tap guide_state guide_service calibration cal_step assistant
    frame_gap correction pulse auto_exposure polar_point goto_center goto_motion
""".split())
EVENT_TIME = re.compile(r"-([0-9]{1,6})ms")
EVENT_FIELD = re.compile(r"[a-zA-Z][a-zA-Z_0-9]{0,31}=[a-zA-Z0-9.,_+-]{1,96}")
RETENTION = 30 * 86400
MEDIA_TYPE = re.compile(r'application/json(?:\s*;\s*charset\s*=\s*(?:utf-8|"utf-8"))?', re.I | re.ASCII)
UUID4 = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
VERSION = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9._+-]{0,63}")
CATEGORIES = ("CAMERA", "MOUNT", "GUIDING", "CAPTURE", "POLAR", "GOTO", "CRASH", "OTHER")
USB_CAMERAS = ("UVC", "ZWO", "PLAYER_ONE", "TOUPTEK", "QHY")
MOUNTS = ("TCP", "BLE", "USB", "SPP")
COMMON_STAGES = {"OPEN", "CONNECTED", "FAILED", "LOST"}
CAMERA_STAGES = COMMON_STAGES | {"CAPTURED", "CAPTURE_FAILED"}
LIVE_METRICS = {"LIVE_RESUMED", "LIVE_RESUME_FAILED"}
METRICS = ("OPEN", "CONNECTED", "FAILED", "LOST", "CAPTURED", "CAPTURE_FAILED",
           "LIVE_RESUMED", "LIVE_RESUME_FAILED")
# Hints only. The app's NikonZ30, FrelitD5100Camera and Qhy5Protocol identify these USB pairs.
MODELS = {
    "04B0:0452": "Nikon Z30",
    "04B0:0429": "Nikon D5100",
    "04CB:02DD": "Fujifilm X-T3",
    "1618:0920": "QHY5-II/5L-II (boot)",
    "1618:0921": "QHY5-II/5L-II",
}


def require(condition):
    if not condition:
        raise ValueError()


def unique_fields(pairs):
    fields = dict(pairs)
    require(len(fields) == len(pairs))
    return fields


def validate_diagnostics(text, category):
    """Only bounded, relative-time events, separate from the user-authored description."""
    require(isinstance(text, str) and 0 < len(text) <= MAX_DIAGNOSTICS and text.isascii())
    lines = text.split("\n")
    require(len(lines) <= MAX_EVENTS)
    age = 900000
    for index, line in enumerate(lines):
        require(0 < len(line) <= 2112)
        if index == 0 and line.startswith("previous_exit "):
            require(category == "CRASH" and line in {
                "previous_exit reason=CRASH", "previous_exit reason=NATIVE",
                "previous_exit reason=ANR", "previous_exit reason=MEMORY",
            })
            continue
        tokens = line.split(" ")
        require(len(tokens) >= 3 and tokens[1] in EVENTS)
        match = EVENT_TIME.fullmatch(tokens[0])
        require(match and int(match[1]) <= age)
        age = int(match[1])
        names = set()
        for field in tokens[2:]:
            require(EVENT_FIELD.fullmatch(field))
            name = field.partition("=")[0].lower()
            require(name not in names and name not in {
                "vid", "pid", "serial", "address", "latitude", "longitude", "token", "path", "ip", "url",
            })
            names.add(name)


def device_key(device):
    return device["driver"], device["role"], device["vid"], device["pid"]


def validate_device(device, daily=False):
    values = "counts" if daily else "stages"
    require(isinstance(device, dict) and device.keys() == {"driver", "role", "vid", "pid", values})
    driver, role, vid, pid = device_key(device)
    require(type(vid) is int and type(pid) is int)
    if driver in USB_CAMERAS or driver in ("PTP", "FRELIT"):
        require(role == "MAIN" or (driver in USB_CAMERAS and role == "GUIDE"))
        require(1 <= vid <= 65535 and 0 <= pid <= 65535)
    else:
        require((driver == "CAMERA2" and role == "GUIDE") or (driver in MOUNTS and role == "MOUNT"))
        require(vid == pid == 0)
    allowed = COMMON_STAGES if role == "MOUNT" else CAMERA_STAGES
    if daily:
        if driver == "PTP" and vid == 0x04cb:
            allowed = allowed | LIVE_METRICS
        counts = device["counts"]
        require(isinstance(counts, dict) and counts and counts.keys() <= allowed)
        require(all(type(n) is int and 1 <= n <= MAX_INCREMENT for n in counts.values()))
        return
    stages = device["stages"]
    require(isinstance(stages, list) and 1 <= len(stages) <= len(allowed))
    require(all(isinstance(stage, str) and stage in allowed for stage in stages))
    require(len(stages) == len(set(stages)))
    stages.sort()


def decode_json(text):
    try:
        return json.loads(text, object_pairs_hook=unique_fields)
    except RecursionError:
        raise ValueError() from None


def verify_usage(envelope):
    """The installation is the verified key, never a caller-chosen account or device ID."""
    require(envelope.keys() == {"schema", "publicKey", "payload", "signature"})
    payload = envelope["payload"]
    require(isinstance(payload, str) and 1 <= len(payload) <= 24576 and payload.isascii())
    for name, limit in (("publicKey", 124), ("signature", 96)):
        require(isinstance(envelope[name], str) and 0 < len(envelope[name]) <= limit)
    der = base64.b64decode(envelope["publicKey"], validate=True)
    signature = base64.b64decode(envelope["signature"], validate=True)
    require(len(der) == 91 and 8 <= len(signature) <= 72)
    try:
        key = serialization.load_der_public_key(der)
        require(isinstance(key, ec.EllipticCurvePublicKey) and isinstance(key.curve, ec.SECP256R1))
        require(key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo) == der)
        key.verify(signature, SIGNING_CONTEXT + payload.encode("ascii"), ec.ECDSA(hashes.SHA256()))
    except (InvalidSignature, UnsupportedAlgorithm):
        raise ValueError() from None
    data = decode_json(payload)
    require(isinstance(data, dict) and type(data.get("schema")) is int and data["schema"] == 3)
    tag = hashlib.sha256(b"onstep-feedback/v3/" + der).hexdigest()
    return data, tag


def parse(kind, raw):
    """Validate exact fields before deriving a stable representation for retries."""
    data = decode_json(raw.decode("utf-8"))
    require(kind in ("usage", "bugs") and isinstance(data, dict))
    keys = {"schema", "id", "version", "api", "devices"}
    schema = data.get("schema")
    require(type(schema) is int and schema in ((1, 2) if kind == "bugs" else (1, 3)))
    daily = schema == 3
    if daily:
        data, tag = verify_usage(data)
        keys.add("day")
    if kind == "bugs":
        keys.update(("category", "description"))
        if schema == 2:
            keys.add("diagnostics")
    require(data.keys() == keys)
    require(type(data["api"]) is int and 21 <= data["api"] <= 99)
    require(isinstance(data["id"], str) and UUID4.fullmatch(data["id"]))
    require(isinstance(data["version"], str) and VERSION.fullmatch(data["version"]))
    if daily:
        require(type(data["day"]) is int)
        data["tag"] = tag
    if kind == "bugs":
        require(data["category"] in CATEGORIES)
        description = data["description"]
        require(isinstance(description, str) and not re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]", description))
        description.encode("utf-8")  # Reject unpaired surrogate escapes.
        data["description"] = description.strip()
        require(1 <= len(data["description"]) <= 1500)
        if schema == 2:
            validate_diagnostics(data["diagnostics"], data["category"])
    devices = data["devices"]
    require(isinstance(devices, list) and len(devices) <= 48 and (devices or kind == "bugs" or daily))
    for device in devices:
        validate_device(device, daily)
    require(len(set(map(device_key, devices))) == len(devices))
    devices.sort(key=device_key)
    return data


def connect(path):
    db = sqlite3.connect(path, timeout=2.0)
    # Bound growth even if a client submits many distinct model IDs.
    page_size = db.execute("PRAGMA page_size").fetchone()[0]
    db.execute(f"PRAGMA max_page_count = {256 * 1024 * 1024 // page_size}")
    db.execute("PRAGMA foreign_keys = ON")
    db.execute("PRAGMA secure_delete = ON")
    return db


def initialize(path):
    try:
        Path(path).touch(mode=0o600, exist_ok=False)
    except FileExistsError:
        pass
    with closing(connect(path)) as db:
        db.executescript("""
            CREATE TABLE IF NOT EXISTS receipts(
                id TEXT PRIMARY KEY, digest BLOB NOT NULL, received INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS expiry ON receipts(received);
            CREATE TABLE IF NOT EXISTS write_budget(
                kind TEXT, minute INTEGER, requests INTEGER NOT NULL, space INTEGER NOT NULL,
                PRIMARY KEY(kind, minute)
            ) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS bugs(
                id TEXT PRIMARY KEY REFERENCES receipts(id) ON DELETE CASCADE, report TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS usage(
                version TEXT, api INTEGER, driver TEXT, role TEXT, vid INTEGER, pid INTEGER,
                stage TEXT, total INTEGER NOT NULL,
                PRIMARY KEY(version, api, driver, role, vid, pid, stage)
            ) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS activity(
                day INTEGER, tag BLOB, version TEXT, api INTEGER, batches INTEGER,
                PRIMARY KEY(day, tag, version, api)
            ) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS daily_devices(
                day INTEGER, tag BLOB, version TEXT, api INTEGER,
                driver TEXT, role TEXT, vid INTEGER, pid INTEGER,
                opened INTEGER, connected INTEGER, failed INTEGER, lost INTEGER,
                captured INTEGER, capture_failed INTEGER, live_resumed INTEGER, live_resume_failed INTEGER,
                PRIMARY KEY(day, tag, version, api, driver, role, vid, pid),
                FOREIGN KEY(day, tag, version, api) REFERENCES activity ON DELETE CASCADE
            ) WITHOUT ROWID;
        """)


class WriteLimited(Exception):
    pass


def reserve(db, kind, now, length):
    """Rolling hourly/daily quotas for *new* IDs. Counters have no client identifiers."""
    minute = now // 60
    db.execute("DELETE FROM write_budget WHERE minute<=?", (minute - 1440,))
    requests, space, recent, recent_space = db.execute("""
        SELECT total(requests), total(space), total(CASE WHEN minute>? THEN requests END),
               total(CASE WHEN minute>? THEN space END)
        FROM write_budget WHERE kind=?
    """, (minute - 60, minute - 60, kind)).fetchone()
    hour, day = WRITE_LIMITS[kind]
    if recent >= hour or requests >= day:
        raise WriteLimited
    charge = 0
    if kind == "bugs":
        # Round up to a SQLite page so even tiny reports consume a finite budget.
        charge = ((length + 4095) // 4096) * 4096
        if recent_space + charge > BUG_SPACE[0] or space + charge > BUG_SPACE[1]:
            raise WriteLimited
    db.execute("""
        INSERT INTO write_budget VALUES (?, ?, 1, ?)
        ON CONFLICT(kind, minute) DO UPDATE SET requests=requests+1, space=space+excluded.space
    """, (kind, minute, charge))


def day_at(now):
    """Match the Android client's UTC+8 day even if the container uses UTC."""
    return (now + 8 * 3600) // DAY


def record_daily(db, data):
    # The receipt digest includes the verified tag but excludes the randomized ECDSA signature.
    tag = bytes.fromhex(data["tag"])
    activity = data["day"], tag, data["version"], data["api"]
    db.execute("""INSERT INTO activity VALUES (?, ?, ?, ?, 1)
                  ON CONFLICT DO UPDATE SET batches=batches+1""", activity)
    db.executemany("""
        INSERT INTO daily_devices VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT DO UPDATE SET
            opened=opened+excluded.opened, connected=connected+excluded.connected,
            failed=failed+excluded.failed, lost=lost+excluded.lost,
            captured=captured+excluded.captured, capture_failed=capture_failed+excluded.capture_failed,
            live_resumed=live_resumed+excluded.live_resumed,
            live_resume_failed=live_resume_failed+excluded.live_resume_failed
        """, ((*activity, *device_key(device), *(device["counts"].get(m, 0) for m in METRICS))
              for device in data["devices"]))
    batches = db.execute("SELECT sum(batches) FROM activity WHERE day=? AND tag=?", activity[:2]).fetchone()[0]
    # A batch can finish an attempt sent earlier. Check totals *after* merging, in the same transaction.
    devices, opens, shots, invalid = db.execute("""
        SELECT count(*), coalesce(sum(opened),0), coalesce(sum(captured+capture_failed),0),
               max(connected + failed > opened OR lost > connected + 1)
        FROM daily_devices WHERE day=? AND tag=?""", activity[:2]).fetchone()
    require(not invalid and opens <= MAX_DAILY_OPENS and shots <= MAX_DAILY_SHOTS)
    if batches > MAX_INSTALL_BATCHES or devices > MAX_INSTALL_DEVICES:
        raise WriteLimited()
    rows = db.execute("SELECT (SELECT count(*) FROM activity) + (SELECT count(*) FROM daily_devices)").fetchone()[0]
    if rows > MAX_DAILY_ROWS:
        raise WriteLimited()


def record(path, kind, data):
    body = json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    digest = hashlib.sha256(body.encode("utf-8")).digest()
    with closing(connect(path)) as db, db:
        # Serialize the id check and all increments, including across WSGI workers.
        db.execute("BEGIN IMMEDIATE")
        old = db.execute("SELECT digest FROM receipts WHERE id=?", (data["id"],)).fetchone()
        if old:
            return old[0] == digest
        now = int(time.time())
        if data["schema"] == 3:
            # Check new data after the retry lookup so a previously accepted receipt stays valid.
            require(day_at(now) - 7 <= data["day"] <= day_at(now))
        reserve(db, "signed" if data["schema"] == 3 else kind, now, len(body.encode("utf-8")))
        db.execute("INSERT INTO receipts VALUES (?, ?, ?)", (data["id"], digest, now))
        if kind == "bugs":
            db.execute("INSERT INTO bugs VALUES (?, ?)", (data["id"], body))
        elif data["schema"] == 3:
            record_daily(db, data)
        else:
            db.executemany("""
                INSERT INTO usage VALUES (?, ?, ?, ?, ?, ?, ?, 1)
                ON CONFLICT DO UPDATE SET total=total+1
            """, ((data["version"], data["api"], *device_key(device), stage)
                  for device in data["devices"] for stage in device["stages"]))
            if db.execute("SELECT count(*) FROM usage").fetchone()[0] > MAX_COUNTERS:
                raise WriteLimited
    return True


def create_app(path=None):
    path = path or os.environ["FEEDBACK_DB"]
    initialize(path)

    def application(env, start_response):
        def reply(status, result=None):
            body = json.dumps(result or {}, separators=(",", ":")).encode("ascii")
            headers = [("Content-Type", "application/json"), ("Content-Length", str(len(body))),
                       ("Cache-Control", "no-store")]
            if status == 405:
                headers.append(("Allow", "POST"))
            if status == 429:
                headers.append(("Retry-After", "60"))
            start_response(f"{status} {HTTPStatus(status).phrase}", headers)
            return [body]

        route = env.get("PATH_INFO")
        if route not in ("/v1/usage", "/v1/bugs"):
            return reply(404)
        if env.get("REQUEST_METHOD") != "POST":
            return reply(405)
        if env.get("QUERY_STRING"):
            return reply(400)
        if env.get("HTTP_CONTENT_ENCODING") or not MEDIA_TYPE.fullmatch(env.get("CONTENT_TYPE", "").strip()):
            return reply(415)
        length = env.get("CONTENT_LENGTH", "")
        if not length:
            return reply(411)
        if not re.fullmatch("[0-9]+", length):
            return reply(400)
        length = length.lstrip("0") or "0"
        if len(length) > 5 or int(length) > MAX_BODY:
            return reply(413)
        kind = route.split("/")[-1]
        try:
            raw = env["wsgi.input"].read(int(length))
            require(len(raw) == int(length))
            data = parse(kind, raw)
        except (ValueError, OSError):
            return reply(400)
        try:
            if not record(path, kind, data):
                return reply(409)
        except WriteLimited:
            return reply(429)
        except ValueError:
            return reply(400)
        except sqlite3.Error:
            return reply(503)
        return reply(200, {"id": data["id"]})

    return application


def serve(path, port):
    from wsgiref.simple_server import WSGIRequestHandler, make_server

    class QuietHandler(WSGIRequestHandler):
        def log_message(self, *args):
            pass

    with make_server("127.0.0.1", port, create_app(path), handler_class=QuietHandler) as httpd:
        print(f"Local test only: http://127.0.0.1:{httpd.server_port}", flush=True)
        httpd.serve_forever()


def stats(db, today, days=30, version=None, usb=None):
    """Local-only aggregate report. Only verified schema 3 data belongs in this view."""
    def day_name(day):
        return (date(1970, 1, 1) + timedelta(days=day)).isoformat()

    def output(*fields):
        print(*fields, sep="\t")

    where = "day BETWEEN ? AND ? AND (? IS NULL OR version=?)"
    params = (today - days + 1, today, version, version)
    output("period_utc+8", day_name(params[0]), day_name(today), "version", version or "all")
    active = db.execute("""
        SELECT count(DISTINCT CASE WHEN day=? THEN tag END),
               count(DISTINCT CASE WHEN day>=? THEN tag END), count(DISTINCT tag)
        FROM activity WHERE """ + where, (today, today - 6, today - 29, *params[1:])).fetchone()
    output("active_installs", "today", active[0], "7d", active[1], "30d", active[2])
    for column in ("day", "version", "api"):
        output(column, "active_installs")
        for value, total in db.execute(f"""
                SELECT {column}, count(DISTINCT tag) FROM activity WHERE {where}
                GROUP BY 1 ORDER BY 1 DESC""", params):
            output(day_name(value) if column == "day" else value, total)
    output("role", "driver", "VID:PID", "installs", "connected_installs", "failed_installs", "lost_installs",
           "attempts", "connected", "failed", "success_known", "lost", "captured", "capture_failed",
           "live_resumed", "live_resume_failed", "model_hint")
    for row in db.execute(f"""
            SELECT role, driver, printf('%04X:%04X', vid, pid), count(DISTINCT tag),
                   count(DISTINCT CASE WHEN connected>0 THEN tag END),
                   count(DISTINCT CASE WHEN failed>0 THEN tag END),
                   count(DISTINCT CASE WHEN lost>0 THEN tag END),
                   sum(opened), sum(connected), sum(failed), sum(lost), sum(captured), sum(capture_failed),
                   sum(live_resumed), sum(live_resume_failed)
            FROM daily_devices WHERE {where} GROUP BY role, driver, vid, pid ORDER BY 4 DESC, 1, 2, 3""", params):
        if usb and usb != row[2]:
            continue
        connected, failed = row[8:10]
        known = connected + failed
        rate = f"{connected / known:.1%}" if known else "-"
        output(*row[:10], rate, *row[10:], MODELS.get(row[2], "-"))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", default=os.getenv("FEEDBACK_DB", Path(__file__).with_name("feedback.sqlite3")))
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("serve").add_argument("--port", type=int, default=18764)
    commands.add_parser("init")
    commands.add_parser("summary").add_argument("--usb", metavar="VID:PID", type=str.upper)
    report = commands.add_parser("stats", help="Signed usage, unique installations and connection results")
    report.add_argument("--days", type=int, choices=range(1, USAGE_DAYS + 1), default=USAGE_DAYS, metavar="1..30")
    report.add_argument("--version")
    report.add_argument("--usb", metavar="VID:PID", type=str.upper)
    commands.add_parser("bugs").add_argument("id", nargs="?")
    commands.add_parser("delete").add_argument("id")
    commands.add_parser("purge").add_argument("--clear-usage", action="store_true")
    args = parser.parse_args(argv)
    if args.command == "serve":
        return serve(args.db, args.port)
    if args.command == "init":
        return initialize(args.db)
    if not Path(args.db).is_file():
        parser.error("Database missing, run init first")

    with closing(connect(args.db)) as db, db:
        if args.command == "stats":
            db.execute("BEGIN")
            stats(db, day_at(int(time.time())), args.days, args.version, args.usb)
        elif args.command == "summary":
            print("version\tapi\tdriver\trole\tVID:PID\tstage\ttotal\tmodel_hint")
            for version, api, driver, role, vid, pid, stage, count in db.execute(
                    "SELECT * FROM usage ORDER BY 1,2,3,4,5,6,7"):
                usb = f"{vid:04X}:{pid:04X}"
                if not args.usb or args.usb == usb:
                    print(version, api, driver, role, usb, stage, count, MODELS.get(usb, "-"), sep="\t")
        elif args.command == "bugs":
            for received, report in db.execute("""
                    SELECT datetime(received, 'unixepoch'), report FROM bugs JOIN receipts USING(id)
                    WHERE (? IS NULL OR id=?) ORDER BY received DESC
                    """, (args.id, args.id)):
                data = json.loads(report)
                if args.id:
                    print(received, report)
                else:
                    print(received, data["id"], data["category"], data["version"], data["api"], sep="\t")
        elif args.command == "delete":
            # Keep the receipt so a delayed retry cannot restore a deleted bug.
            print("Deleted bugs:", db.execute("DELETE FROM bugs WHERE id=?", (args.id,)).rowcount)
        elif args.command == "purge":
            now = int(time.time())
            deleted = db.execute("DELETE FROM receipts WHERE received <= ?", (now - RETENTION,))
            print("Expired receipts (also removes associated bugs):", deleted.rowcount)
            cutoff = day_at(now) - USAGE_DAYS
            expired = db.execute("DELETE FROM activity WHERE day<=? OR ?", (cutoff, args.clear_usage))
            print("Deleted activity rows (also removes daily devices):", expired.rowcount)
            if args.clear_usage:
                print("Deleted counters:", db.execute("DELETE FROM usage").rowcount)


if __name__ == "__main__":
    main()
