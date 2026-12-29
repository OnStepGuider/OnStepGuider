"""Build a pinned, external simulator and two isolated controls (Linux/WSL)."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2] / "build/mount-lab"
REVISION = "8907d1afa8f8626a7730b589117b5b322a9bc965"


def run(*args):
    subprocess.run(args, cwd=ROOT, check=True)


def main():
    ROOT.mkdir(parents=True, exist_ok=True)
    repo = ROOT / "upstream"
    if not repo.exists():
        # A failed download must not leave an incomplete checkout blocking the next run.
        with tempfile.TemporaryDirectory(dir=ROOT) as tmp:
            checkout = Path(tmp) / "upstream"
            run("git", "init", checkout)
            run("git", "-C", checkout, "fetch", "--depth=1",
                "https://github.com/LuckyEddie47/onstepx-simulator.git", REVISION)
            run("git", "-C", checkout, "checkout", "--detach", "FETCH_HEAD")
            checkout.rename(repo)
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
    # Windows Git checkouts opened from WSL can have CRLF and synthetic file modes.
    dirty = subprocess.check_output(["git", "-c", "core.filemode=false", "-c", "core.autocrlf=true",
                                     "status", "--porcelain"], cwd=repo)
    if revision != REVISION or dirty:
        raise SystemExit("Unexpected external checkout, expected a clean " + REVISION)
    run("cmake", "-S", "upstream", "-B", "linux")
    run("cmake", "--build", "linux", "-j4", "--target", "onstepx-sim")

    # The stock CLI routes :A1/:A+ through MountHandler, which never sets startupTrusted.
    # Move just the alignment handler ahead in a separate executable. Keep stock for comparison.
    main_cpp = (repo / "src/main.cpp").read_text()
    goto = "    framer.addHandler(&gotoHandler);\n"
    mount = "    framer.addHandler(&mountHandler);\n"
    status = (repo / "src/handlers/StatusHandler.cpp").read_text()
    idle = "m_state->gotoState == GotoState::NONE) append('N');"
    if any(main_cpp.count(line) != 1 for line in (goto, mount)) or status.count(idle) != 1:
        raise SystemExit("Unexpected upstream command handlers")
    (ROOT / "goto-first.cpp").write_text(main_cpp.replace(goto, "").replace(mount, goto + mount))
    # The simulator retains DONE after :D returns '#'. Emit the idle flag in that state
    # only in the second control. Do not change the App's stop-confirmation logic.
    (ROOT / "idle-status.cpp").write_text(status.replace(
        idle, "m_state->gotoState == GotoState::NONE || m_state->gotoState == GotoState::DONE) append('N');"))
    for name, extra in [("goto-first", []), ("control", ["idle-status.cpp"])]:
        run("g++", "-std=c++17", "-Iupstream/src", "-Iupstream/src/handlers",
            "goto-first.cpp", *extra, "linux/libsim_core.a", "-lpthread", "-o", "linux/" + name)


if __name__ == "__main__":
    main()
