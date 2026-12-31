import json
import unittest

import server


ID = "12345678-9abc-4def-89ab-0123456789ab"
CAMERA = dict(driver="UVC", role="GUIDE", vid=1, pid=0, stages=["OPEN"])
MOUNT = dict(driver="TCP", role="MOUNT", vid=0, pid=0, stages=["CONNECTED"])
USAGE = dict(schema=1, id=ID, version="0.2.2", api=35, devices=[CAMERA])
BUG = dict(USAGE, devices=[], category="CAMERA", description="连接失败")


def parse(kind, body):
    return server.parse(kind, json.dumps(body).encode())


class ValidationTests(unittest.TestCase):
    def reject_fields(self, kind, body, **cases):
        for key, values in cases.items():
            for value in values:
                with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                    parse(kind, {**body, key: value})

    def test_common_fields(self):
        for api, version in [(21, "A"), (99, "v1._+-" + "a" * 58)]:
            self.assertEqual(parse("usage", dict(USAGE, api=api, version=version))["id"], ID)
        self.reject_fields(
            "usage", USAGE, schema=[True, 1.0, 2, "1"], api=[20, 100, 35.0, "35"],
            id=[None, ID.upper(), ID.replace("-", ""), ID.replace("-4", "-1"), ID.replace("-8", "-0")],
            version=["", None, "-test", "版", "1/a", "2\n", "v" * 65], description=["unexpected"],
        )
        for kind, body in [("usage", USAGE), ("bugs", BUG)]:
            for key in body:
                with self.subTest(kind=kind, key=key), self.assertRaises(ValueError):
                    parse(kind, {k: v for k, v in body.items() if k != key})

    def test_bug(self):
        for category in "CAMERA MOUNT GUIDING CAPTURE POLAR GOTO CRASH OTHER".split():
            result = parse("bugs", dict(BUG, category=category, description="  首行\n次行\t失败  "))
            self.assertEqual(result["description"], "首行\n次行\t失败")
        parse("bugs", dict(BUG, devices=[MOUNT], description="测" * 1500))
        self.reject_fields("bugs", BUG, category=["camera", "UNKNOWN", []], logs=["unexpected"],
                           description=[None, "", " \t\n", "a\0b", "\x1b[0m", "\udfff", "测" * 1501], devices=[None])

    def test_diagnostics_only_on_explicit_v2_reports_with_bounded_chronological_events(self):
        event = "-0ms guide seq=5 status=lost reason=no_stars snr=2.1"
        report = dict(BUG, schema=2, diagnostics=event)
        self.assertEqual(parse("bugs", report), report)
        parse("bugs", dict(report, diagnostics="\n".join([event] * 160)))
        parse("bugs", dict(report, category="CRASH", diagnostics="previous_exit reason=ANR\n" + event))
        self.reject_fields("usage", USAGE, diagnostics=[event])
        self.reject_fields("bugs", BUG, diagnostics=[event], schema=[2])
        self.reject_fields("bugs", report, schema=[1, 2.0, 3], diagnostics=[
            None, [], "", "previous_exit reason=ANR", "-1ms unknown state=OK",
            "-1ms guide serial=private", "-1ms guide vid=1111", "-1ms guide seq=42 seq=43",
            event + "\n-7ms guide seq=1", "-900001ms guide seq=1", event + "\n", event + "\x1b",
            event + " x=位置", "\n".join([event] * 161),
            "\n".join([event + " a=" + "1" * 90 + " b=" + "2" * 90] * 150),
        ])

    def test_valid_devices(self):
        devices = [dict(CAMERA, driver=driver, role=role, vid=65535, pid=65535,
                        stages="OPEN CONNECTED FAILED LOST CAPTURED CAPTURE_FAILED".split())
                   for driver in "UVC ZWO PLAYER_ONE TOUPTEK QHY".split() for role in ("GUIDE", "MAIN")]
        devices.extend(dict(CAMERA, driver=d, role="MAIN") for d in ("PTP", "FRELIT"))
        devices.extend(dict(MOUNT, driver=d) for d in ("TCP", "BLE", "USB", "SPP"))
        devices.append(dict(CAMERA, driver="CAMERA2", vid=0))
        self.assertEqual(len(parse("usage", dict(USAGE, devices=devices))["devices"]), len(devices))
        parse("usage", dict(USAGE, devices=[dict(CAMERA, pid=i) for i in range(48)]))

    def test_invalid_devices(self):
        self.reject_fields("usage", USAGE, devices=[
            [], {}, [None], [dict(CAMERA, pid=i) for i in range(49)],
            [CAMERA, dict(CAMERA, stages=["FAILED"])], [dict(CAMERA, serial="unexpected")],
            [dict(driver="UVC", role="GUIDE", vid=1, pid=1)],
        ])
        for key, values in dict(
            driver=["PTP", "FRELIT", "BLE", "CAMERA2", "other", []], role=["MOUNT", "guide"],
            vid=[0, -1, 65536, True, "1"], pid=[-1, 65536, False, 0.0],
            stages=[[], "OPEN", ["OPEN", "OPEN"], ["OPEN", "UNKNOWN"], [[]]],
        ).items():
            self.reject_fields("usage", USAGE, devices=[[{**CAMERA, key: v}] for v in values])
        self.reject_fields("bugs", BUG, devices=[
            [dict(MOUNT, vid=1)], [dict(MOUNT, pid=1)], [dict(MOUNT, role="MAIN")],
            [dict(MOUNT, stages=["CAPTURED"])], [dict(MOUNT, stages=["CAPTURE_FAILED"])],
            [dict(CAMERA, driver="CAMERA2", role="MAIN", vid=0)],
        ])

    def test_malformed_or_ambiguous_json(self):
        raw = json.dumps(USAGE).encode()
        for body in [b"null", b"[]", raw[:-1], raw + b"{}", raw.replace(b"UVC", b"\xff"),
                     raw.replace(b'"api":', b'"api": 21, "api":'),
                     raw.replace(b'"pid":', b'"pid": 1, "pid":')]:
            with self.subTest(body=body), self.assertRaises(ValueError):
                server.parse("usage", body)
