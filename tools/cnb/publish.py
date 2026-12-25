"""Publish release assets, then advance only the verified channel manifest."""
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urljoin
from urllib.request import Request, build_opener, urlopen

from sync import API, WEB, CHANNELS, NoRedirect, git, push, request, write_json


def digest(stream):
    return hashlib.file_digest(stream, "sha256").hexdigest()


def verify_download(url, expected):
    for delay in (0, 2, 5, 10, 20):
        time.sleep(delay)
        try:
            with urlopen(url, timeout=120) as response:
                if digest(response) == expected:
                    return
        except (URLError, TimeoutError):
            pass
    raise RuntimeError(f"Anonymous download verification failed for {url}")


def release_for(base, token, tag, beta):
    try:
        release = request(f"{base}/tags/{tag}", token)
    except HTTPError as error:
        if error.code != 404:
            raise
        release = request(base, token, {
            "tag_name": tag, "target_commitish": "main", "name": f"地平线上 {tag}",
            "body": "请下载 APK 和对应的 .sha256 文件，校验一致后安装。",
            "prerelease": beta, "draft": False, "make_latest": "false" if beta else "true",
        })
    if release["tag_name"] != tag or release["prerelease"] != beta or release["draft"]:
        raise ValueError("Unexpected CNB release metadata")
    return release


def upload(base, token, release, file):
    if any(a["name"] == file.name for a in release.get("assets") or []):
        return  # A retry must still verify the existing public bytes.
    endpoint = f"{base}/{release['id']}"
    ticket = request(f"{endpoint}/asset-upload-url", token, {
        "asset_name": file.name, "size": file.stat().st_size, "overwrite": False, "ttl": 0,
    })
    verify = urljoin(endpoint + "/", ticket["verify_url"])
    if not verify.startswith(endpoint + "/asset-upload-confirmation/") or not ticket["upload_url"].startswith("https://"):
        raise ValueError("Unexpected CNB asset endpoints")
    with file.open("rb") as stream:
        put = Request(ticket["upload_url"], data=stream, method="PUT", headers={
            "Content-Length": str(file.stat().st_size), "Content-Type": "application/octet-stream",
        })
        with build_opener(NoRedirect).open(put, timeout=300):
            pass
    request(verify, token, {})


def publish(root, channel, tag, code, apk, token):
    if not re.fullmatch(r"v\d+(?:\.\d+)*(?:-[a-zA-Z0-9][a-zA-Z0-9.-]*)?", tag):
        raise ValueError("Invalid tag")
    beta = "-" in tag or tag.startswith("v0.")
    if channel != ("beta" if beta else "stable") or code <= 0:
        raise ValueError("Invalid release channel or version code")
    repo = CHANNELS[channel]
    downloads = f"{WEB}/{repo}/-/releases/download/{tag}"
    with apk.open("rb") as stream:
        sha = digest(stream)
    checksum = apk.with_suffix(".apk.sha256")
    if checksum.read_bytes() != f"{sha}  {apk.name}\n".encode():
        raise ValueError("Build checksum mismatch")
    manifest = {
        "schema": 1, "channel": channel, "available": True, "versionCode": code,
        "versionName": tag[1:], "url": f"{downloads}/{apk.name}",
        "sha256": sha, "size": apk.stat().st_size,
    }
    remote = f"{WEB}/api.git"
    git(root, "clone", "--single-branch", "--branch", "main", "--depth=1", remote, ".")
    filename = f"app/{channel}.json"
    target = root / filename
    if target.is_symlink() or target.parent.is_symlink():
        raise ValueError("Invalid manifest path")
    previous = json.loads(target.read_text(encoding="utf-8"))
    if previous["schema"] != 1 or previous["channel"] != channel:
        raise ValueError("Unexpected manifest")
    if previous != manifest and code <= previous["versionCode"]:
        raise ValueError("Increase the Android versionCode before publishing")

    base = f"{API}/{repo}/-/releases"
    release = release_for(base, token, tag, beta)
    for file, expected in [(apk, sha), (checksum, hashlib.sha256(checksum.read_bytes()).hexdigest())]:
        upload(base, token, release, file)
        verify_download(f"{downloads}/{file.name}", expected)
    if previous != manifest:
        write_json(target, manifest)
        git(root, "add", "--", filename)
        git(root, "commit", "-m", f"Publish {channel} {tag}")
        push(root, remote, "main")
    print(f"Verified {manifest['url']} ({sha})")


if __name__ == "__main__":
    tag = os.environ["TAG"]
    release_token = os.environ.pop("CNB_RELEASE_TOKEN")
    with tempfile.TemporaryDirectory() as tmp:
        try:
            publish(Path(tmp), os.environ["CHANNEL"], tag, int(os.environ["VERSION_CODE"]),
                    Path("dist") / f"OnStepGuider-{tag}.apk", release_token)
        except (URLError, TimeoutError) as error:
            # Don't log the temporary upload URL or confirmation token.
            raise SystemExit(f"CNB request failed ({getattr(error, 'code', 'network error')})") from None
