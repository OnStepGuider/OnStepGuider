"""Reuse only the matching master push's JVM step. Never fetch or execute CI artifacts."""
import json
import os
from pathlib import Path
import subprocess


class VerificationFailed(RuntimeError):
    pass


def api(path):
    return json.loads(subprocess.check_output(["gh", "api", path], timeout=8, stderr=subprocess.DEVNULL))


def verified_job(repo, sha, *, complete=False):
    # Debug covers all current app sources and JVM tests. Keep future release-only
    # code or tests on the independent verification path.
    if not complete and any(Path("app/src", name).exists() for name in ("release", "testRelease")):
        return None
    base = f"repos/{repo}/actions"
    runs = api(f"{base}/workflows/ci.yml/runs?branch=master&event=push&head_sha={sha}&per_page=1")
    if not runs["workflow_runs"]:
        return None
    run = runs["workflow_runs"][0]
    if (run["path"] != ".github/workflows/ci.yml" or run["event"] != "push"
            or run["head_branch"] != "master" or run["head_sha"] != sha
            or run["head_repository"]["full_name"] != repo):
        return None

    def usable(item):
        if item["conclusion"] in ("failure", "timed_out"):
            raise VerificationFailed(f"Android CI #{run['id']} failed on {sha}. Fix or rerun CI before release.")
        if complete:
            if item["status"] == "completed" and item["conclusion"] != "success":
                raise VerificationFailed(f"Android CI #{run['id']} did not succeed.")
            return item["status"] == "completed" and item["conclusion"] == "success"
        return (item["status"], item["conclusion"]) in (("in_progress", None), ("completed", "success"))

    if not usable(run):
        return None
    if complete and (run["actor"]["login"] != "tifisht" or run["triggering_actor"]["login"] != "tifisht"):
        raise VerificationFailed("Master CI must originate from the repository owner.")
    # Pin the attempt so a restart cannot accidentally select an older job's success.
    jobs = api(f"{base}/runs/{run['id']}/attempts/{run['run_attempt']}/jobs")["jobs"]
    matching = [job for job in jobs if job["name"] == "Android verification"
                and job["head_sha"] == sha and job["run_id"] == run["id"]
                and job["run_attempt"] == run["run_attempt"]]
    if len(matching) != 1 or not usable(matching[0]):
        return None
    job = matching[0]
    if complete:
        checks = [s for s in job["steps"] if s["name"] == "Verify lint and APK, including JVM tests if needed"]
        if len(checks) != 1 or not usable(checks[0]):
            raise VerificationFailed("Missing complete lint and APK verification")
    steps = [step for step in job["steps"] if step["name"] == "Verify JVM tests"]
    if len(steps) == 1 and steps[0]["status"] == "completed" and usable(steps[0]):
        return f"runs/{run['id']}/job/{job['id']}"
    return None


def main():
    repo, sha = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_SHA"]
    try:
        job = verified_job(repo, sha)
    except VerificationFailed as exc:
        raise SystemExit(str(exc)) from exc
    except (OSError, subprocess.SubprocessError, ValueError, KeyError, TypeError) as exc:
        print(f"CI lookup unavailable ({type(exc).__name__}).")
        job = None
    if job:
        url = f"{os.environ['GITHUB_SERVER_URL']}/{repo}/actions/{job}"
        message = f"本次 Beta 复用了 [master 的 JVM 测试]({url}) · `{sha}`"
    else:
        message = "没有可复用的同一提交测试结果，将在本次构建中重新执行 JVM 测试。"
    print(message)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print(message, file=summary)
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as outputs:
        print(f"reuse={str(bool(job)).lower()}", file=outputs)


if __name__ == "__main__":
    main()
