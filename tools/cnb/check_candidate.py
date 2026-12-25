"""Check the unsigned input and the signed output on the isolated signing runner."""
import argparse
import os
from pathlib import Path
import subprocess

from retry import check_certificate, check_identity
from versioning import channel_for, project_versions


def verify(apk, signed):
    if apk.is_symlink() or not apk.is_file() or not 0 < apk.stat().st_size <= 512 * 1024 * 1024:
        raise ValueError("Missing or invalid APK")
    tag = os.environ["TAG"]
    channel = channel_for(tag, os.getenv("STABLE_ZERO") == "true")
    if channel != os.environ["CHANNEL"]:
        raise ValueError("Release channel mismatch")
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"

    def inspect(tool, *args):
        return subprocess.check_output([tools / tool, *args, apk], encoding="utf-8")

    code = check_identity(tag, channel, inspect("aapt", "dump", "badging"),
                          inspect("aapt2", "dump", "resources"), project_versions()[1])
    if str(code) != os.environ["VERSION_CODE"]:
        raise ValueError("Release versionCode mismatch")
    if signed:
        check_certificate(inspect("apksigner", "verify", "--print-certs"))
    print(f"Verified {tag} / {channel} / {code} / signed={signed}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--signed", action="store_true")
    opts = parser.parse_args()
    verify(opts.apk, opts.signed)
