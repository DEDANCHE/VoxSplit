#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>

namespace voxsplit {

// 2-band percussive onset BPM estimator with harmonic comb weighting,
// Ellis (2007) log-Gaussian tempo prior, and parabolic lag interpolation.
// Eliminates common 2/3 and 1/2 sub-harmonic lock errors (e.g. 64 BPM on a 96 BPM track).
inline float estimateBpm(const std::vector<float>& mono, int sampleRate) {
    if (sampleRate <= 0 || mono.size() < static_cast<size_t>(sampleRate) * 2u) {
        return 0.0f;
    }

    const float sr = static_cast<float>(sampleRate);
    constexpr float kTwoPi = 6.28318530717958647692f;

    // 1st-order LPF (~180 Hz) for kick/low percussion
    const float rcLow = 1.0f / (kTwoPi * 180.0f);
    const float dt = 1.0f / sr;
    const float alphaLow = dt / (rcLow + dt);

    // 1st-order HPF (~2500 Hz) for snare/hi-hat transients
    const float rcHigh = 1.0f / (kTwoPi * 2500.0f);
    const float alphaHigh = rcHigh / (rcHigh + dt);

    const size_t hop = static_cast<size_t>(std::max(1, sampleRate / 200)); // 5 ms frames (200 Hz)
    const size_t numFrames = mono.size() / hop;
    if (numFrames < 256) return 0.0f;

    std::vector<float> envLow(numFrames, 0.0f);
    std::vector<float> envHigh(numFrames, 0.0f);

    float lpState = 0.0f;
    float hpPrevX = 0.0f;
    float hpPrevY = 0.0f;

    for (size_t f = 0; f < numFrames; ++f) {
        const size_t start = f * hop;
        float eLow = 0.0f;
        float eHigh = 0.0f;
        for (size_t i = 0; i < hop; ++i) {
            const float raw = mono[start + i];
            const float x = std::isfinite(raw) ? raw : 0.0f;

            lpState += alphaLow * (x - lpState);
            const float hpY = alphaHigh * (hpPrevY + x - hpPrevX);
            hpPrevX = x;
            hpPrevY = hpY;

            eLow += lpState * lpState;
            eHigh += hpY * hpY;
        }
        const float rmsLow = std::sqrt(eLow / static_cast<float>(hop));
        const float rmsHigh = std::sqrt(eHigh / static_cast<float>(hop));
        envLow[f] = std::log1p(10.0f * rmsLow);
        envHigh[f] = std::log1p(10.0f * rmsHigh);
    }

    // Half-wave rectified first difference per band, kick weighted slightly higher
    std::vector<float> onsetRaw(numFrames, 0.0f);
    for (size_t f = 1; f < numFrames; ++f) {
        const float dLow = std::max(0.0f, envLow[f] - envLow[f - 1]);
        const float dHigh = std::max(0.0f, envHigh[f] - envHigh[f - 1]);
        onsetRaw[f] = 1.2f * dLow + 0.8f * dHigh;
    }

    // Subtract local moving average (~200 ms = 40 frames) to isolate true transients
    const size_t halfWin = 20;
    std::vector<float> onset(numFrames, 0.0f);
    float energySum = 0.0f;
    for (size_t f = 0; f < numFrames; ++f) {
        const size_t lo = (f > halfWin) ? (f - halfWin) : 0;
        const size_t hi = std::min(numFrames, f + halfWin + 1);
        float sum = 0.0f;
        for (size_t k = lo; k < hi; ++k) sum += onsetRaw[k];
        const float avg = sum / static_cast<float>(hi - lo);
        const float v = std::max(0.0f, onsetRaw[f] - avg);
        onset[f] = v;
        energySum += v * v;
    }
    if (energySum <= 1e-8f) return 0.0f;

    const float frameRate = sr / static_cast<float>(hop);
    const size_t minLag = std::max<size_t>(2, static_cast<size_t>(std::floor(frameRate * 60.0f / 190.0f)));
    const size_t maxLag = std::min(numFrames / 2, static_cast<size_t>(std::ceil(frameRate * 60.0f / 60.0f)));
    if (maxLag <= minLag + 1) return 0.0f;

    // Normalized autocorrelation up to 2 * maxLag for harmonic reinforcement
    const size_t maxCorrLag = std::min(numFrames - 1, maxLag * 2 + 2);
    std::vector<float> acf(maxCorrLag + 1, 0.0f);
    for (size_t lag = 1; lag <= maxCorrLag; ++lag) {
        float acc = 0.0f;
        const size_t count = numFrames - lag;
        for (size_t i = 0; i < count; ++i) {
            acc += onset[i] * onset[i + lag];
        }
        acf[lag] = acc / static_cast<float>(count);
    }

    auto sampleAcf = [&](size_t lag) -> float {
        return (lag < acf.size()) ? acf[lag] : 0.0f;
    };

    // Combined score: harmonic comb (lag, 2*lag, lag/2) * Ellis log-Gaussian prior (center 115 BPM)
    std::vector<float> scores(maxLag + 2, -1.0f);
    size_t bestLag = minLag;
    float bestScore = -1.0f;
    constexpr float kCenterBpm = 115.0f;
    constexpr float kOctaveSigma = 0.65f;

    for (size_t lag = minLag; lag <= maxLag; ++lag) {
        const float bpm = 60.0f * frameRate / static_cast<float>(lag);
        const float octDiff = std::log2(bpm / kCenterBpm) / kOctaveSigma;
        const float prior = std::exp(-0.5f * octDiff * octDiff);

        const float r1 = sampleAcf(lag);
        const float r2 = sampleAcf(lag * 2);
        const float rHalf = sampleAcf(lag / 2);
        const float comb = r1 + 0.5f * r2 + 0.25f * rHalf;
        const float score = comb * prior;

        scores[lag] = score;
        if (score > bestScore) {
            bestScore = score;
            bestLag = lag;
        }
    }

    if (bestScore <= 1e-8f) return 0.0f;

    // Parabolic interpolation around bestLag for sub-frame BPM accuracy
    float refinedLag = static_cast<float>(bestLag);
    if (bestLag > minLag && bestLag < maxLag) {
        const float y0 = scores[bestLag - 1];
        const float y1 = scores[bestLag];
        const float y2 = scores[bestLag + 1];
        const float denom = y0 - 2.0f * y1 + y2;
        if (std::fabs(denom) > 1e-9f) {
            const float delta = 0.5f * (y0 - y2) / denom;
            refinedLag += std::clamp(delta, -0.5f, 0.5f);
        }
    }

    return 60.0f * frameRate / refinedLag;
}

inline float estimateBpmPlaceholder(const std::vector<float>& mono, int sampleRate) {
    const float bpm = estimateBpm(mono, sampleRate);
    return bpm > 0.0f ? bpm : 120.0f;
}

} // namespace voxsplit
