"""Loopback-only OnStepX bridge. A fresh PTY and process per Android test."""
import os
import select
import socket
import subprocess
import time
import tty
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2] / "build/mount-lab"
SCENARIOS = {"stock", "conflict", "normal", "basic", "split", "drop", "quiet", "early",
             "invalid", "badpos", "custom", "echo", "offline", "stuck", "limitack",
             "echo_split", "preset", "error", "legacy", "settle_drop", "short", "burst"}


def exchange(fd, command):
    os.write(fd, command)
    if command == b":Q#":
        return b""
    reply = bytearray()
    # The tested setters return bare digits. Queries end with '#'.
    query = command.startswith((b":G", b":D", b":A?"))
    while select.select([fd], [], [], 0.45)[0]:
        reply.extend(os.read(fd, 4096))
        if not query or b"#" in reply:
            break
    return bytes(reply)


def session(conn):
    conn.settimeout(20)
    conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    with conn.makefile("rb") as stream:
        def read():
            data = bytearray()
            while len(data) < 128:
                byte = stream.read(1)
                if not byte:
                    return None
                data += byte
                if byte == b"#":
                    return bytes(data)
            raise ValueError("oversized command")

        hello = read()
        if not hello or not hello.startswith(b":GXLAB-"):
            return
        mode = hello[7:-1].decode("ascii")
        if mode not in SCENARIOS:
            return
        exe = {"stock": "onstepx-sim", "conflict": "goto-first"}.get(mode, "control")
        profile = "gem_basic" if mode == "basic" else "gem_full"
        speed = "100" if mode == "basic" else "24"
        print(f"BEGIN {mode} {exe} {profile} x{speed}", flush=True)
        proc = subprocess.Popen([f"linux/{exe}", f"upstream/configs/{profile}.h",
                                 "--no-fault-socket", "--slew-multiplier", speed],
                                cwd=ROOT, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL)
        fd = None
        try:
            path = proc.stdout.readline().decode().strip().removeprefix("SIMULATOR_PTY=")
            if not path.startswith("/dev/pts/") or not path[9:].isdigit():
                raise RuntimeError("no simulator PTY")
            fd = os.open(path, os.O_RDWR | os.O_NOCTTY)
            tty.setraw(fd)
            conn.sendall(b"VirtualOnStepX#")
            start = time.monotonic()
            dropped = False
            still = 0
            distance_queries = 0
            while (cmd := read()):
                raw = exchange(fd, cmd)
                output = raw
                if cmd == b":D#":
                    distance_queries += 1
                    if raw == b"#":
                        still += 1
                    if mode == "quiet" or (mode == "drop" and not dropped):
                        output = b""
                        dropped = True
                    elif mode == "burst" and 2 <= distance_queries <= 5:
                        output = b""
                    elif mode == "settle_drop" and still == 3:
                        output = b""
                    elif mode == "early" and not dropped:
                        output = b"#"
                        dropped = True
                    elif mode == "stuck":
                        output = b"\x7f#"
                    elif mode == "offline":
                        print("disconnect at :D", flush=True)
                        return
                if cmd == b":GU#" and mode == "invalid":
                    output = b"Np?#"
                if cmd == b":GD#" and mode == "badpos":
                    output = b"+9*66:00#"
                if cmd == b":GU#":
                    output = {"custom": b"NpEW1:0#", "preset": b"NpEW190#",
                              "legacy": b"Npa/ET160#", "error": b"NpEW18:#"}.get(mode, output)
                if cmd == b":MS#" and mode == "echo":
                    output = cmd + raw
                if cmd == b":MS#" and mode == "echo_split":
                    conn.sendall(cmd)
                    time.sleep(0.075)
                if cmd.startswith(b":So") and mode == "limitack":
                    output = b""
                change = f" -> {output!r}" if output != raw else ""
                print(f"{time.monotonic()-start:7.3f} {cmd!r} {raw!r}{change}", flush=True)
                if mode == "split" and len(output) > 1:
                    conn.sendall(output[:-1])
                    time.sleep(0.035)
                    output = output[-1:]
                if output:
                    conn.sendall(output)
        finally:
            if fd is not None:
                os.close(fd)
            proc.terminate()
            try:
                proc.wait(timeout=2)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
            print("END", mode, flush=True)


if __name__ == "__main__":
    with socket.create_server(("127.0.0.1", 19762)) as listener:
        listener.settimeout(1)
        stop = ROOT / "bridge.stop"
        if stop.exists():
            raise SystemExit(f"Remove stale stop marker first: {stop}")
        print("Ready on 127.0.0.1:19762", flush=True)
        while not stop.exists():
            try:
                connection, _ = listener.accept()
            except socket.timeout:
                continue
            with connection:
                try:
                    session(connection)
                except (OSError, ValueError) as error:
                    print(error, flush=True)
        stop.unlink()
