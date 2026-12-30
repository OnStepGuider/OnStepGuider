"""Reproduce the Android ASTAP partition digests from the pinned upstream ZIPs."""

import hashlib
from pathlib import Path
import re
import sys
from zipfile import ZipFile


def checksums(path: Path) -> None:
    source = (Path(__file__).resolve().parents[1] /
              "app/src/main/java/com/beichen/guider/polar/astap/AstapDatabase.kt")
    name = path.name[:3].upper()
    pin = re.search(rf'{re.escape(name)}\((\d+), "([0-9a-f]{{64}})", (\d+),', source.read_text(encoding="utf8"))
    if not pin:
        raise ValueError(f"Unknown database: {path.name}")
    size, expected, count = pin.groups()
    archive = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            archive.update(block)
    if path.stat().st_size != int(size) or archive.hexdigest() != expected:
        raise ValueError(f"{name} ZIP does not match AstapDatabase.kt")

    layout, contents = hashlib.sha256(), hashlib.sha256()
    tile = re.compile(rf"{name.lower()}_[0-9]{{4}}\.{int(count):03d}")
    with ZipFile(path) as z:
        entries = {}
        for entry in z.infolist():
            filename = entry.filename.rsplit("/", 1)[-1].lower()
            if tile.fullmatch(filename):
                if filename in entries or not entry.file_size:
                    raise ValueError(f"Invalid tile: {filename}")
                entries[filename] = entry
        if len(entries) != int(count):
            raise ValueError(f"Missing tiles in {name}")
        for filename, entry in sorted(entries.items()):
            layout.update(f"{filename}{entry.file_size}\n".encode("ascii"))
            contents.update(filename.encode("ascii"))
            contents.update(hashlib.sha256(z.read(entry)).digest())
    print(name, layout.hexdigest(), contents.hexdigest(), sep="\n")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: python tools/astap_checksums.py <official ZIP> ...")
    for arg in sys.argv[1:]:
        checksums(Path(arg))
