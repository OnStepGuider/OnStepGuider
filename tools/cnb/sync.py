"""One-way private mirror and isolated bootstrap of empty public repositories."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import urllib.request

ORG = "OnStepGuider"
WEB = f"https://cnb.cool/{ORG}"
API = f"https://api.cnb.cool/{ORG}"
CHANNELS = {"stable": "releases", "beta": "beta"}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    # Never forward a bearer token or a signed upload to a different endpoint.
    def redirect_request(self, *args):
        return None


def request(url, token, data=None):
    if not token or not url.startswith(API + "/"):
        raise ValueError("Missing CNB token or unexpected API destination")
    req = urllib.request.Request(url, headers={
        "Authorization": f"Bearer {token}", "Content-Type": "application/json", "Accept": "application/json",
    }, data=None if data is None else json.dumps(data).encode())
    with urllib.request.build_opener(NoRedirect).open(req, timeout=45) as response:
        if "/asset-upload-confirmation/" in url:
            return None
        return json.loads(response.read() or b"null")


def git(cwd, *args):
    # Git asks for the single-repository token via stdin/stdout of its helper.
    helper = '!f() { if test "$1" = get; then echo username=cnb; echo "password=$CNB_TOKEN"; fi; }; f'
    return subprocess.check_output([
        "git", "-c", "credential.helper=", "-c", "credential.helper=" + helper,
        "-c", "http.followRedirects=false", "-c", "user.name=github-actions[bot]",
        "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
        *args,
    ], cwd=cwd, env={**os.environ, "GIT_TERMINAL_PROMPT": "0"}, encoding="utf-8").strip()


def push(cwd, remote, branch):
    ref = f"refs/heads/{branch}"
    git(cwd, "push", "--no-follow-tags", remote, f"HEAD:{ref}")
    sha = git(cwd, "rev-parse", "HEAD")
    if git(cwd, "ls-remote", remote, ref).split() != [sha, ref]:
        raise RuntimeError("Remote commit verification failed")
    print(remote, branch, sha)


def mirror():
    info = request(f"{API}/app", os.environ["CNB_TOKEN"])
    if (info["path"].lower() != f"{ORG}/app".lower()
            or info["visibility_level"] != "Private"):
        raise RuntimeError("CNB app must be private and match the configured path")
    push(Path.cwd(), f"{WEB}/app.git", "master")


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def initialize(repo):
    remote = f"{WEB}/{repo}.git"
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        if git(root, "ls-remote", remote):
            print(f"Skipping nonempty repository {repo}")
            return
        git(root, "init", "-b", "main")
        template = Path(__file__).parent / "public" / f"{repo}.md"
        (root / "README.md").write_bytes(template.read_bytes())
        files = ["README.md"]
        if repo == "api":
            (root / "app").mkdir()
            for channel in CHANNELS:
                filename = f"app/{channel}.json"
                write_json(root / filename, {
                    "schema": 1, "channel": channel, "available": False, "versionCode": 0,
                })
                files.append(filename)
        git(root, "add", "--", *files)
        git(root, "commit", "-m", f"Initialize OnStepGuider {repo}")
        push(root, remote, "main")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("repo", choices=["app", "api", *CHANNELS.values()])
    target = parser.parse_args().repo
    if target == "app":
        mirror()
    else:
        initialize(target)
