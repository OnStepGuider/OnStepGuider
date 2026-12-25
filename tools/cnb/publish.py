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

import notes
from sync import API, WEB, CHANNELS, NoRedirect, git, push, request, write_json
from versioning import MAX_CODE, channel_for, project_versions, read_channels


def digest(stream):
    return hashlib.file_digest(stream, "sha256").hexdigest()


def api_call(stage, url, token, data=None):
    """Identify failures without exposing bearer tokens or upload URLs in CI."""
    try:
        return request(url, token) if data is None else request(url, token, data)
    except HTTPError as error:
        if stage == "lookup" and error.code == 404:
            return None
        details = ""
        try:
            body = json.loads(error.read(4096))
            code = body.get("errcode")
            if type(code) is int:
                details = f", errcode {code}"
            message = body.get("errmsg")
            if (stage in ("lookup", "create", "ticket") and isinstance(message, str)
                    and re.fullmatch(r"[\w .,\u3000-\u9fff()-]{1,180}", message)
                    and not re.search(r"[\w-]{25,}", message) and token not in message):
                details += " " + message
        except (ValueError, AttributeError):
            pass
        raise RuntimeError(f"CNB {stage} failed (HTTP {error.code}{details})") from None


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


def release_for(base, token, tag, beta, release_notes=""):
    release = api_call("lookup", f"{base}/tags/{tag}", token)
    if release is None:
        section = notes.markdown(release_notes)
        install = ("请下载 APK 和对应的 .sha256 文件，校验一致后安装。"
                   "旧调试签名或本机版本代码更高时无法直接覆盖。"
                   "请先备份照片、日志，截图保存设备档案与导星参数，确认备份后再考虑重装。")
        release = api_call("create", base, token, {
            "tag_name": tag, "target_commitish": "main", "name": f"地平线上 {tag}",
            "body": f"{section}\n\n{install}" if section else install,
            "prerelease": beta, "draft": False, "make_latest": "false" if beta else "true",
        })
    if release["tag_name"] != tag or release["prerelease"] != beta or release["draft"]:
        raise ValueError("Unexpected CNB release metadata")
    return release


def upload(base, token, release, file):
    if any(a["name"] == file.name for a in release.get("assets") or []):
        return  # A retry must still verify the existing public bytes.
    endpoint = f"{base}/{release['id']}"
    ticket = api_call("ticket", f"{endpoint}/asset-upload-url", token, {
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
    api_call("confirmation", verify, token, {})


def publish(root, channel, tag, code, apk, token, *, stable_zero=False, generation=0):
    if channel != channel_for(tag, stable_zero) or not 1 <= code <= MAX_CODE:
        raise ValueError("Invalid release channel or version code")
    beta = channel == "beta"
    if apk.name != f"OnStepGuider-{tag}.apk" or not 0 < apk.stat().st_size <= 512 * 1024 * 1024:
        raise ValueError("APK would not be accepted by the Android updater")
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
    if generation:
        manifest["generation"] = generation
    release_notes = notes.from_apk(apk)
    if release_notes:
        manifest["releaseNotes"] = release_notes
    remote = f"{WEB}/api.git"
    git(root, "clone", "--single-branch", "--branch", "main", "--depth=1", remote, ".")
    filename = f"app/{channel}.json"
    target = root / filename
    feeds = read_channels(root, generation)
    previous = feeds[channel]
    if previous != manifest and code <= max(data["versionCode"] for data in feeds.values()):
        raise ValueError("Increase the Android versionCode before publishing")

    base = f"{API}/{repo}/-/releases"
    release = release_for(base, token, tag, beta, release_notes)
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
                    Path("dist") / f"OnStepGuider-{tag}.apk", release_token,
                    stable_zero=os.getenv("STABLE_ZERO") == "true", generation=project_versions()[1])
        except (URLError, TimeoutError) as error:
            # Don't log the temporary upload URL or confirmation token.
            raise SystemExit(f"CNB request failed ({getattr(error, 'code', 'network error')})") from None
