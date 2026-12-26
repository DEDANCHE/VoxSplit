#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>

namespace voxsplit {

// Pass-3 studio-grade BPM estimator:
// 1. 3-band percussive onset (-12 dB/oct 2-pole RC: kick <160 Hz, snare 160-2000 Hz, hat >2000 Hz)
// 2. Per-band RMS normalization + triangular swing smoothing [0.25, 0.5, 0.25]
// 3. Leading/trailing silence trimming for active-music window placement
// 4. Zero-mean Pearson autocorrelation across 3 overlapping segments weighted by crest factor
// 5. Positive-only 4/4 harmonic comb * Ellis (2007) prior for candidate selection
// 6. Unbiased parabolic sub-frame interpolation on raw ACF (eliminates prior-slope drift)
// 7. Direct phase-locked beat-grid verification to arbitrate 2/3, 1/2, and 2x candidates
inline float estimateBpm(const std::vector<float>& mono, int sampleRate) {
    if (sampleRate <= 0 || mono.size() < static_cast<size_t>(sampleRate) * 2u) {
        return 0.0f;
    }

    const float sr = static_cast<float>(sampleRate);
    constexpr float kTwoPi = 6.28318530717958647692f;
    const float dt = 1.0f / sr;

    // 2-pole (-12 dB/oct) LPF at ~160 Hz (kick/sub) and ~2000 Hz (split snare/hat)
    const float alphaLow = dt / (1.0f / (kTwoPi * 160.0f) + dt);
    const float alphaMid = dt / (1.0f / (kTwoPi * 2000.0f) + dt);

    const size_t hop = static_cast<size_t>(std::max(1, sampleRate / 200)); // 5 ms frames (200 Hz)
    const size_t numFrames = mono.size() / hop;
    if (numFrames < 256) return 0.0f;

    std::vector<float> envLow(numFrames, 0.0f);
    std::vector<float> envMid(numFrames, 0.0f);
    std::vector<float> envHigh(numFrames, 0.0f);

    float lp160_a = 0.0f, lp160_b = 0.0f;
    float lp2k_a = 0.0f, lp2k_b = 0.0f;

    for (size_t f = 0; f < numFrames; ++f) {
        const size_t start = f * hop;
        float eLow = 0.0f;
        float eMid = 0.0f;
        float eHigh = 0.0f;
        for (size_t i = 0; i < hop; ++i) {
            const float raw = mono[start + i];
            const float x = std::isfinite(raw) ? raw : 0.0f;

            lp160_a += alphaLow * (x - lp160_a);
            lp160_b += alphaLow * (lp160_a - lp160_b);

            lp2k_a += alphaMid * (x - lp2k_a);
            lp2k_b += alphaMid * (lp2k_a - lp2k_b);

            const float low = lp160_b;
            const float mid = lp2k_b - lp160_b;
            const float high = x - lp2k_b;

            eLow += low * low;
            eMid += mid * mid;
            eHigh += high * high;
        }
        const float invHop = 1.0f / static_cast<float>(hop);
        envLow[f] = std::log1p(10.0f * std::sqrt(eLow * invHop));
        envMid[f] = std::log1p(10.0f * std::sqrt(eMid * invHop));
        envHigh[f] = std::log1p(10.0f * std::sqrt(eHigh * invHop));
    }

    auto computeBandOnset = [&](const std::vector<float>& env) -> std::vector<float> {
        std::vector<float> diff(numFrames, 0.0f);
        for (size_t f = 1; f < numFrames; ++f) {
            diff[f] = std::max(0.0f, env[f] - env[f - 1]);
        }

        const size_t halfWin = 20; // +/- 100 ms
        std::vector<float> out(numFrames, 0.0f);
        double sqSum = 0.0;
        for (size_t f = 0; f < numFrames; ++f) {
            const size_t lo = (f > halfWin) ? (f - halfWin) : 0;
            const size_t hi = std::min(numFrames, f + halfWin + 1);
            float sum = 0.0f;
            for (size_t k = lo; k < hi; ++k) sum += diff[k];
            const float avg = sum / static_cast<float>(hi - lo);
            const float v = std::max(0.0f, diff[f] - avg);
            out[f] = v;
            sqSum += static_cast<double>(v) * static_cast<double>(v);
        }
        const float rms = static_cast<float>(std::sqrt(sqSum / static_cast<double>(numFrames)));
        if (rms > 1e-6f) {
            const float invRms = 1.0f / rms;
            for (float& v : out) v *= invRms;
        }
        return out;
    };

    const std::vector<float> oLow = computeBandOnset(envLow);
    const std::vector<float> oMid = computeBandOnset(envMid);
    const std::vector<float> oHigh = computeBandOnset(envHigh);

    std::vector<float> fused(numFrames, 0.0f);
    for (size_t f = 0; f < numFrames; ++f) {
        fused[f] = 0.45f * oLow[f] + 0.35f * oMid[f] + 0.20f * oHigh[f];
    }

    // Light triangular smoothing [0.25, 0.5, 0.25] for swing / micro-timing tolerance
    std::vector<float> onset(numFrames, 0.0f);
    double totalEnergy = 0.0;
    float maxOnset = 0.0f;
    for (size_t f = 0; f < numFrames; ++f) {
        const float prev = (f > 0) ? fused[f - 1] : fused[f];
        const float next = (f + 1 < numFrames) ? fused[f + 1] : fused[f];
        const float v = 0.25f * prev + 0.50f * fused[f] + 0.25f * next;
        onset[f] = v;
        if (v > maxOnset) maxOnset = v;
        totalEnergy += static_cast<double>(v) * static_cast<double>(v);
    }
    if (totalEnergy <= 1e-8 || maxOnset <= 1e-6f) return 0.0f;

    // Trim leading & trailing silence (< 5% of peak onset) so windows focus on active audio
    const float silenceThr = 0.05f * maxOnset;
    size_t activeStart = 0;
    while (activeStart < numFrames && onset[activeStart] < silenceThr) ++activeStart;
    size_t activeEnd = numFrames;
    while (activeEnd > activeStart && onset[activeEnd - 1] < silenceThr) --activeEnd;
    if (activeEnd - activeStart < 256) {
        activeStart = 0;
        activeEnd = numFrames;
    }
    const size_t activeLen = activeEnd - activeStart;

    const float frameRate = sr / static_cast<float>(hop);
    const size_t minLag = std::max<size_t>(2, static_cast<size_t>(std::floor(frameRate * 60.0f / 185.0f)));
    const size_t maxLag = std::min(activeLen / 2, static_cast<size_t>(std::ceil(frameRate * 60.0f / 65.0f)));
    if (maxLag <= minLag + 1) return 0.0f;

    const size_t maxCorrLag = std::min(activeLen - 1, maxLag * 4 + 2);

    auto computeSegmentAcf = [&](size_t segStart, size_t segLen, std::vector<float>& outAcf) -> float {
        if (segLen < 64) return 0.0f;
        double mean = 0.0;
        float peak = 0.0f;
        for (size_t i = 0; i < segLen; ++i) {
            const float v = onset[segStart + i];
            mean += static_cast<double>(v);
            if (v > peak) peak = v;
        }
        mean /= static_cast<double>(segLen);

        double varSum = 0.0;
        std::vector<float> centered(segLen, 0.0f);
        for (size_t i = 0; i < segLen; ++i) {
            const float c = static_cast<float>(static_cast<double>(onset[segStart + i]) - mean);
            centered[i] = c;
            varSum += static_cast<double>(c) * static_cast<double>(c);
        }
        const double variance = varSum / static_cast<double>(segLen);
        if (variance <= 1e-8) return 0.0f;

        const float rms = static_cast<float>(std::sqrt(variance));
        const float crestWeight = std::clamp(peak / (rms + 1e-6f), 0.5f, 6.0f);

        const size_t segMaxLag = std::min(maxCorrLag, segLen - 1);
        outAcf.assign(maxCorrLag + 1, 0.0f);
        for (size_t lag = 1; lag <= segMaxLag; ++lag) {
            double acc = 0.0;
            const size_t count = segLen - lag;
            for (size_t i = 0; i < count; ++i) {
                acc += static_cast<double>(centered[i]) * static_cast<double>(centered[i + lag]);
            }
            const double corr = (acc / static_cast<double>(count)) / variance;
            outAcf[lag] = static_cast<float>(std::clamp(corr, -1.0, 1.0));
        }
        return crestWeight;
    };

    // Aggregate across 3 overlapping active segments when activeLen > 24 s
    const size_t frames24s = static_cast<size_t>(frameRate * 24.0f);
    std::vector<float> acf(maxCorrLag + 1, 0.0f);
    double totalWeight = 0.0;

    if (activeLen > frames24s) {
        const size_t segLen = static_cast<size_t>(frameRate * 20.0f);
        const size_t segStarts[3] = {
            activeStart,
            activeStart + (activeLen - segLen) / 2,
            activeEnd - segLen
        };
        std::vector<float> tmpAcf;
        for (size_t s : segStarts) {
            const float w = computeSegmentAcf(s, segLen, tmpAcf);
            if (w <= 0.0f) continue;
            for (size_t lag = 1; lag <= maxCorrLag; ++lag) {
                acf[lag] += w * tmpAcf[lag];
            }
            totalWeight += static_cast<double>(w);
        }
    } else {
        std::vector<float> tmpAcf;
        const float w = computeSegmentAcf(activeStart, activeLen, tmpAcf);
        if (w > 0.0f) {
            for (size_t lag = 1; lag <= maxCorrLag; ++lag) {
                acf[lag] = w * tmpAcf[lag];
            }
            totalWeight = static_cast<double>(w);
        }
    }

    if (totalWeight <= 1e-8) return 0.0f;
    const float invTotalW = static_cast<float>(1.0 / totalWeight);
    for (size_t lag = 1; lag <= maxCorrLag; ++lag) {
        acf[lag] *= invTotalW;
    }

    auto posAcf = [&](size_t lag) -> float {
        return (lag < acf.size()) ? std::max(0.0f, acf[lag]) : 0.0f;
    };

    auto peakPosAcf = [&](size_t lag) -> float {
        float best = posAcf(lag);
        if (lag > 1) best = std::max(best, posAcf(lag - 1));
        if (lag + 1 < acf.size()) best = std::max(best, posAcf(lag + 1));
        return best;
    };

    auto interpHalfPosAcf = [&](size_t lag) -> float {
        const size_t h = lag / 2;
        if (lag % 2 == 0) return posAcf(h);
        return 0.5f * (posAcf(h) + posAcf(h + 1));
    };

    // Positive-only 4/4 harmonic comb * Ellis (2007) log-Gaussian tempo prior (center 112 BPM)
    std::vector<float> combScores(maxLag + 2, 0.0f);
    size_t bestLag = minLag;
    float bestScore = -1.0f;
    constexpr float kCenterBpm = 112.0f;
    constexpr float kOctaveSigma = 0.65f;

    for (size_t lag = minLag; lag <= maxLag; ++lag) {
        const float bpm = 60.0f * frameRate / static_cast<float>(lag);
        const float octDiff = std::log2(bpm / kCenterBpm) / kOctaveSigma;
        const float prior = std::exp(-0.5f * octDiff * octDiff);

        const float comb =
            posAcf(lag) +
            0.50f * peakPosAcf(lag * 2) +
            0.25f * peakPosAcf(lag * 4) +
            0.25f * interpHalfPosAcf(lag);
        const float score = comb * prior;

        combScores[lag] = comb;
        if (score > bestScore) {
            bestScore = score;
            bestLag = lag;
        }
    }

    if (bestScore <= 1e-8f) return 0.0f;

    // Unbiased parabolic sub-frame interpolation on raw ACF (no prior-slope bias)
    auto refineLagUnbiased = [&](size_t lag) -> float {
        float refined = static_cast<float>(lag);
        if (lag > 1 && lag + 1 < acf.size()) {
            const float y0 = acf[lag - 1];
            const float y1 = acf[lag];
            const float y2 = acf[lag + 1];
            const float denom = y0 - 2.0f * y1 + y2;
            if (denom < -1e-9f) {
                const float delta = 0.5f * (y0 - y2) / denom;
                refined += std::clamp(delta, -0.5f, 0.5f);
            }
        }
        return refined;
    };

    // Phase-locked beat-grid verification: average onset energy aligned on optimal grid phase
    auto beatGridScore = [&](float periodFrames) -> float {
        if (periodFrames < 2.0f) return 0.0f;
        const size_t maxPhi = std::min<size_t>(
            activeLen,
            static_cast<size_t>(std::ceil(periodFrames))
        );
        float bestAvg = 0.0f;
        const size_t phiStep = (maxPhi > 64) ? 2u : 1u;
        for (size_t phi = 0; phi < maxPhi; phi += phiStep) {
            double sum = 0.0;
            size_t beats = 0;
            for (double pos = static_cast<double>(activeStart + phi);
                 pos < static_cast<double>(activeEnd);
                 pos += static_cast<double>(periodFrames)) {
                const size_t idx = static_cast<size_t>(std::llround(pos));
                if (idx >= activeEnd) break;
                float local = onset[idx];
                if (idx > activeStart) local = std::max(local, onset[idx - 1]);
                if (idx + 1 < activeEnd) local = std::max(local, onset[idx + 1]);
                sum += static_cast<double>(local);
                ++beats;
            }
            if (beats > 0) {
                const float avg = static_cast<float>(sum / static_cast<double>(beats));
                if (avg > bestAvg) bestAvg = avg;
            }
        }
        return bestAvg;
    };

    auto priorWeight = [](float bpmVal) -> float {
        const float octDiff = std::log2(bpmVal / kCenterBpm) / kOctaveSigma;
        return std::exp(-0.5f * octDiff * octDiff);
    };

    // Arbitrate bestLag against key harmonic ratios (2/3, 1/2, 2x) via phase-locked beat grid
    const float basePeriod = refineLagUnbiased(bestLag);
    const float baseBpm = 60.0f * frameRate / basePeriod;
    float chosenBpm = baseBpm;
    float chosenScore = beatGridScore(basePeriod) * priorWeight(baseBpm);

    auto testCandidate = [&](size_t candLag, bool requireHighComb) {
        if (candLag < minLag || candLag > maxLag) return;
        const size_t lo = (candLag > minLag + 2) ? (candLag - 2) : minLag;
        const size_t hi = std::min(maxLag, candLag + 2);
        size_t snappedLag = candLag;
        float snappedComb = combScores[candLag];
        for (size_t l = lo; l <= hi; ++l) {
            if (combScores[l] > snappedComb) {
                snappedComb = combScores[l];
                snappedLag = l;
            }
        }
        if (requireHighComb && combScores[snappedLag] < 0.80f * combScores[bestLag]) return;
        const float candPeriod = refineLagUnbiased(snappedLag);
        const float candBpm = 60.0f * frameRate / candPeriod;
        if (candBpm < 65.0f || candBpm > 185.0f) return;
        const float candScore = beatGridScore(candPeriod) * priorWeight(candBpm);
        if (candScore > chosenScore * 1.03f) {
            chosenScore = candScore;
            chosenBpm = candBpm;
        }
    };

    // Check 2/3 sub-harmonic ratio (e.g. 64 BPM -> 96 BPM)
    if (baseBpm < 88.0f) {
        const size_t lag23 = static_cast<size_t>(std::llround(static_cast<double>(bestLag) * 2.0 / 3.0));
        testCandidate(lag23, true);
    }
    // Check double-time / half-time octave ratios
    if (baseBpm < 76.0f) {
        testCandidate(bestLag / 2, true);
    } else if (baseBpm > 165.0f) {
        testCandidate(bestLag * 2, true);
    }

    return chosenBpm;
}

inline float estimateBpmPlaceholder(const std::vector<float>& mono, int sampleRate) {
    const float bpm = estimateBpm(mono, sampleRate);
    return bpm > 0.0f ? bpm : 120.0f;
}

} // namespace voxsplit
