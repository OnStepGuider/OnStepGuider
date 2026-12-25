"""Final signing gate. A successful JVM step alone is not sufficient."""
import os
import re
import time

from release_gate import api, verified_job, VerificationFailed


def check_review(repo, sha):
    # A direct owner push has no PR. For a merged contribution check the actual
    # PR head, not the squash/merge commit or the text of the last comment.
    pulls = api(f"repos/{repo}/commits/{sha}/pulls?per_page=100")
    if len(pulls) >= 100:
        raise VerificationFailed("Too many associated pull requests to verify.")
    for pr in pulls:
        if (pr["base"]["ref"] != "master" or not pr["merged_at"]
                or pr["user"]["login"] == "tifisht"):
            continue
        number = pr["number"]
        reviews = []
        page = 1
        while True:
            batch = api(f"repos/{repo}/pulls/{number}/reviews?per_page=100&page={page}")
            reviews.extend(batch)
            if len(batch) < 100:
                break
            page += 1
        decisions = [r for r in reviews if r["user"]["login"] == "tifisht"
                     and r["state"] in ("APPROVED", "CHANGES_REQUESTED", "DISMISSED")]
        if (not decisions or decisions[-1]["state"] != "APPROVED"
                or decisions[-1]["commit_id"] != pr["head"]["sha"]):
            raise VerificationFailed(f"Missing current owner approval for PR #{number}.")


def check_refs(repo, sha, event, ref, tag):
    if not re.fullmatch(r"v[0-9]+(?:\.[0-9]+)*(?:-[a-zA-Z0-9][a-zA-Z0-9.-]*)?", tag):
        raise VerificationFailed("Invalid tag")
    base = f"repos/{repo}"
    if api(f"{base}/branches/master")["commit"]["sha"] != sha:
        raise VerificationFailed("Only the current master commit may be signed.")
    if event == "push" and ref == f"refs/tags/{tag}":
        obj = api(f"{base}/git/ref/tags/{tag}")["object"]
        if obj["type"] == "tag":
            obj = api(f"{base}/git/tags/{obj['sha']}")["object"]
        if obj["type"] != "commit" or obj["sha"] != sha:
            raise VerificationFailed("Tag target changed.")
    elif event == "workflow_dispatch" and ref == "refs/heads/master":
        refs = api(f"{base}/git/matching-refs/tags/{tag}")
        if any(item["ref"] == f"refs/tags/{tag}" for item in refs):
            raise VerificationFailed("Manual release requires an unused tag.")
    else:
        raise VerificationFailed("Unexpected release event or ref.")


def main():
    repo, sha = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_SHA"]
    if (repo != "tifisht/OnStepGuider" or os.environ["GITHUB_ACTOR"] != "tifisht"
            or os.environ["GITHUB_TRIGGERING_ACTOR"] != "tifisht"):
        raise VerificationFailed("Only the owner can initiate or rerun signing.")
    args = repo, sha, os.environ["GITHUB_EVENT_NAME"], os.environ["GITHUB_REF"], os.environ["TAG"]
    check_refs(*args)
    deadline = time.monotonic() + 15 * 60
    while True:
        job = verified_job(repo, sha, complete=True)
        if job:
            check_review(repo, sha)
            check_refs(*args)
            print(f"Verified master {sha} and https://github.com/{repo}/actions/{job}")
            return
        if time.monotonic() >= deadline:
            raise VerificationFailed("No successful master push CI for this commit within 15 minutes.")
        print("Waiting for full master CI before signing…", flush=True)
        time.sleep(20)


if __name__ == "__main__":
    main()
