#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <string>
#include <vector>

namespace voxsplit {

// Pass-3 studio-grade musical key estimator:
// 1. 4x anti-aliased decimation (~11025 Hz) -> ~2.7 Hz resolution in 4096-sample Hann frames
// 2. 2-stage adaptive tuning estimation (-30/-15/0/+15/+30 cents on central 12 s)
// 3. Adjacent-semitone sidelobe suppression before pitch-class folding
// 4. Per-frame tonal clarity weighting (clarity^2) to reject percussive / noisy frames
// 5. Separate bass chroma (A2..G#3, MIDI 45..56) tonic boost (+0.18)
// 6. Sha'ath / Temperley profiles + minor/major 3rd tie-break for close scores
inline std::string estimateKey(const std::vector<float>& mono, int sampleRate) {
    if (sampleRate <= 0 || mono.size() < static_cast<size_t>(sampleRate / 2)) {
        return "N/A";
    }

    static constexpr std::array<const char*, 12> kPitchNames = {
        "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
    };
    static constexpr std::array<float, 12> kMajorProfile = {
        6.6f, 2.0f, 3.5f, 2.3f, 4.6f, 4.0f,
        2.5f, 5.2f, 2.4f, 3.7f, 2.3f, 3.4f
    };
    static constexpr std::array<float, 12> kMinorProfile = {
        6.5f, 2.7f, 3.5f, 5.4f, 2.6f, 3.5f,
        2.5f, 5.2f, 4.0f, 2.7f, 4.3f, 3.2f
    };

    const size_t maxRawSamples = std::min(mono.size(), static_cast<size_t>(sampleRate) * 45u);
    constexpr double kTwoPi = 6.28318530717958647692;

    // 4x anti-aliased decimation when source rate >= 22050 Hz (44100 -> 11025 Hz)
    const size_t decim = (sampleRate >= 22050) ? 4u : 1u;
    const double dsRate = static_cast<double>(sampleRate) / static_cast<double>(decim);
    std::vector<double> sig;
    if (decim > 1u) {
        const double rc = 1.0 / (kTwoPi * 2200.0);
        const double dt = 1.0 / static_cast<double>(sampleRate);
        const double alpha = dt / (rc + dt);
        double lp1 = 0.0;
        double lp2 = 0.0;
        sig.reserve(maxRawSamples / decim + 1u);
        for (size_t i = 0; i < maxRawSamples; ++i) {
            const float raw = mono[i];
            const double x = std::isfinite(raw) ? static_cast<double>(raw) : 0.0;
            lp1 += alpha * (x - lp1);
            lp2 += alpha * (lp1 - lp2);
            if ((i % decim) == 0u) {
                sig.push_back(lp2);
            }
        }
    } else {
        sig.resize(maxRawSamples);
        for (size_t i = 0; i < maxRawSamples; ++i) {
            const float raw = mono[i];
            sig[i] = std::isfinite(raw) ? static_cast<double>(raw) : 0.0;
        }
    }

    if (sig.size() < 1024u) return "N/A";

    const size_t frameLen = std::min(sig.size(), static_cast<size_t>(4096u));
    const size_t hopLen = std::max<size_t>(1u, frameLen / 2u);

    std::vector<double> window(frameLen, 0.0);
    for (size_t i = 0; i < frameLen; ++i) {
        window[i] = 0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) / static_cast<double>(frameLen)));
    }

    struct BinSpec {
        size_t pc;
        double coeff;
        double weight;
        bool isBass;
    };

    // Bins ordered by ascending MIDI note (A2..B5) so neighbor sidelobe suppression works directly
    auto buildBins = [&](double centsOffset) -> std::vector<BinSpec> {
        const double refA4 = 440.0 * std::pow(2.0, centsOffset / 1200.0);
        std::vector<BinSpec> bins;
        bins.reserve(48);
        for (int midi = 45; midi <= 83; ++midi) { // A2 (110 Hz) .. B5 (988 Hz)
            const int octave = (midi / 12) - 1;
            const size_t pc = static_cast<size_t>(midi % 12);
            double octWeight = 1.0;
            if (octave == 2) octWeight = 0.8;
            else if (octave == 4) octWeight = 1.2;
            else if (octave == 5) octWeight = 0.8;

            const double freq = refA4 * std::pow(2.0, (midi - 69) / 12.0);
            if (freq >= 0.45 * dsRate) continue;
            const double omega = kTwoPi * freq / dsRate;
            bins.push_back(BinSpec{
                pc,
                2.0 * std::cos(omega),
                octWeight,
                midi <= 56 // A2..G#3 full 12-semitone bass register
            });
        }
        return bins;
    };

    struct ChromaStats {
        std::array<float, 12> full{};
        std::array<float, 12> bass{};
        float contrast{0.0f};
        bool valid{false};
    };

    auto extractChroma = [&](size_t rangeStart, size_t rangeEnd, double centsOffset) -> ChromaStats {
        ChromaStats stats;
        const std::vector<BinSpec> bins = buildBins(centsOffset);
        if (bins.empty() || rangeEnd < rangeStart + frameLen) {
            return stats;
        }

        const size_t numBins = bins.size();
        std::vector<double> mags(numBins, 0.0);
        std::array<double, 12> chromaSum{};
        std::array<double, 12> bassSum{};
        std::vector<double> frame(frameLen, 0.0);
        double totalWeight = 0.0;
        double bassWeightSum = 0.0;

        for (size_t start = rangeStart; start + frameLen <= rangeEnd; start += hopLen) {
            double energy = 0.0;
            for (size_t i = 0; i < frameLen; ++i) {
                const double w = sig[start + i] * window[i];
                frame[i] = w;
                energy += w * w;
            }
            if (energy <= 1e-10) continue;

            for (size_t k = 0; k < numBins; ++k) {
                double q1 = 0.0;
                double q2 = 0.0;
                const double coeff = bins[k].coeff;
                for (size_t i = 0; i < frameLen; ++i) {
                    const double q0 = coeff * q1 - q2 + frame[i];
                    q2 = q1;
                    q1 = q0;
                }
                const double power = q1 * q1 + q2 * q2 - coeff * q1 * q2;
                mags[k] = (power > 0.0 && std::isfinite(power)) ? std::sqrt(power) : 0.0;
            }

            // Suppress adjacent-semitone sidelobe leakage before pitch-class folding
            std::array<double, 12> frameChroma{};
            std::array<double, 12> frameBass{};
            for (size_t k = 0; k < numBins; ++k) {
                double neighborMax = 0.0;
                if (k > 0) neighborMax = std::max(neighborMax, mags[k - 1]);
                if (k + 1 < numBins) neighborMax = std::max(neighborMax, mags[k + 1]);
                const double cleanMag = std::max(0.0, mags[k] - 0.30 * neighborMax);
                if (cleanMag <= 0.0) continue;

                const double logMag = std::log1p(cleanMag);
                frameChroma[bins[k].pc] += bins[k].weight * logMag;
                if (bins[k].isBass) {
                    frameBass[bins[k].pc] += logMag;
                }
            }

            double maxC = 0.0;
            double sumC = 0.0;
            double normSq = 0.0;
            for (size_t i = 0; i < 12; ++i) {
                maxC = std::max(maxC, frameChroma[i]);
                sumC += frameChroma[i];
                normSq += frameChroma[i] * frameChroma[i];
            }
            if (normSq <= 1e-12 || maxC <= 1e-9) continue;

            const double meanC = sumC / 12.0;
            const double clarity = std::clamp((maxC - meanC) / (maxC + 1e-9), 0.0, 1.0);
            const double frameWeight = clarity * clarity;
            if (frameWeight <= 1e-6) continue;

            const double invNorm = 1.0 / std::sqrt(normSq);
            for (size_t i = 0; i < 12; ++i) {
                chromaSum[i] += frameWeight * (frameChroma[i] * invNorm);
            }
            totalWeight += frameWeight;

            double bassNormSq = 0.0;
            for (size_t i = 0; i < 12; ++i) bassNormSq += frameBass[i] * frameBass[i];
            if (bassNormSq > 1e-12) {
                const double invBassNorm = 1.0 / std::sqrt(bassNormSq);
                for (size_t i = 0; i < 12; ++i) {
                    bassSum[i] += frameWeight * (frameBass[i] * invBassNorm);
                }
                bassWeightSum += frameWeight;
            }
        }

        if (totalWeight <= 1e-9) return stats;

        double maxOut = 0.0;
        double sumOut = 0.0;
        for (size_t i = 0; i < 12; ++i) {
            const float val = static_cast<float>(chromaSum[i] / totalWeight);
            stats.full[i] = val;
            maxOut = std::max(maxOut, static_cast<double>(val));
            sumOut += static_cast<double>(val);
        }
        stats.contrast = static_cast<float>(maxOut - (sumOut / 12.0));

        if (bassWeightSum > 1e-9) {
            float maxBass = 0.0f;
            for (size_t i = 0; i < 12; ++i) {
                stats.bass[i] = static_cast<float>(bassSum[i] / bassWeightSum);
                maxBass = std::max(maxBass, stats.bass[i]);
            }
            if (maxBass > 1e-6f) {
                const float invMaxBass = 1.0f / maxBass;
                for (size_t i = 0; i < 12; ++i) stats.bass[i] *= invMaxBass;
            }
        }

        stats.valid = true;
        return stats;
    };

    // Stage A: fast tuning search (-30 / -15 / 0 / +15 / +30 cents) on central 12 s
    const size_t probeLen = std::min(sig.size(), static_cast<size_t>(dsRate * 12.0));
    const size_t probeStart = (sig.size() > probeLen) ? ((sig.size() - probeLen) / 2u) : 0u;
    const size_t probeEnd = probeStart + probeLen;

    static constexpr std::array<double, 5> kTuningGrid = {-30.0, -15.0, 0.0, 15.0, 30.0};
    double bestCents = 0.0;
    float bestContrast = -1.0f;
    for (double cents : kTuningGrid) {
        const ChromaStats probe = extractChroma(probeStart, probeEnd, cents);
        if (probe.valid && probe.contrast > bestContrast) {
            bestContrast = probe.contrast;
            bestCents = cents;
        }
    }

    // Stage B: full-length chroma extraction at the locked tuning
    const ChromaStats finalChroma = extractChroma(0, sig.size(), bestCents);
    if (!finalChroma.valid) return "N/A";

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

    std::array<float, 12> majScores{};
    std::array<float, 12> minScores{};
    float bestScore = -2.0f;
    size_t bestTonic = 0;
    bool bestMinor = false;

    for (size_t tonic = 0; tonic < 12; ++tonic) {
        const float bassBonus = 0.18f * finalChroma.bass[tonic];
        majScores[tonic] = correlate(finalChroma.full, kMajorProfile, tonic) + bassBonus;
        minScores[tonic] = correlate(finalChroma.full, kMinorProfile, tonic) + bassBonus;
        if (majScores[tonic] > bestScore) {
            bestScore = majScores[tonic];
            bestTonic = tonic;
            bestMinor = false;
        }
        if (minScores[tonic] > bestScore) {
            bestScore = minScores[tonic];
            bestTonic = tonic;
            bestMinor = true;
        }
    }

    // Fine tie-break between parallel major and minor using actual 3rd energy
    if (std::fabs(majScores[bestTonic] - minScores[bestTonic]) < 0.04f) {
        const float minorThird = finalChroma.full[(bestTonic + 3u) % 12u];
        const float majorThird = finalChroma.full[(bestTonic + 4u) % 12u];
        bestMinor = minorThird > majorThird;
    }

    return std::string(kPitchNames[bestTonic]) + (bestMinor ? "m" : "");
}

inline std::string estimateKeyPlaceholder(const std::vector<float>& mono, int sampleRate) {
    const std::string key = estimateKey(mono, sampleRate);
    return key == "N/A" ? "Cm" : key;
}

} // namespace voxsplit
