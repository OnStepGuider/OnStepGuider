// Full-frame Nikon D5100 (v1.01b / Sony IMX071) PTP over libusb.
#include "d5100_ptp_usb.h"

#include "android_usb.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>
#include <thread>
#include <unistd.h>
#include <zlib.h>

namespace frelit {

namespace {

inline uint16_t Le16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}
inline uint32_t Le32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}
inline void PutLe16(uint8_t* p, uint16_t v) {
    p[0] = static_cast<uint8_t>(v & 0xFF);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
}
inline void PutLe32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>(v & 0xFF);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
    p[2] = static_cast<uint8_t>((v >> 16) & 0xFF);
    p[3] = static_cast<uint8_t>((v >> 24) & 0xFF);
}
inline uint32_t Be32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}
inline void PutBe32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>((v >> 24) & 0xFF);
    p[1] = static_cast<uint8_t>((v >> 16) & 0xFF);
    p[2] = static_cast<uint8_t>((v >> 8) & 0xFF);
    p[3] = static_cast<uint8_t>(v & 0xFF);
}

void SleepMs(int ms) {
    std::this_thread::sleep_for(std::chrono::milliseconds(ms));
}

bool FileExists(const std::string& p) {
    return !p.empty() && ::access(p.c_str(), R_OK) == 0;
}

std::string Hex32(uint32_t v) {
    char buf[16];
    std::snprintf(buf, sizeof(buf), "0x%08X", v);
    return buf;
}

std::string Hex16(uint16_t v) {
    char buf[16];
    std::snprintf(buf, sizeof(buf), "0x%04X", v);
    return buf;
}

} // namespace

ShutterTiming ShutterFor(double seconds) {
    ShutterTiming t{};
    t.packet = ::frelit_shutter(seconds, &t.seconds, &t.hold_ms);
    return t;
}
uint32_t GainToApgc(int gain) { return ::frelit_gain(gain); }
double ThermToC(uint32_t raw) { return ::frelit_temperature(raw); }

int64_t NowMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

std::string D5100UsbHardware::FindPayloadPath(const std::string& explicit_path) {
    if (FileExists(explicit_path)) return explicit_path;
    if (const char* env = std::getenv("FRELIT_PAYLOAD")) {
        if (FileExists(env)) return env;
    }
    char exe_buf[1024];
    ssize_t n = ::readlink("/proc/self/exe", exe_buf, sizeof(exe_buf) - 1);
    std::string exe_dir;
    if (n > 0) {
        exe_buf[n] = '\0';
        std::string s(exe_buf);
        auto slash = s.find_last_of('/');
        if (slash != std::string::npos) exe_dir = s.substr(0, slash);
    }
    std::vector<std::string> candidates;
    if (!exe_dir.empty()) {
        candidates.push_back(exe_dir + "/" + PAYLOAD_NAME);
        candidates.push_back(exe_dir + "/../firmware/" + PAYLOAD_NAME);
        candidates.push_back(exe_dir + "/../share/indi/" + PAYLOAD_NAME);
    }
    candidates.push_back(std::string("/opt/quarcs/indi-2.0.8/share/indi/") + PAYLOAD_NAME);
    candidates.push_back(std::string("/usr/share/indi/") + PAYLOAD_NAME);
    candidates.push_back(std::string("/usr/local/share/indi/") + PAYLOAD_NAME);
    candidates.push_back(PAYLOAD_NAME);
    for (const auto& c : candidates) {
        if (FileExists(c)) return c;
    }
    return "";
}

D5100UsbHardware::D5100UsbHardware(bool mock_mode) : mock_mode_(mock_mode) {}

D5100UsbHardware::~D5100UsbHardware() {
    Close();
}

