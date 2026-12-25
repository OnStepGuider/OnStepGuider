"""Select a release channel and allocate one Android versionCode across both CNB feeds."""
import json
import os
from pathlib import Path
import re
import tempfile

from sync import CHANNELS, WEB, git

MAX_CODE = 2_100_000_000


def channel_for(tag, stable_zero=False):
    if not re.fullmatch(r"v[0-9]+(?:\.[0-9]+)*(?:-[a-zA-Z0-9][a-zA-Z0-9.-]*)?", tag) or len(tag) > 81:
        raise ValueError("Invalid version tag")
    if stable_zero and (not tag.startswith("v0.") or "-" in tag):
        raise ValueError("Manual stable override requires a v0.x tag without a prerelease suffix")
    return "beta" if "-" in tag or (tag.startswith("v0.") and not stable_zero) else "stable"


def project_versions():
    gradle = (Path(__file__).resolve().parents[2] / "app/build.gradle.kts").read_text(encoding="utf-8")
    code = re.search(r"^\s*versionCode = propVersionCode \?: ([0-9]+)\s*$", gradle, re.M)
    generation = re.search(r'resValue\("integer", "update_generation", "([0-9]+)"\)', gradle)
    if not code or not generation:
        raise ValueError("Missing Gradle versionCode or update_generation")
    return int(code[1]), int(generation[1])


def read_channels(root, generation):
    """Require one consistent Git snapshot, including during an intentional series change."""
    manifests = {}
    for channel in CHANNELS:
        path = root / "app" / f"{channel}.json"
        if path.is_symlink() or path.parent.is_symlink():
            raise ValueError("Invalid manifest path")
        data = json.loads(path.read_text(encoding="utf-8"))
        code = data["versionCode"]
        if (type(data["schema"]) is not int or data["schema"] != 1 or data["channel"] != channel
                or type(data.get("generation", 0)) is not int or data.get("generation", 0) != generation
                or type(code) is not int or not 0 <= code <= MAX_CODE or data["available"] is not (code > 0)):
            raise ValueError(f"Invalid {channel} manifest or unexpected release generation")
        manifests[channel] = data
    return manifests


def allocate(source, generation, run_number, manifests):
    if not 1 <= source <= MAX_CODE or run_number < 1 or not 0 <= generation <= 2_147_483_647:
        raise ValueError("Invalid release counters")
    previous = max(manifests[channel]["versionCode"] for channel in CHANNELS)
    # In the original series, even a local test build made before the first CNB push must upgrade.
    # A reviewed change to BOTH feeds and Gradle is required to retire the old Actions offset.
    floor = max(source + 1, 94 + run_number) if generation == 0 else source
    code = max(floor, previous + 1)
    if code > MAX_CODE:
        raise ValueError("Android versionCode exhausted")
    return code


def resolve(tag, stable_zero, run_number):
    channel = channel_for(tag, stable_zero)
    source, generation = project_versions()
    with tempfile.TemporaryDirectory() as tmp:
        git(tmp, "clone", "--single-branch", "--branch", "main", "--depth=1", f"{WEB}/api.git", ".")
        code = allocate(source, generation, run_number, read_channels(Path(tmp), generation))
    return channel, code


if __name__ == "__main__":
    selected, number = resolve(os.environ["TAG"], os.getenv("STABLE_ZERO") == "true",
                               int(os.environ["GITHUB_RUN_NUMBER"]))
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        print(f"version_code={number}", file=output)
        print(f"channel={selected}", file=output)
        print(f"prerelease={str(selected == 'beta').lower()}", file=output)
    print(f"Resolved {os.environ['TAG']} / {selected} / Android versionCode {number}")
