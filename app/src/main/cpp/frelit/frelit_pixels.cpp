// C++ port of FReLIT-D5100-Main android/rust/lib.rs (v1.3.0).
// Kept byte-exact with the Rust reference so the firmware payload and Android
// transport stay in sync without requiring a Rust toolchain in this project.
// Required Notice: Copyright (c) 2026 Narrowcat (https://github.com/Narrowcat/FReLIT-CMOS)
// Licensed under PolyForm Noncommercial 1.0.0 (see third_party/frelit/LICENSE).
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace {

constexpr size_t STRIDE = 9984;
constexpr size_t WIDTH = 4928;
constexpr size_t HEIGHT = 3264;

bool unpack(const uint8_t* rows, size_t len, size_t x, size_t w, size_t h, uint16_t* out, size_t count) {
    if (w == 0 || h == 0 || w > WIDTH || h > HEIGHT || x > WIDTH - w ||
        len != h * STRIDE || count != w * h) {
        return false;
    }
    const size_t first = (x + 8) * 2;
    for (size_t y = 0; y < h; ++y) {
        const uint8_t* row = rows + y * STRIDE;
        uint16_t* dst = out + y * w;
        for (size_t px = 0; px < w; ++px) {
            const uint8_t* s = row + first + px * 2;
            dst[px] = static_cast<uint16_t>((static_cast<uint16_t>(s[0]) << 8 | s[1]) & 0x3FFF);
        }
    }
    return true;
}

} // namespace

extern "C" {

bool frelit_unpack(const uint8_t* raw, size_t len, size_t x, size_t width, size_t height,
                   uint16_t* out, size_t count) {
    if (raw == nullptr || out == nullptr || len > STRIDE * HEIGHT || count > WIDTH * HEIGHT) {
        return false;
    }
    return unpack(raw, len, x, width, height, out, count);
}

uint32_t frelit_gain(int32_t value) {
    const int32_t clamped = std::clamp(value, 0, 300);
    return static_cast<uint32_t>(clamped * 120 / 300);
}

double frelit_temperature(uint32_t value) {
    const double c = std::clamp(22.0 + (480.0 - static_cast<double>(value)) * 33.0 / 233.0, -10.0, 80.0);
    return std::round(c * 10.0) / 10.0;
}

uint32_t frelit_shutter(double seconds, double* actual, uint32_t* hold) {
    *actual = 0.0;
    *hold = 0;
    if (!(seconds >= 0.0 && seconds <= 3600.0)) return 0;
    constexpr uint32_t FRAME = 3450;
    uint32_t lines = static_cast<uint32_t>(std::max(8.0, std::round(seconds * 1e6 / 29.0)));
    uint32_t blocks = 0;
    if (seconds >= 0.4) {
        const uint32_t span = 3 * FRAME - 1;
        const uint32_t over = lines > span ? lines - span : 0;
        blocks = (over + 999) / 1000;
    }
    const uint32_t shortLines = lines - 1000 * blocks;
    uint32_t frames = shortLines / FRAME;
    uint32_t fine;
    const uint32_t rem = shortLines % FRAME;
    if (rem <= 3) {
        frames -= 1;
        fine = FRAME - 1;
    } else if (rem <= 7) {
        fine = 8;
    } else {
        fine = rem;
    }
    *actual = static_cast<double>(blocks * 1000 + frames * FRAME + fine) * 29.0 / 1e6;
    *hold = blocks * 29;
    const uint32_t fw = static_cast<uint16_t>(frames);
    const uint32_t sw = static_cast<uint16_t>(FRAME - fine);
    return ((fw & 0xFF) << 24 | (fw >> 8) << 16) | ((sw & 0xFF) << 8 | (sw >> 8));
}

} // extern "C"
