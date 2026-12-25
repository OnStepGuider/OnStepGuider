"""Read the same public notes from the built APK for releases and CNB retries."""
from pathlib import Path
import secrets
import sys
from zipfile import ZipFile

ASSET = "assets/release-notes.txt"
MAX_BYTES = 4096


def from_apk(apk: Path) -> str:
    with ZipFile(apk) as archive:
        if ASSET not in archive.namelist():
            return ""  # Releases built before in-app notes.
        if archive.getinfo(ASSET).file_size > MAX_BYTES:
            raise ValueError(f"{ASSET} exceeds {MAX_BYTES} bytes")
        text = archive.read(ASSET).decode("utf-8-sig")
    return "\n".join(line.strip() for line in text.splitlines() if line.strip())


def markdown(text: str) -> str:
    if not text:
        return ""
    return "### 更新内容\n\n" + "\n".join(f"- {line}" for line in text.splitlines())


if __name__ == "__main__":
    # Multiline step output, never evaluated as shell commands.
    section = markdown(from_apk(Path(sys.argv[1])))
    delimiter = secrets.token_hex(16)
    print(f"release_notes<<{delimiter}\n{section}\n{delimiter}")
