#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <string>
#include <vector>

namespace voxsplit {

// Windowed Goertzel chroma + Krumhansl-Schmuckler key estimator.
// Uses ~100 ms Hann-windowed frames across octaves 2..5 (C2..B5) so bass notes
// contribute and slight tuning/pitch drift does not cause spectral leakage misses.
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

    const size_t maxSamples = std::min(mono.size(), static_cast<size_t>(sampleRate) * 20u);
    const size_t frameLen = std::min(
        maxSamples,
        std::clamp<size_t>(static_cast<size_t>(sampleRate / 10), 1024u, 4096u)
    );
    const size_t hopLen = std::max<size_t>(1, frameLen / 2);

    constexpr double kTwoPi = 6.28318530717958647692;
    std::vector<double> window(frameLen, 0.0);
    for (size_t i = 0; i < frameLen; ++i) {
        window[i] = 0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) / static_cast<double>(frameLen)));
    }

    // Precompute Goertzel coefficients for octaves 2..5 (48 pitch bins)
    struct BinSpec {
        size_t pc;
        double coeff;
    };
    std::vector<BinSpec> bins;
    bins.reserve(48);
    for (int octave = 2; octave <= 5; ++octave) {
        for (int pc = 0; pc < 12; ++pc) {
            const int midi = (octave + 1) * 12 + pc;
            const double freq = 440.0 * std::pow(2.0, (midi - 69) / 12.0);
            if (freq >= 0.45 * static_cast<double>(sampleRate)) continue;
            const double omega = kTwoPi * freq / static_cast<double>(sampleRate);
            bins.push_back(BinSpec{static_cast<size_t>(pc), 2.0 * std::cos(omega)});
        }
    }
    if (bins.empty()) return "N/A";

    std::array<double, 12> chromaRaw{};
    std::vector<double> frame(frameLen, 0.0);
    size_t frameCount = 0;

    for (size_t start = 0; start + frameLen <= maxSamples; start += hopLen) {
        double energy = 0.0;
        for (size_t i = 0; i < frameLen; ++i) {
            const float raw = mono[start + i];
            const double clean = std::isfinite(raw) ? static_cast<double>(raw) : 0.0;
            const double w = clean * window[i];
            frame[i] = w;
            energy += w * w;
        }
        if (energy <= 1e-10) continue;

        for (const BinSpec& b : bins) {
            double q1 = 0.0;
            double q2 = 0.0;
            const double coeff = b.coeff;
            for (size_t i = 0; i < frameLen; ++i) {
                const double q0 = coeff * q1 - q2 + frame[i];
                q2 = q1;
                q1 = q0;
            }
            const double power = q1 * q1 + q2 * q2 - coeff * q1 * q2;
            if (power > 0.0 && std::isfinite(power)) {
                chromaRaw[b.pc] += std::sqrt(power);
            }
        }
        ++frameCount;
    }

    if (frameCount == 0) return "N/A";

    std::array<float, 12> chroma{};
    double normSq = 0.0;
    for (size_t i = 0; i < 12; ++i) normSq += chromaRaw[i] * chromaRaw[i];
    if (normSq <= 1e-12) return "N/A";
    const double invNorm = 1.0 / std::sqrt(normSq);
    for (size_t i = 0; i < 12; ++i) {
        chroma[i] = static_cast<float>(chromaRaw[i] * invNorm);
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
