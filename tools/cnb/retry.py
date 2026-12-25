"""Resume CNB distribution without rebuilding, signing or writing to GitHub."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

from versioning import MAX_CODE, channel_for, project_versions

SIGNER = "EC517C13D21DE15ECB60F8C13D5BDB788A66DB189B7AB95AC77326898A4B36DE"


def validate(tag, release, certs, badging, resources, generation):
    if release["tag_name"] != tag or release["draft"] is not False:
        raise ValueError("Expected a published GitHub release for this tag")
    stable_zero = tag.startswith("v0.") and release["prerelease"] is False
    channel = channel_for(tag, stable_zero)
    if release["prerelease"] is not (channel == "beta"):
        raise ValueError("Unexpected GitHub release channel")
    check_certificate(certs)
    return channel, check_identity(tag, channel, badging, resources, generation), stable_zero


def check_certificate(certs):
    # Build Tools 37 labels the signer with the APK signature scheme.
    signers = re.findall(r"^(?:Signer #1|V2 Signer:|V3\.0 Signer:) certificate SHA-256 digest: ([0-9a-fA-F]{64})$",
                         certs, re.M)
    if certs.count("certificate SHA-256 digest:") != 1 or [s.upper() for s in signers] != [SIGNER]:
        raise ValueError("Unexpected signing certificate")


def check_identity(tag, channel, badging, resources, generation):
    meta = re.match(r"package: name='com\.beichen\.guider' versionCode='(\d+)' versionName='([^']+)'", badging)
    if (not meta or meta[2] != tag[1:] or not 1 <= int(meta[1]) <= MAX_CODE
            or "application-debuggable" in badging):
        raise ValueError("Unexpected package or version")
    for key, value in (("integer/update_generation", str(generation)), ("string/update_channel", f'"{channel}"')):
        if re.findall(rf"^\s*resource \S+ {key}\s+\(\) (.+)$", resources, re.M) != [value]:
            raise ValueError("APK channel or generation mismatch")
    return int(meta[1])


def recover(tag):
    channel_for(tag)  # Validate before using the tag in a URL, file name or command.
    root = Path("dist")
    root.mkdir(exist_ok=True)
    apk = root / f"OnStepGuider-{tag}.apk"
    repo = os.environ["GITHUB_REPOSITORY"]
    release = json.loads(subprocess.check_output(["gh", "api", f"repos/{repo}/releases/tags/{tag}"]))
    if release["draft"] or release["tag_name"] != tag:
        raise ValueError("Release not published")
    assets = {a["name"]: a["digest"] for a in release["assets"]}
    subprocess.run(["gh", "release", "download", tag, "--repo", repo, "--dir", root,
                    "--pattern", apk.name, "--pattern", apk.name + ".sha256"], check=True)
    for file in (apk, apk.with_suffix(".apk.sha256")):
        with file.open("rb") as stream:
            if assets[file.name] != "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest():
                raise ValueError("Release asset digest mismatch")

    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools"
    tools = max(d for d in sdk.iterdir() if re.fullmatch(r"\d+\.\d+\.\d+", d.name))

    def inspect(cmd, *args):
        return subprocess.check_output([tools / cmd, *args, apk], encoding="utf-8")

    channel, code, stable_zero = validate(tag, release, inspect("apksigner", "verify", "--print-certs"),
                                          inspect("aapt", "dump", "badging"),
                                          inspect("aapt2", "dump", "resources"), project_versions()[1])
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        print(f"channel={channel}\nversion_code={code}\nstable_zero={str(stable_zero).lower()}", file=output)
    print(f"Verified GitHub release {tag} / {channel} / Android versionCode {code}")


if __name__ == "__main__":
    recover(os.environ["TAG"])
