#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <string>
#include <vector>

namespace voxsplit {

inline std::string estimateKey(const std::vector<float>& mono, int sampleRate) {
    if (sampleRate <= 0 || mono.size() < static_cast<size_t>(sampleRate / 2)) {
        return "N/A";
    }

    static constexpr std::array<const char*, 12> kPitchNames = {
        "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
    };
    // Krumhansl-Schmuckler major & minor pitch-class profiles
    static constexpr std::array<float, 12> kMajorProfile = {
        6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f,
        2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f
    };
    static constexpr std::array<float, 12> kMinorProfile = {
        6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f,
        2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f
    };

    // Cap analysis length to ~15 seconds for speed
    const size_t maxSamples = std::min(mono.size(), static_cast<size_t>(sampleRate) * 15u);
    std::array<float, 12> chroma{};
    constexpr double kPi = 3.14159265358979323846;

    // Goertzel energy across octaves 3..5 (C3..B5)
    for (int octave = 3; octave <= 5; ++octave) {
        for (int pc = 0; pc < 12; ++pc) {
            const int midi = (octave + 1) * 12 + pc;
            const double freq = 440.0 * std::pow(2.0, (midi - 69) / 12.0);
            if (freq >= 0.45 * static_cast<double>(sampleRate)) continue;

            const double omega = 2.0 * kPi * freq / static_cast<double>(sampleRate);
            const double coeff = 2.0 * std::cos(omega);
            double q1 = 0.0;
            double q2 = 0.0;
            for (size_t i = 0; i < maxSamples; ++i) {
                const double q0 = coeff * q1 - q2 + static_cast<double>(mono[i]);
                q2 = q1;
                q1 = q0;
            }
            const double power = q1 * q1 + q2 * q2 - coeff * q1 * q2;
            if (power > 0.0) {
                chroma[static_cast<size_t>(pc)] += static_cast<float>(std::sqrt(power));
            }
        }
    }

    auto correlate = [](const std::array<float, 12>& a, const std::array<float, 12>& b, size_t shift) -> float {
        float meanA = 0.0f;
        float meanB = 0.0f;
        for (size_t i = 0; i < 12; ++i) {
            meanA += a[i];
            meanB += b[i];
        }
        meanA /= 12.0f;
        meanB /= 12.0f;

        float num = 0.0f;
        float denA = 0.0f;
        float denB = 0.0f;
        for (size_t i = 0; i < 12; ++i) {
            const float da = a[(i + shift) % 12] - meanA;
            const float db = b[i] - meanB;
            num += da * db;
            denA += da * da;
            denB += db * db;
        }
        const float den = std::sqrt(denA * denB);
        return den > 1e-8f ? num / den : -1.0f;
    };

    float bestCorr = -2.0f;
    size_t bestKey = 0;
    bool bestMinor = false;
    for (size_t tonic = 0; tonic < 12; ++tonic) {
        const float cMaj = correlate(chroma, kMajorProfile, tonic);
        if (cMaj > bestCorr) {
            bestCorr = cMaj;
            bestKey = tonic;
            bestMinor = false;
        }
        const float cMin = correlate(chroma, kMinorProfile, tonic);
        if (cMin > bestCorr) {
            bestCorr = cMin;
            bestKey = tonic;
            bestMinor = true;
        }
    }

    return std::string(kPitchNames[bestKey]) + (bestMinor ? "m" : "");
}

inline std::string estimateKeyPlaceholder(const std::vector<float>& mono, int sampleRate) {
    const std::string key = estimateKey(mono, sampleRate);
    return key == "N/A" ? "Cm" : key;
}

} // namespace voxsplit
