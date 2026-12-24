"""Generate the Android arm64 FReLIT D5100 v1.3.0 transport sources.

Mirrors third_party/frelit/../FReLIT-D5100-Main/android/build.py (payload
embedding, Android fd shim, Rust pixel helpers replaced by frelit_pixels.cpp),
but writes plain C++ sources consumed by app/src/main/cpp/CMakeLists.txt.
"""
from __future__ import annotations

import hashlib
import shutil
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VENDOR = ROOT / "third_party" / "frelit"
OUT = ROOT / "app" / "src" / "main" / "cpp" / "frelit"

EXPECTED_HEADER_SHA = "d5ee898e5e612f49f4249b90fbfc2ceb5298ca597b9b20e3e02fbfcd1c31e9bf"
EXPECTED_DRIVER_SHA = "9b7747a59ad412f7a8a6074bb1125fe1f3e46b8d437090d65318fe9ec2596629"
EXPECTED_PAYLOAD_SHA = "185d283bd841eb691c6dad3607db060cd3de43003482c6fec6f5b2f978cd2568"
EXPECTED_PAYLOAD_CRC = 0x3CA90A1A


def checked(name: str, sha: str) -> str:
    data = (VENDOR / name).read_bytes().replace(b"\r\n", b"\n")
    if hashlib.sha256(data).hexdigest() != sha:
        raise SystemExit(f"Unexpected FReLIT source revision: {name}")
    return data.decode("utf-8")


def section(text: str, start: str, end: str, body: str) -> str:
    a = text.index(start)
    b = text.index(end, a + len(start))
    return text[:a] + body + "\n" + text[b:]


def main() -> int:
    sys.path.insert(0, str(VENDOR / "firmware"))
    from build_payload import build_blob

    header = checked("indi/d5100_ptp_usb.h", EXPECTED_HEADER_SHA)
    driver = checked("indi/d5100_ptp_usb.cpp", EXPECTED_DRIVER_SHA)
    image, _, _ = build_blob()
    if hashlib.sha256(image).hexdigest() != EXPECTED_PAYLOAD_SHA or zlib.crc32(image) != EXPECTED_PAYLOAD_CRC:
        raise SystemExit("FReLIT 1.3.0 camera program mismatch")

    h = header.replace(
        "    void SetPayloadPath",
        """    void SetAndroidPort(libusb_device_handle* port) { android_port_ = port; }
    void SetPayloadPath""",
    ).replace(
        "    libusb_context* usb_ctx_",
        """    libusb_device_handle* android_port_ = nullptr;
    libusb_context* usb_ctx_""",
    )
    c = driver.replace("#include <libusb-1.0/libusb.h>", '#include "android_usb.hpp"')

    c = section(
        c,
        "    std::string ppath =",
        "        // Guard against installing",
        """    {
    static constexpr uint8_t bundled[] = {"""
        + ",".join(map(str, image))
        + """};
    static_assert(sizeof(bundled) == PAYLOAD_SIZE);
    payload_.assign(bundled, bundled + sizeof(bundled));""",
    )
    c = section(
        c,
        "bool D5100UsbHardware::UsbOpenDevice()",
        "bool D5100UsbHardware::SendContainer",
        """bool D5100UsbHardware::UsbOpenDevice() {
    if (!android_port_) return false;
    usb_dev_ = android_port_;
    ep_in_ = usb_dev_->in;
    ep_out_ = usb_dev_->out;
    max_pkt_in_ = usb_dev_->inPacket;
    max_pkt_out_ = usb_dev_->outPacket;
    return true;
}
void D5100UsbHardware::UsbCloseDevice() {
    usb_dev_ = nullptr;
    session_open_ = false;
}
""",
    )
    c = section(
        c,
        "ShutterTiming ShutterFor(",
        "int64_t NowMs()",
        """ShutterTiming ShutterFor(double seconds) {
    ShutterTiming t{};
    t.packet = ::frelit_shutter(seconds, &t.seconds, &t.hold_ms);
    return t;
}
uint32_t GainToApgc(int gain) { return ::frelit_gain(gain); }
double ThermToC(uint32_t raw) { return ::frelit_temperature(raw); }
""",
    )
    c = section(c, "void D5100UsbHardware::MakeMockFrame(", "bool D5100UsbHardware::ReadMainFrame", "")
    c = section(c, "        MakeMockFrame(", "    std::vector<uint8_t> raw;", "        return false;\n    }")
    c = section(
        c,
        "    out.assign(static_cast<size_t>(num_x)",
        "} // namespace frelit",
        """    if (bin != 1) return false;
    out.resize(static_cast<size_t>(num_x) * num_y);
    return ::frelit_unpack(raw.data(), raw.size(), start_x, num_x, num_y, out.data(), out.size());
}
""",
    )
    c = c.replace("if (total < 12)", "if (total < 12 || total > 2*1024*1024)")
    c = c.replace(
        "        sent +=",
        '        if (xfer <= 0) { last_error_ = "Short USB write"; return false; }\n        sent +=',
    )
    c = c.replace(
        "        got_payload +=",
        '        if (n <= 0) { last_error_ = "Short USB read"; return false; }\n        got_payload +=',
    )
    c = c.replace(
        "        out.insert(out.end(), part.begin()",
        '        if (part.size() != chunk) { last_error_ = "Short D5100 block"; return false; }\n        out.insert(out.end(), part.begin()',
    )

    if "frelit_unpack" not in c or "frelit_shutter" not in c or "android_port_" not in h:
        raise SystemExit("FReLIT transformation markers not applied")

    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "d5100_ptp_usb.h").write_text(h, encoding="utf-8", newline="\n")
    (OUT / "d5100_ptp_usb_gen.cpp").write_text(c, encoding="utf-8", newline="\n")
    shutil.copyfile(VENDOR / "android/cpp/android_usb.hpp", OUT / "android_usb.hpp")
    shutil.copyfile(VENDOR / "android/cpp/frelit_jni.cpp", OUT / "frelit_jni.cpp")
    print(f"wrote {OUT} (payload {len(image)} bytes, sha256 ok, crc32 {zlib.crc32(image):#x})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