bool D5100UsbHardware::UsbOpenDevice() {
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

bool D5100UsbHardware::SendContainer(uint16_t type, uint16_t code, uint32_t txid,
                                     const uint32_t* params, int nparams,
                                     const uint8_t* data, size_t data_len) {
    const size_t total = 12 + static_cast<size_t>(nparams) * 4 + data_len;
    std::vector<uint8_t> buf(total);
    PutLe32(buf.data() + 0, static_cast<uint32_t>(total));
    PutLe16(buf.data() + 4, type);
    PutLe16(buf.data() + 6, code);
    PutLe32(buf.data() + 8, txid);
    for (int i = 0; i < nparams; ++i) {
        PutLe32(buf.data() + 12 + i * 4, params[i]);
    }
    if (data && data_len > 0) {
        std::memcpy(buf.data() + 12 + static_cast<size_t>(nparams) * 4, data, data_len);
    }

    size_t sent = 0;
    while (sent < total) {
        int chunk = static_cast<int>(std::min<size_t>(65536, total - sent));
        int xfer = 0;
        int rc = libusb_bulk_transfer(usb_dev_, ep_out_, buf.data() + sent, chunk, &xfer, 10000);
        if (rc != 0) {
            last_error_ = std::string("USB bulk OUT failed: ") + libusb_strerror(static_cast<libusb_error>(rc));
            return false;
        }
        if (xfer <= 0) { last_error_ = "Short USB write"; return false; }
        sent += static_cast<size_t>(xfer);
    }
    // USB PTP ZLP if total is exact multiple of max packet size
    if (total > 0 && (total % max_pkt_out_) == 0) {
        int xfer = 0;
        libusb_bulk_transfer(usb_dev_, ep_out_, nullptr, 0, &xfer, 2000);
    }
    return true;
}

bool D5100UsbHardware::RecvContainer(uint16_t& out_type, uint16_t& out_code, uint32_t& out_txid,
                                     std::vector<uint8_t>& out_payload, int timeout_ms) {
    std::vector<uint8_t> first(65536);
    int xfer = 0;
    int rc = 0;
    // Skip any stray 0-byte ZLP before header
    for (int attempt = 0; attempt < 3; ++attempt) {
        rc = libusb_bulk_transfer(usb_dev_, ep_in_, first.data(), static_cast<int>(first.size()), &xfer, timeout_ms);
        if (rc != 0) {
            last_error_ = std::string("USB bulk IN header failed: ") + libusb_strerror(static_cast<libusb_error>(rc));
            return false;
        }
        if (xfer > 0) break;
    }
    if (xfer < 12) {
        last_error_ = "Short PTP container header: " + std::to_string(xfer) + " bytes";
        return false;
    }

    uint32_t total = Le32(first.data() + 0);
    out_type = Le16(first.data() + 4);
    out_code = Le16(first.data() + 6);
    out_txid = Le32(first.data() + 8);
    if (total < 12 || total > 2*1024*1024) {
        last_error_ = "Invalid PTP container length: " + std::to_string(total);
        return false;
    }

    size_t payload_len = static_cast<size_t>(total) - 12;
    out_payload.resize(payload_len);
    size_t got_payload = std::min<size_t>(payload_len, static_cast<size_t>(xfer - 12));
    if (got_payload > 0) {
        std::memcpy(out_payload.data(), first.data() + 12, got_payload);
    }

    size_t total_received = static_cast<size_t>(xfer);
    while (got_payload < payload_len) {
        int want = static_cast<int>(std::min<size_t>(65536, payload_len - got_payload));
        int n = 0;
        rc = libusb_bulk_transfer(usb_dev_, ep_in_, out_payload.data() + got_payload, want, &n, timeout_ms);
        if (rc != 0) {
            last_error_ = std::string("USB bulk IN data failed: ") + libusb_strerror(static_cast<libusb_error>(rc));
            return false;
        }
        if (n <= 0) { last_error_ = "Short USB read"; return false; }
        got_payload += static_cast<size_t>(n);
        total_received += static_cast<size_t>(n);
    }

    // Consume trailing ZLP if the last bulk transfer filled an exact multiple of max_pkt_in_
    if (total > 0 && (total % max_pkt_in_) == 0 && total_received == total) {
        // Only consume if the camera actually sends a ZLP (very short timeout? NO:
        // Nikon D5100 PTP does NOT always send ZLP on exact multiples of 512 when container header carries exact length;
        // and our top loop already skips a 0-byte read before the next RESP container!).
    }
    return true;
}

bool D5100UsbHardware::PtpNoData(uint16_t op, const std::vector<uint32_t>& params, uint16_t* rc_out) {
    uint32_t tx = (op == 0x1002) ? 0U : ++txid_;
    if (!SendContainer(1, op, tx, params.data(), static_cast<int>(params.size()), nullptr, 0)) {
        return false;
    }
    uint16_t type = 0, code = 0;
    uint32_t rtx = 0;
    std::vector<uint8_t> resp;
    if (!RecvContainer(type, code, rtx, resp)) return false;
    if (type != 3) {
        last_error_ = "Expected PTP RESP (3) for " + Hex16(op) + ", got type=" + std::to_string(type);
        return false;
    }
    if (rc_out) *rc_out = code;
    return true;
}

bool D5100UsbHardware::PtpReadData(uint16_t op, const std::vector<uint32_t>& params,
                                   std::vector<uint8_t>& data_out, uint16_t* rc_out) {
    uint32_t tx = ++txid_;
    if (!SendContainer(1, op, tx, params.data(), static_cast<int>(params.size()), nullptr, 0)) {
        return false;
    }
    uint16_t type = 0, code = 0;
    uint32_t rtx = 0;
    std::vector<uint8_t> payload;
    if (!RecvContainer(type, code, rtx, payload, 15000)) return false;

    if (type == 3) {
        // Camera returned RESP without DATA (error response)
        data_out.clear();
        if (rc_out) *rc_out = code;
        if (code != 0x2001) {
            last_error_ = "PTP ReadData " + Hex16(op) + " returned rc=" + Hex16(code);
            return false;
        }
        return true;
    }
    if (type != 2) {
        last_error_ = "Expected PTP DATA (2) for " + Hex16(op) + ", got type=" + std::to_string(type);
        return false;
    }
    data_out.swap(payload);

    uint16_t rtype = 0, rcode = 0;
    uint32_t rtx2 = 0;
    std::vector<uint8_t> rpay;
    if (!RecvContainer(rtype, rcode, rtx2, rpay, 15000)) return false;
    if (rc_out) *rc_out = rcode;
    if (rtype != 3 || rcode != 0x2001) {
        last_error_ = "PTP ReadData " + Hex16(op) + " resp type=" + std::to_string(rtype) + " rc=" + Hex16(rcode);
        return false;
    }
    return true;
}

bool D5100UsbHardware::PtpWriteData(uint16_t op, const std::vector<uint32_t>& params,
                                    const uint8_t* data, size_t len, uint16_t* rc_out) {
    uint32_t tx = ++txid_;
    if (!SendContainer(1, op, tx, params.data(), static_cast<int>(params.size()), nullptr, 0)) {
        return false;
    }
    if (!SendContainer(2, op, tx, nullptr, 0, data, len)) {
        return false;
    }
    uint16_t rtype = 0, rcode = 0;
    uint32_t rtx = 0;
    std::vector<uint8_t> rpay;
    if (!RecvContainer(rtype, rcode, rtx, rpay, 15000)) return false;
    if (rc_out) *rc_out = rcode;
    if (rtype != 3 || rcode != 0x2001) {
        last_error_ = "PTP WriteData " + Hex16(op) + " resp type=" + std::to_string(rtype) + " rc=" + Hex16(rcode);
        return false;
    }
    return true;
}

bool D5100UsbHardware::MemRead(uint32_t addr, uint32_t len, std::vector<uint8_t>& out) {
    out.clear();
    out.reserve(len);
    uint32_t off = 0;
    while (off < len) {
        uint32_t chunk = std::min<uint32_t>(96U * RAW_STRIDE16, len - off); // 958,464 B < 1 MiB
        std::vector<uint8_t> part;
        if (!PtpReadData(0xFE34, {addr + off, chunk, 0U}, part)) return false;
        if (part.size() != chunk) { last_error_ = "Short D5100 block"; return false; }
        out.insert(out.end(), part.begin(), part.end());
        off += chunk;
    }
    return true;
}

bool D5100UsbHardware::MemWrite(uint32_t addr, const uint8_t* data, size_t len) {
    uint32_t rel = addr - PARAM_BASE; // unsigned 32-bit wraparound per hardware contract
    return PtpWriteData(0xFD31, {rel, static_cast<uint32_t>(len), 0U}, data, len);
}

bool D5100UsbHardware::GetProp(uint32_t prop, std::vector<uint8_t>& out) {
    return PtpReadData(0x1015, {prop}, out);
}

bool D5100UsbHardware::SetProp(uint32_t prop, const std::vector<uint8_t>& val) {
    return PtpWriteData(0x1016, {prop}, val.data(), val.size());
}

bool D5100UsbHardware::DeviceReady() {
    for (int i = 0; i < 60; ++i) {
        uint16_t rc = 0;
        if (!PtpNoData(0x90C8, {}, &rc)) return false;
        if (rc == 0x2001) return true;
        if (rc != 0x2019) {
            last_error_ = "DeviceReady unexpected rc=" + Hex16(rc);
            return false;
        }
        SleepMs(50);
    }
    last_error_ = "DeviceReady timeout";
    return false;
}

bool D5100UsbHardware::ExecMbox(uint32_t cmd, uint32_t count, uint32_t apgc, MboxStatus* out) {
    if (mock_mode_) {
        if (out) {
            out->state = (cmd == 4) ? 4U : 1U;
            out->last_cmd = cmd;
            out->dt_ms = 120U;
            out->therm_raw = 0x01E0;
            out->lv_rem_sec = 30000U;
        }
        last_temp_c_ = 22.0;
        return true;
    }
    uint8_t mb[16];
    PutBe32(mb + 0, cmd);
    PutBe32(mb + 4, count);
    // Keep both gain fields in the on-camera mailbox ABI.
    PutBe32(mb + 8, apgc);
    PutBe32(mb + 12, apgc);
    if (!MemWrite(MBOX_ADDR, mb, sizeof(mb))) return false;

    uint8_t trig[4];
    PutBe32(trig, PAYLOAD_ADDR);
    if (!MemWrite(TRIGGER_ADDR, trig, sizeof(trig))) return false;

    std::vector<uint8_t> st;
    if (!MemRead(MBOX_ADDR + 0x20U, 32, st)) return false;
    if (st.size() < 32) {
        last_error_ = "Short mailbox status readback";
        return false;
    }

    MboxStatus ms;
    ms.state      = Be32(st.data() + 0);
    ms.seq        = Be32(st.data() + 4);
    ms.last_cmd   = Be32(st.data() + 8);
    ms.dt_ms      = Be32(st.data() + 12);
    ms.irq53      = Be32(st.data() + 16);
    ms.irq31      = Be32(st.data() + 20);
    ms.therm_raw  = Be32(st.data() + 24);
    ms.lv_rem_sec = Be32(st.data() + 28);
    last_temp_c_ = ThermToC(ms.therm_raw);
    if (out) *out = ms;
    if (ms.state == 2U || (cmd >= 7 && cmd <= 10 && ms.last_cmd != cmd)) {
        last_error_ = "Mailbox did not acknowledge cmd=" + std::to_string(cmd);
        return false;
    }
    return true;
}

bool D5100UsbHardware::Integrate(ShutterTiming timing, uint32_t apgc, const std::function<bool()>& abort) {
    if (!is_open_ || !timing.packet) {
        last_error_ = "Camera closed or invalid shutter timing";
        return false;
    }
    if (mock_mode_) return true;
    MboxStatus status;
    const uint32_t arm = timing.hold_ms ? 9 : 7;
    if (!ExecMbox(arm, timing.packet, apgc, &status)) return false;
    if (status.state != 1) {
        last_error_ = "D5100 did not arm the exposure";
        return false;
    }
    const int64_t start = NowMs();
    uint32_t seq = status.seq;
    uint32_t cmd = timing.hold_ms ? 10 : 8;
    bool cancelled = false;
    for (;;) {
        cancelled = cancelled || (abort && abort());
        const uint32_t target = cmd == 10 && !cancelled ? timing.hold_ms : 0;
        if (!ExecMbox(cmd, target, 0, &status)) return false;
        const auto elapsed = NowMs() - start;
        if (status.seq != ++seq || elapsed > timing.seconds * 1020 + 5000) {
            last_error_ = "Stale or late shutter response";
            return false;
        }
        if (status.state == 1U) {
            if (!cancelled && elapsed + 100 < timing.seconds * 980) {
                last_error_ = "Frame arrived too early for the requested integration";
                return false;
            }
            return true;
        }
        if (status.state == 5 && target) continue;
        if (status.state != 3) {
            last_error_ = "Unexpected shutter state";
            return false;
        }
        cmd = 8;
    }
}

bool D5100UsbHardware::Open(int gain) {
    if (is_open_) return true;
    last_error_.clear();

    if (mock_mode_) {
        is_open_ = true;
        last_temp_c_ = 22.0;
        return true;
    }

    {
    static constexpr uint8_t bundled[] = {143,254,142,255,23,132,23,133,23,129,159,136,143,157,112,76,159,137,104,0,9,20,159,138,206,117,16,92,159,139,206,117,13,168,4,145,159,130,239,86,1,16,20,33,210,79,159,130,239,86,0,0,4,33,192,19,170,49,226,57,192,67,170,49,227,4,159,140,206,117,12,168,151,12,159,130,239,86,1,12,4,34,192,19,170,50,226,4,159,140,206,117,13,54,151,12,192,115,170,49,227,4,159,140,206,117,11,136,151,12,192,131,170,49,227,4,159,140,206,117,12,96,151,12,192,147,170,49,227,4,159,140,206,117,11,136,151,12,192,163,170,49,227,4,159,140,206,117,12,56,151,12,192,83,170,49,227,4,159,140,206,117,13,58,151,12,159,140,206,117,13,54,151,12,192,1,194,13,16,161,195,13,17,161,159,128,143,128,196,113,6,1,176,33,192,50,130,33,192,18,170,33,226,4,159,140,206,117,13,54,151,12,4,129,159,130,0,29,154,216,170,33,226,4,159,140,206,117,13,54,151,12,197,141,0,129,159,130,0,29,155,184,170,33,226,4,159,140,206,117,13,54,151,12,159,133,104,0,13,12,194,134,159,128,143,150,78,165,6,1,192,226,170,33,226,3,193,18,170,33,227,20,4,81,159,130,0,16,0,4,170,33,227,14,192,20,201,92,209,180,168,12,227,9,193,116,205,252,209,175,139,199,192,20,204,156,209,171,168,7,226,7,209,166,165,246,227,223,159,140,206,117,13,54,151,12,193,132,205,252,209,159,23,144,131,239,159,160,159,129,206,117,15,240,20,129,159,129,206,117,16,36,197,141,16,129,7,144,159,160,159,132,103,0,1,248,159,133,239,86,1,32,192,118,209,186,159,130,103,0,1,248,155,1,64,0,20,33,164,66,159,129,64,0,64,0,192,83,20,33,164,66,165,243,227,252,192,17,20,33,155,1,63,255,210,46,159,134,206,117,13,216,159,135,143,236,217,20,209,166,192,17,159,130,239,86,1,12,20,33,210,42,159,130,239,86,0,8,4,33,209,178,192,102,209,101,139,181,209,190,209,195,155,6,2,88,209,103,210,39,159,140,206,117,13,58,151,12,210,23,159,130,239,86,0,12,4,33,209,159,192,102,209,82,159,128,239,86,0,6,5,1,159,130,206,117,13,198,21,33,159,128,239,86,0,4,5,1,159,130,206,117,13,194,21,33,139,181,209,155,209,160,155,6,2,88,209,68,139,181,193,129,166,21,209,147,209,152,155,6,2,88,209,60,139,181,209,141,159,132,231,206,192,0,209,147,209,142,194,13,0,161,194,77,16,161,159,128,239,86,0,0,4,1,192,146,170,33,227,24,4,149,202,166,209,25,4,145,172,81,170,22,236,1,224,250,194,77,0,165,164,21,194,13,0,161,170,21,227,13,192,4,192,101,159,140,0,18,81,80,151,28,4,145,194,141,16,161,159,140,206,117,13,58,151,12,159,140,206,117,13,54,151,12,159,128,239,86,0,4,4,7,194,141,0,165,194,214,4,145,172,81,170,23,236,8,208,240,165,246,227,249,192,81,159,140,206,117,13,64,151,12,209,172,207,6,194,77,0,165,192,39,166,117,194,13,0,161,170,21,236,8,208,222,165,246,227,249,192,49,159,140,206,117,13,64,151,12,170,21,226,2,192,33,224,1,192,17,23,1,209,90,155,6,1,144,208,219,155,6,1,144,208,216,209,152,7,1,159,140,206,117,13,64,151,12,159,130,239,86,1,12,4,33,192,19,170,49,226,4,159,140,206,117,13,62,151,12,209,124,159,134,206,117,14,8,159,135,143,236,218,112,208,235,159,132,239,86,1,32,159,133,103,0,1,248,192,118,208,220,155,1,63,252,209,97,209,47,192,1,208,244,192,102,208,167,139,181,194,65,166,21,208,254,209,3,155,6,2,88,208,167,23,144,131,239,159,160,159,129,0,29,154,216,20,129,159,129,0,29,155,184,197,141,16,129,7,144,159,160,194,134,208,143,193,116,205,220,208,136,193,132,205,220,208,133,192,1,159,130,239,86,1,12,20,33,224,4,192,33,224,3,192,17,224,1,192,65,159,130,239,86,0,32,20,33,164,66,4,33,164,17,20,33,164,66,159,131,239,86,0,0,4,49,20,33,164,66,4,145,159,131,239,86,1,16,4,51,172,49,20,33,164,66,195,13,1,161,20,33,164,66,194,13,0,161,20,33,164,66,159,131,143,157,23,32,5,49,20,33,164,66,159,131,143,150,14,132,5,49,20,33,7,129,7,133,7,132,140,255,141,127,159,128,0,18,174,194,179,16,151,32,4,0,0,0,0,0,1,0,0,0,0,0,4,1,0,0,0,0,0,0,64,0,4,0,4,0,0,0,0,0,1,0,0,0,0,0,20,0,0,0,0,0,1,0,0,0,0,0,87,2,88,0,90,0,91,0,92,0,103,0,104,0,106,0,114,168,118,84,123,48,143,5,228,2,19,80,20,1,21,0,22,0,23,0,24,0,25,0,35,7,41,84,0,0,0,0,87,130,88,52,90,80,91,2,92,12,103,176,104,1,106,32,143,21,19,50,20,232,21,0,22,128,23,14,24,68,25,116,35,23,41,20,0,0,0,0,192,20,202,188,151,140,31,64,159,160,151,32,23,129,23,6,215,247,165,246,227,253,7,6,7,129,151,32,23,129,23,6,194,13,0,165,192,39,166,117,194,13,0,161,170,21,236,3,215,231,165,246,227,249,7,6,7,129,151,32,155,1,117,48,159,130,143,150,14,132,21,33,159,130,143,150,15,132,21,33,192,1,159,128,143,157,23,24,20,1,4,145,159,128,143,150,15,108,20,1,151,32,4,65,20,81,164,68,164,69,165,246,227,250,151,32,23,129,23,7,6,100,168,4,226,10,164,22,6,101,164,22,23,6,159,140,0,18,81,80,151,28,7,6,224,243,7,4,193,37,159,140,0,18,84,12,151,28,7,129,151,32,199,130,170,33,236,1,199,129,180,49,159,128,143,239,178,0,4,5,155,2,196,138,166,37,166,21,194,196,192,134,224,2,192,4,192,198,159,140,0,18,82,42,151,12,159,140,0,30,169,82,151,12,159,130,64,0,210,0,159,131,64,0,211,0,155,6,39,0,197,13,17,38,17,54,155,1,40,0,199,77,16,33,16,49,196,141,16,36,139,65,166,97,16,49,155,1,76,44,196,13,17,33,17,49,155,5,192,1,155,6,1,1,224,34,159,130,64,0,210,0,159,131,64,0,211,0,155,1,29,64,197,13,17,33,17,49,155,1,30,64,199,77,16,33,16,49,159,132,41,194,112,0,196,141,16,36,159,132,41,194,141,64,16,52,155,1,204,40,196,13,17,33,17,49,155,5,192,3,155,6,1,3,155,1,16,0,159,130,64,0,216,64,21,33,159,130,64,0,192,16,21,37,159,130,64,0,0,16,21,38,151,32,159,130,64,0,192,64,192,67,21,33,164,34,165,243,227,252,151,32,23,129,192,4,192,69,159,140,0,18,81,80,151,28,192,70,215,57,7,129,151,32,23,129,139,181,192,193,166,21,215,141,215,146,155,6,1,144,215,54,192,4,192,101,159,140,0,18,81,80,151,28,7,129,151,32,143,254,142,255,23,132,23,133,23,129,23,144,131,239,159,160,159,130,206,117,16,124,4,33,164,17,20,33,7,144,159,160,7,129,7,133,7,132,140,255,141,127,159,140,0,29,154,216,151,12,0,0,143,254,142,255,23,132,23,133,23,129,159,138,206,117,16,92,23,144,131,239,159,160,195,13,1,161,164,17,195,13,17,161,7,144,159,160,7,129,7,133,7,132,140,255,141,127,159,140,0,29,155,184,151,12,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0};
    static_assert(sizeof(bundled) == PAYLOAD_SIZE);
    payload_.assign(bundled, bundled + sizeof(bundled));
        // Guard against installing the older, same-sized payload without the timed hold commands.
        if (crc32(0, payload_.data(), payload_.size()) != 0x3CA90A1AUL) {
            last_error_ = "D5100 payload version mismatch. Rebuild the driver and payload together.";
            return false;
        }
    }

    if (!UsbOpenDevice()) return false;

    try {
        uint16_t rc = 0;
        if (!PtpNoData(0x1002, {1U}, &rc) || (rc != 0x2001 && rc != 0x201E)) {
            if (last_error_.empty()) last_error_ = "OpenSession(0x1002) failed rc=" + Hex16(rc);
            Close();
            return false;
        }
        session_open_ = true;

        std::vector<uint8_t> lv_before;
        if (!GetProp(0x500E, orig_mode_) || !GetProp(0xD10B, orig_media_) || !GetProp(0xD1A2, lv_before)) {
            Close();
            return false;
        }

        if (!PtpNoData(0x90C2, {1U}, &rc) || (rc != 0x2001 && rc != 0xA003)) {
            if (last_error_.empty()) last_error_ = "ChangeCameraMode(1) failed rc=" + Hex16(rc);
            Close();
            return false;
        }
        pc_active_ = true;
        if (!DeviceReady()) { Close(); return false; }

        if (orig_mode_.size() >= 2 && Le16(orig_mode_.data()) != 1) {
            if (!SetProp(0x500E, {1, 0})) { Close(); return false; }
            mode_changed_ = true;
            SleepMs(300);
            if (!DeviceReady()) { Close(); return false; }
        }
        if (!GetProp(0x500D, orig_shutter_)) { Close(); return false; }
        if (orig_shutter_.size() >= 4 && Le32(orig_shutter_.data()) == 0xFFFFFFFFU) {
            std::vector<uint8_t> s(4);
            PutLe32(s.data(), 1000U);
            if (!SetProp(0x500D, s)) { Close(); return false; }
            shutter_changed_ = true;
            SleepMs(200);
            if (!DeviceReady()) { Close(); return false; }
        }
        if (!orig_media_.empty() && orig_media_[0] != 1) {
            if (!SetProp(0xD10B, {1})) { Close(); return false; }
            media_changed_ = true;
            SleepMs(300);
            if (!DeviceReady()) { Close(); return false; }
        }
        if (lv_before.empty() || lv_before[0] != 1) {
            if (!PtpNoData(0x9201, {}, &rc) || rc != 0x2001) {
                if (last_error_.empty()) last_error_ = "StartLiveView(0x9201) failed rc=" + Hex16(rc);
                Close();
                return false;
            }
            lv_started_ = true;
            if (!DeviceReady()) { Close(); return false; }
            for (int i = 0; i < 20; ++i) {
                SleepMs(100);
                std::vector<uint8_t> lv;
                if (GetProp(0xD1A2, lv) && !lv.empty() && lv[0] == 1) break;
            }
        }
        if (!SetProp(0xD1A3, {3})) { Close(); return false; }
        zoom_changed_ = true;
        if (!DeviceReady()) { Close(); return false; }
        SleepMs(350);
        for (int i = 0; i < 10; ++i) {
            std::vector<uint8_t> jpeg;
            if (PtpReadData(0x9203, {}, jpeg)) break;
            SleepMs(100);
        }

        if (!PtpNoData(0xFC01, {0U, 0U, 0U}, &rc) || (rc != 0x2001 && rc != 0x201E)) {
            if (last_error_.empty()) last_error_ = "Service mode 0xFC01 failed rc=" + Hex16(rc);
            Close();
            return false;
        }
        svc_active_ = true;

        std::vector<uint8_t> pb;
        if (!MemRead(0x8FEFB200U, 4, pb) || pb.size() < 4 || Be32(pb.data()) != PARAM_BASE) {
            last_error_ = "Firmware mismatch (requires Nikon D5100 v1.01b): " +
                          (pb.size() >= 4 ? Hex32(Be32(pb.data())) : "short read");
            Close();
            return false;
        }

        // Auto-recover if a previous session exited abnormally while resident MODE 0 was still active
        std::vector<uint8_t> act;
        if (MemRead(MBOX_ADDR + 0x10CU, 4, act) && act.size() >= 4 && Be32(act.data()) == 1U) {
            std::fprintf(stderr, "[frelit] Stale resident MODE 0 session detected; running CMD_CLEANUP auto-recovery...\n");
            MboxStatus cst;
            if (ExecMbox(4, 0, 0, &cst)) {
                lv_started_ = true;
                SleepMs(350);
                std::fprintf(stderr, "[frelit] Stale resident session recovered to MODE 1.\n");
            }
        }

        if (!MemRead(PAYLOAD_ADDR, PAYLOAD_SIZE, orig_staging_) || orig_staging_.size() != PAYLOAD_SIZE) {
            Close();
            return false;
        }
        if (!MemWrite(PAYLOAD_ADDR, payload_.data(), payload_.size())) {
            Close();
            return false;
        }
        std::vector<uint8_t> verify;
        if (!MemRead(PAYLOAD_ADDR, PAYLOAD_SIZE, verify) || verify != payload_) {
            last_error_ = "Payload RAM verification mismatch";
            Close();
            return false;
        }

        MboxStatus st;
        if (!ExecMbox(1, 1, GainToApgc(gain), &st)) {
            Close();
            return false;
        }
        resident_active_ = true;
        is_open_ = true;
        std::fprintf(stderr, "[frelit] Nikon D5100 native 14-bit MODE 0 READY (dt=%ums, temp=%.1fC, mirrorHold=%us)\n",
                     st.dt_ms, last_temp_c_, st.lv_rem_sec);
        return true;
    } catch (...) {
        last_error_ = "Unexpected exception in D5100UsbHardware::Open";
        Close();
        return false;
    }
}

void D5100UsbHardware::Close() {
    if (mock_mode_) {
        is_open_ = false;
        return;
    }
    if (usb_dev_) {
        if (resident_active_) {
            MboxStatus st;
            if (ExecMbox(4, 0, 0, &st)) {
                resident_active_ = false;
                std::fprintf(stderr, "[frelit] CMD_CLEANUP ok (MODE 1 + EI_SEL2 + 6700 + IRQs restored).\n");
            } else {
                std::fprintf(stderr, "[frelit] CMD_CLEANUP error: %s\n", last_error_.c_str());
            }
        }
        if (!orig_staging_.empty() && !resident_active_ && svc_active_) {
            if (MemWrite(PAYLOAD_ADDR, orig_staging_.data(), orig_staging_.size())) {
                std::vector<uint8_t> chk;
                bool ok = MemRead(PAYLOAD_ADDR, PAYLOAD_SIZE, chk) && (chk == orig_staging_);
                std::fprintf(stderr, "[frelit] Staging restored=%s\n", ok ? "true" : "false");
            }
            orig_staging_.clear();
        }
        if (svc_active_) { PtpNoData(0xFC02, {0U, 0U, 0U}); svc_active_ = false; }
        if (zoom_changed_) { SetProp(0xD1A3, {0}); DeviceReady(); zoom_changed_ = false; }
        if (lv_started_) { PtpNoData(0x9202, {}); DeviceReady(); lv_started_ = false; }
        if (media_changed_ && !orig_media_.empty()) { SetProp(0xD10B, orig_media_); DeviceReady(); media_changed_ = false; }
        if (shutter_changed_ && !orig_shutter_.empty()) { SetProp(0x500D, orig_shutter_); DeviceReady(); shutter_changed_ = false; }
        if (mode_changed_ && !orig_mode_.empty()) { SetProp(0x500E, orig_mode_); DeviceReady(); mode_changed_ = false; }
        if (pc_active_) { PtpNoData(0x90C2, {0U}); pc_active_ = false; }
        {
            std::vector<uint8_t> lv;
            if (GetProp(0xD1A2, lv) && !lv.empty()) {
                std::fprintf(stderr, "[frelit] Camera standby verified: lv=%u\n", lv[0]);
            }
        }
        if (session_open_) { PtpNoData(0x1003, {}); session_open_ = false; }
        UsbCloseDevice();
    }
    is_open_ = false;
}


bool D5100UsbHardware::ReadMainFrame(int start_x, int start_y, int num_x, int num_y, int bin,
                                     double mock_dur_sec, std::vector<uint16_t>& out) {
    if (bin < 1 || bin > MAIN_MAX_BIN || start_x < 0 || start_x >= MAIN_WIDTH ||
        start_y < 0 || start_y >= MAIN_HEIGHT || num_x < 1 || num_y < 1 ||
        num_x > (MAIN_WIDTH - start_x) / bin || num_y > (MAIN_HEIGHT - start_y) / bin) {
        last_error_ = "Main readout window is outside the active image area";
        return false;
    }
    if (mock_mode_) {
        return false;
    }
    std::vector<uint8_t> raw;
    uint32_t addr = MAIN_BUF + static_cast<uint32_t>(MAIN_ROW0 + start_y) * RAW_STRIDE16;
    if (!MemRead(addr, static_cast<uint32_t>(num_y * bin) * RAW_STRIDE16, raw)) return false;

    if (bin != 1) return false;
    out.resize(static_cast<size_t>(num_x) * num_y);
    return ::frelit_unpack(raw.data(), raw.size(), start_x, num_x, num_y, out.data(), out.size());
}

} // namespace frelit
