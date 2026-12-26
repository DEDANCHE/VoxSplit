#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

namespace voxsplit {

struct WavHeaderSpec {
    uint32_t sampleRate{48000};
    uint16_t channels{2};
    uint16_t bitsPerSample{16};
};

inline void writeLe16(std::ofstream& out, uint16_t value) {
    const char bytes[2] = {
        static_cast<char>(value & 0xFFu),
        static_cast<char>((value >> 8) & 0xFFu)
    };
    out.write(bytes, 2);
}

inline void writeLe32(std::ofstream& out, uint32_t value) {
    const char bytes[4] = {
        static_cast<char>(value & 0xFFu),
        static_cast<char>((value >> 8) & 0xFFu),
        static_cast<char>((value >> 16) & 0xFFu),
        static_cast<char>((value >> 24) & 0xFFu)
    };
    out.write(bytes, 4);
}

inline float sanitizeSample(float s) {
    return std::isfinite(s) ? std::clamp(s, -1.0f, 1.0f) : 0.0f;
}

inline bool writeWavHeader(std::ofstream& out, const WavHeaderSpec& spec, uint32_t frameCount) {
    if (!out.is_open() || spec.channels == 0 || spec.sampleRate == 0) return false;
    if (spec.bitsPerSample != 16 && spec.bitsPerSample != 24) return false;

    const uint16_t blockAlign = static_cast<uint16_t>(spec.channels * (spec.bitsPerSample / 8));
    if (blockAlign == 0) return false;
    const uint32_t maxFrames = (std::numeric_limits<uint32_t>::max() - 36u) / blockAlign;
    if (frameCount > maxFrames) return false;

    const uint32_t byteRate = spec.sampleRate * blockAlign;
    const uint32_t dataSize = frameCount * blockAlign;
    const uint32_t riffSize = 36u + dataSize;

    out.write("RIFF", 4);
    writeLe32(out, riffSize);
    out.write("WAVE", 4);

    out.write("fmt ", 4);
    writeLe32(out, 16u);
    writeLe16(out, 1u); // PCM
    writeLe16(out, spec.channels);
    writeLe32(out, spec.sampleRate);
    writeLe32(out, byteRate);
    writeLe16(out, blockAlign);
    writeLe16(out, spec.bitsPerSample);

    out.write("data", 4);
    writeLe32(out, dataSize);
    return static_cast<bool>(out);
}

inline bool writeWavPcm(
    const std::string& path,
    const std::vector<float>& left,
    const std::vector<float>& right,
    uint32_t sampleRate,
    uint16_t bitsPerSample
) {
    const size_t frames = std::min(left.size(), right.size());
    if (frames == 0 || (bitsPerSample != 16 && bitsPerSample != 24)) return false;

    const uint32_t blockAlign = 2u * static_cast<uint32_t>(bitsPerSample / 8u);
    const size_t maxFrames = static_cast<size_t>((std::numeric_limits<uint32_t>::max() - 36u) / blockAlign);
    if (frames > maxFrames) return false;

    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out.is_open()) return false;

    const WavHeaderSpec spec{sampleRate, 2u, bitsPerSample};
    if (!writeWavHeader(out, spec, static_cast<uint32_t>(frames))) return false;

    constexpr size_t kBufferCapacity = 64u * 1024u;
    std::vector<char> buf;
    buf.reserve(kBufferCapacity);

    auto flushBuf = [&]() {
        if (!buf.empty()) {
            out.write(buf.data(), static_cast<std::streamsize>(buf.size()));
            buf.clear();
        }
    };

    if (bitsPerSample == 16) {
        for (size_t i = 0; i < frames; ++i) {
            const float samples[2] = {sanitizeSample(left[i]), sanitizeSample(right[i])};
            for (float s : samples) {
                const int32_t pcm = std::clamp(static_cast<int32_t>(std::lrintf(s * 32767.0f)), -32768, 32767);
                const uint16_t u = static_cast<uint16_t>(pcm);
                buf.push_back(static_cast<char>(u & 0xFFu));
                buf.push_back(static_cast<char>((u >> 8) & 0xFFu));
            }
            if (buf.size() >= kBufferCapacity - 8u) flushBuf();
        }
    } else {
        for (size_t i = 0; i < frames; ++i) {
            const float samples[2] = {sanitizeSample(left[i]), sanitizeSample(right[i])};
            for (float s : samples) {
                const int32_t pcm = std::clamp(
                    static_cast<int32_t>(std::lrintf(s * 8388607.0f)),
                    -8388608,
                    8388607
                );
                buf.push_back(static_cast<char>(pcm & 0xFF));
                buf.push_back(static_cast<char>((pcm >> 8) & 0xFF));
                buf.push_back(static_cast<char>((pcm >> 16) & 0xFF));
            }
            if (buf.size() >= kBufferCapacity - 12u) flushBuf();
        }
    }
    flushBuf();
    return static_cast<bool>(out);
}

} // namespace voxsplit
