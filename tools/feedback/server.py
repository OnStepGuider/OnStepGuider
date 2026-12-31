"""Write-only feedback WSGI app and local SQLite administration."""
import argparse
from contextlib import closing
import hashlib
from http import HTTPStatus
import json
import os
from pathlib import Path
import re
import sqlite3
import time


MAX_BODY = 65536
RETENTION = 30 * 86400
MEDIA_TYPE = re.compile(r'application/json(?:\s*;\s*charset\s*=\s*(?:utf-8|"utf-8"))?', re.I | re.ASCII)
UUID4 = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
VERSION = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9._+-]{0,63}")
CATEGORIES = ("CAMERA", "MOUNT", "GUIDING", "CAPTURE", "POLAR", "GOTO", "CRASH", "OTHER")
USB_CAMERAS = ("UVC", "ZWO", "PLAYER_ONE", "TOUPTEK", "QHY")
MOUNTS = ("TCP", "BLE", "USB", "SPP")
COMMON_STAGES = {"OPEN", "CONNECTED", "FAILED", "LOST"}
CAMERA_STAGES = COMMON_STAGES | {"CAPTURED", "CAPTURE_FAILED"}
# Hints only. The app's NikonZ30, FrelitD5100Camera and Qhy5Protocol identify these USB pairs.
MODELS = {
    "04B0:0452": "Nikon Z30",
    "04B0:0429": "Nikon D5100",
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


def device_key(device):
    return device["driver"], device["role"], device["vid"], device["pid"]


def validate_device(device):
    require(isinstance(device, dict) and device.keys() == {"driver", "role", "vid", "pid", "stages"})
    driver, role, vid, pid = device_key(device)
    require(type(vid) is int and type(pid) is int)
    if driver in USB_CAMERAS or driver in ("PTP", "FRELIT"):
        require(role == "MAIN" or (driver in USB_CAMERAS and role == "GUIDE"))
        require(1 <= vid <= 65535 and 0 <= pid <= 65535)
    else:
        require((driver == "CAMERA2" and role == "GUIDE") or (driver in MOUNTS and role == "MOUNT"))
        require(vid == pid == 0)
    stages = device["stages"]
    allowed = COMMON_STAGES if role == "MOUNT" else CAMERA_STAGES
    require(isinstance(stages, list) and 1 <= len(stages) <= len(allowed))
    require(all(isinstance(stage, str) and stage in allowed for stage in stages))
    require(len(stages) == len(set(stages)))
    stages.sort()


def parse(kind, raw):
    """Validate exact fields before deriving a stable representation for retries."""
    try:
        data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
    except RecursionError:
        raise ValueError() from None
    require(kind in ("usage", "bugs") and isinstance(data, dict))
    keys = {"schema", "id", "version", "api", "devices"}
    if kind == "bugs":
        keys.update(("category", "description"))
    require(data.keys() == keys)
    require(type(data["schema"]) is int and data["schema"] == 1)
    require(type(data["api"]) is int and 21 <= data["api"] <= 99)
    require(isinstance(data["id"], str) and UUID4.fullmatch(data["id"]))
    require(isinstance(data["version"], str) and VERSION.fullmatch(data["version"]))
    if kind == "bugs":
        require(data["category"] in CATEGORIES)
        description = data["description"]
        require(isinstance(description, str) and not re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]", description))
        description.encode("utf-8")  # Reject unpaired surrogate escapes.
        data["description"] = description.strip()
        require(1 <= len(data["description"]) <= 1500)
    devices = data["devices"]
    require(isinstance(devices, list) and len(devices) <= 48 and (devices or kind == "bugs"))
    for device in devices:
        validate_device(device)
    require(len(set(map(device_key, devices))) == len(devices))
    devices.sort(key=device_key)
    return data


def connect(path):
    db = sqlite3.connect(path)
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
            CREATE TABLE IF NOT EXISTS bugs(
                id TEXT PRIMARY KEY REFERENCES receipts(id) ON DELETE CASCADE, report TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS usage(
                version TEXT, api INTEGER, driver TEXT, role TEXT, vid INTEGER, pid INTEGER,
                stage TEXT, total INTEGER NOT NULL,
                PRIMARY KEY(version, api, driver, role, vid, pid, stage)
            ) WITHOUT ROWID;
        """)


def record(path, kind, data):
    body = json.dumps(data, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    digest = hashlib.sha256(body.encode("utf-8")).digest()
    with closing(connect(path)) as db, db:
        # Serialize the id check and all increments, including across WSGI workers.
        db.execute("BEGIN IMMEDIATE")
        old = db.execute("SELECT digest FROM receipts WHERE id=?", (data["id"],)).fetchone()
        if old:
            return old[0] == digest
        db.execute("INSERT INTO receipts VALUES (?, ?, ?)", (data["id"], digest, int(time.time())))
        if kind == "bugs":
            db.execute("INSERT INTO bugs VALUES (?, ?)", (data["id"], body))
        else:
            db.executemany("""
                INSERT INTO usage VALUES (?, ?, ?, ?, ?, ?, ?, 1)
                ON CONFLICT DO UPDATE SET total=total+1
            """, ((data["version"], data["api"], *device_key(device), stage)
                  for device in data["devices"] for stage in device["stages"]))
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


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", default=os.getenv("FEEDBACK_DB", Path(__file__).with_name("feedback.sqlite3")))
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("serve").add_argument("--port", type=int, default=18764)
    commands.add_parser("init")
    commands.add_parser("summary").add_argument("--usb", metavar="VID:PID", type=str.upper)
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
        if args.command == "summary":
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
            deleted = db.execute("DELETE FROM receipts WHERE received <= ?", (int(time.time()) - RETENTION,))
            print("Expired receipts (also removes associated bugs):", deleted.rowcount)
            if args.clear_usage:
                print("Deleted counters:", db.execute("DELETE FROM usage").rowcount)


if __name__ == "__main__":
    main()
