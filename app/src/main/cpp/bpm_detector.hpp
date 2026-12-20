#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>

namespace voxsplit {

inline float estimateBpm(const std::vector<float>& mono, int sampleRate) {
    if (sampleRate <= 0 || mono.size() < static_cast<size_t>(sampleRate)) {
        return 0.0f;
    }

    const size_t hop = static_cast<size_t>(std::max(1, sampleRate / 100)); // 10 ms frames
    const size_t numFrames = mono.size() / hop;
    if (numFrames < 64) return 0.0f;

    std::vector<float> envelope(numFrames, 0.0f);
    for (size_t f = 0; f < numFrames; ++f) {
        const size_t start = f * hop;
        float energy = 0.0f;
        for (size_t i = 0; i < hop; ++i) {
            const float raw = mono[start + i];
            const float s = std::isfinite(raw) ? raw : 0.0f;
            energy += s * s;
        }
        envelope[f] = std::sqrt(energy / static_cast<float>(hop));
    }

    // Half-wave rectified first difference as onset strength
    std::vector<float> onset(numFrames, 0.0f);
    for (size_t f = 1; f < numFrames; ++f) {
        const float diff = envelope[f] - envelope[f - 1];
        onset[f] = diff > 0.0f ? diff : 0.0f;
    }

    const float frameRate = static_cast<float>(sampleRate) / static_cast<float>(hop);
    const size_t minLag = std::max<size_t>(1, static_cast<size_t>(std::floor(frameRate * 60.0f / 180.0f)));
    const size_t maxLagCandidate = static_cast<size_t>(std::ceil(frameRate * 60.0f / 60.0f));
    const size_t maxLag = std::min(numFrames - 1, maxLagCandidate);
    if (maxLag <= minLag) return 0.0f;

    size_t bestLag = minLag;
    float bestScore = -1.0f;
    for (size_t lag = minLag; lag <= maxLag; ++lag) {
        float score = 0.0f;
        const size_t count = numFrames - lag;
        for (size_t i = 0; i < count; ++i) {
            score += onset[i] * onset[i + lag];
        }
        score /= static_cast<float>(count);
        if (score > bestScore) {
            bestScore = score;
            bestLag = lag;
        }
    }

    if (bestScore <= 1e-8f) return 0.0f;
    return 60.0f * frameRate / static_cast<float>(bestLag);
}

inline float estimateBpmPlaceholder(const std::vector<float>& mono, int sampleRate) {
    const float bpm = estimateBpm(mono, sampleRate);
    return bpm > 0.0f ? bpm : 120.0f;
}

} // namespace voxsplit
