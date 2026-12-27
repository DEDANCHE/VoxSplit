#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <cstddef>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

namespace voxsplit {

// Precomputed iterative Stockham auto-sort mixed-radix (2, 3, 5) FP32 FFT plan.
// Zero heap allocations during transform execution; supports n_fft = 7680 (2^9 * 3 * 5).
// Twiddles are computed in double precision once, then stored in FP32 for ARM64 NEON throughput.
class MdxFftPlan {
public:
    struct Stage {
        size_t len{1};
        size_t radix{2};
        size_t groups{1};
        std::vector<std::complex<float>> twiddlesFwd; // size: (radix - 1) * len
        std::vector<std::complex<float>> twiddlesInv;
    };

    explicit MdxFftPlan(size_t n) : n_(n) {
        if (n_ <= 1) return;
        size_t rem = n_;
        std::vector<size_t> radices;
        while (rem % 2 == 0) { radices.push_back(2); rem /= 2; }
        while (rem % 3 == 0) { radices.push_back(3); rem /= 3; }
        while (rem % 5 == 0) { radices.push_back(5); rem /= 5; }
        supported_ = (rem == 1);
        if (!supported_) return;

        constexpr double kTwoPi = 6.28318530717958647692;
        size_t len = 1;
        for (size_t r : radices) {
            const size_t groups = n_ / (len * r);
            Stage st;
            st.len = len;
            st.radix = r;
            st.groups = groups;
            st.twiddlesFwd.resize((r - 1) * len);
            st.twiddlesInv.resize((r - 1) * len);
            const double denom = static_cast<double>(len * r);
            for (size_t p = 1; p < r; ++p) {
                for (size_t k = 0; k < len; ++k) {
                    const double angle = kTwoPi * static_cast<double>(p * k) / denom;
                    const float c = static_cast<float>(std::cos(angle));
                    const float s = static_cast<float>(std::sin(angle));
                    st.twiddlesFwd[(p - 1) * len + k] = {c, -s};
                    st.twiddlesInv[(p - 1) * len + k] = {c, s};
                }
            }
            stages_.push_back(std::move(st));
            len *= r;
        }
    }

    size_t size() const { return n_; }

    // Transforms `inOut` in place using caller-owned `scratch` (size >= n_).
    void execute(
        std::vector<std::complex<float>>& inOut,
        std::vector<std::complex<float>>& scratch,
        bool inverse
    ) const {
        if (n_ <= 1) return;
        if (!supported_) {
            // Fallback DFT for unexpected prime lengths
            const double sign = inverse ? 1.0 : -1.0;
            constexpr double kTwoPi = 6.28318530717958647692;
            for (size_t k = 0; k < n_; ++k) {
                std::complex<double> sum{0.0, 0.0};
                for (size_t t = 0; t < n_; ++t) {
                    const double a = sign * kTwoPi * static_cast<double>(k * t) / static_cast<double>(n_);
                    sum += std::complex<double>(inOut[t].real(), inOut[t].imag()) *
                        std::complex<double>(std::cos(a), std::sin(a));
                }
                scratch[k] = {static_cast<float>(sum.real()), static_cast<float>(sum.imag())};
            }
            inOut.swap(scratch);
            if (inverse) scaleInverse(inOut);
            return;
        }

        static constexpr float kSqrt3Over2 = 0.86602540378443864676f;
        const float sign = inverse ? 1.0f : -1.0f;
        const std::complex<float> w3_1{-0.5f, sign * kSqrt3Over2};
        const std::complex<float> w3_2{-0.5f, -sign * kSqrt3Over2};

        std::array<std::complex<float>, 5> w5{};
        constexpr double kTwoPi = 6.28318530717958647692;
        for (size_t j = 0; j < 5; ++j) {
            const double a = static_cast<double>(sign) * kTwoPi * static_cast<double>(j) / 5.0;
            w5[j] = {static_cast<float>(std::cos(a)), static_cast<float>(std::sin(a))};
        }

        std::vector<std::complex<float>>* src = &inOut;
        std::vector<std::complex<float>>* dst = &scratch;

        for (const Stage& st : stages_) {
            const size_t len = st.len;
            const size_t r = st.radix;
            const size_t groups = st.groups;
            const auto& tw = inverse ? st.twiddlesInv : st.twiddlesFwd;

            if (r == 2) {
                for (size_t g = 0; g < groups; ++g) {
                    const size_t dstBase = g * 2 * len;
                    for (size_t k = 0; k < len; ++k) {
                        const auto a = (*src)[g * len + k];
                        const auto b = (*src)[(groups + g) * len + k] * tw[k];
                        (*dst)[dstBase + k] = a + b;
                        (*dst)[dstBase + len + k] = a - b;
                    }
                }
            } else if (r == 3) {
                for (size_t g = 0; g < groups; ++g) {
                    const size_t dstBase = g * 3 * len;
                    for (size_t k = 0; k < len; ++k) {
                        const auto t0 = (*src)[g * len + k];
                        const auto t1 = (*src)[(groups + g) * len + k] * tw[k];
                        const auto t2 = (*src)[(2 * groups + g) * len + k] * tw[len + k];
                        (*dst)[dstBase + k] = t0 + t1 + t2;
                        (*dst)[dstBase + len + k] = t0 + t1 * w3_1 + t2 * w3_2;
                        (*dst)[dstBase + 2 * len + k] = t0 + t1 * w3_2 + t2 * w3_1;
                    }
                }
            } else { // r == 5
                for (size_t g = 0; g < groups; ++g) {
                    const size_t dstBase = g * 5 * len;
                    for (size_t k = 0; k < len; ++k) {
                        std::array<std::complex<float>, 5> t;
                        t[0] = (*src)[g * len + k];
                        for (size_t p = 1; p < 5; ++p) {
                            t[p] = (*src)[(p * groups + g) * len + k] * tw[(p - 1) * len + k];
                        }
                        for (size_t q = 0; q < 5; ++q) {
                            std::complex<float> acc = t[0];
                            for (size_t p = 1; p < 5; ++p) {
                                acc += t[p] * w5[(p * q) % 5];
                            }
                            (*dst)[dstBase + q * len + k] = acc;
                        }
                    }
                }
            }
            std::swap(src, dst);
        }

        if (src != &inOut) {
            inOut.swap(scratch);
        }
        if (inverse) {
            scaleInverse(inOut);
        }
    }

private:
    void scaleInverse(std::vector<std::complex<float>>& buf) const {
        const float invN = 1.0f / static_cast<float>(n_);
        for (auto& v : buf) {
            v *= invN;
        }
    }

    size_t n_{0};
    bool supported_{false};
    std::vector<Stage> stages_;
};

inline std::vector<float> buildPeriodicHannWindow(size_t nFft) {
    std::vector<float> win(nFft, 0.0f);
    if (nFft == 0) return win;
    constexpr double kTwoPi = 6.28318530717958647692;
    for (size_t i = 0; i < nFft; ++i) {
        win[i] = static_cast<float>(
            0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) / static_cast<double>(nFft)))
        );
    }
    return win;
}

struct CachedMdxPlan {
    size_t nFft;
    MdxFftPlan plan;
    std::vector<float> window;

    explicit CachedMdxPlan(size_t n)
        : nFft(n), plan(n), window(buildPeriodicHannWindow(n)) {}
};

// Reuses the FFT twiddle tables & Hann window across all chunks of a track.
inline std::shared_ptr<const CachedMdxPlan> getCachedMdxPlan(size_t nFft) {
    static std::mutex cacheMutex;
    static std::shared_ptr<const CachedMdxPlan> cached;

    std::lock_guard<std::mutex> lock(cacheMutex);
    if (!cached || cached->nFft != nFft) {
        cached = std::make_shared<CachedMdxPlan>(nFft);
    }
    return cached;
}

// Output layout matches UVR/MDX-Net ONNX input: [4, dimF, dimT] flattened
// channel 0 = L real, 1 = L imag, 2 = R real, 3 = R imag.
inline std::vector<float> mdxStftStereo(
    const float* left,
    const float* right,
    size_t numSamples,
    size_t nFft,
    size_t hopLength,
    size_t dimF,
    size_t dimT
) {
    const size_t planeSize = dimF * dimT;
    std::vector<float> spec(4 * planeSize, 0.0f);
    if (!left || !right || numSamples == 0 || nFft == 0 || hopLength == 0 || dimF == 0 || dimT == 0) {
        return spec;
    }

    const size_t maxBins = std::min(dimF, nFft / 2 + 1);
    const size_t pad = nFft / 2;
    const auto cached = getCachedMdxPlan(nFft);
    const std::vector<float>& win = cached->window;
    const MdxFftPlan& plan = cached->plan;

    auto processChannelRange = [&](const float* signal, size_t chRe, size_t chIm, size_t tBegin, size_t tEnd) {
        std::vector<std::complex<float>> fftBuf(nFft);
        std::vector<std::complex<float>> scratch(nFft);
        for (size_t t = tBegin; t < tEnd; ++t) {
            const ptrdiff_t frameStart = static_cast<ptrdiff_t>(t * hopLength) - static_cast<ptrdiff_t>(pad);
            for (size_t i = 0; i < nFft; ++i) {
                const ptrdiff_t idx = frameStart + static_cast<ptrdiff_t>(i);
                float s = 0.0f;
                if (idx >= 0 && static_cast<size_t>(idx) < numSamples) {
                    const float raw = signal[idx];
                    s = std::isfinite(raw) ? raw : 0.0f;
                }
                fftBuf[i] = {s * win[i], 0.0f};
            }
            plan.execute(fftBuf, scratch, false);
            for (size_t f = 0; f < maxBins; ++f) {
                spec[chRe * planeSize + f * dimT + t] = fftBuf[f].real();
                spec[chIm * planeSize + f * dimT + t] = fftBuf[f].imag();
            }
        }
    };

    if (dimT >= 4) {
        const size_t midT = dimT / 2;
        std::thread t1([&]() { processChannelRange(left, 0, 1, midT, dimT); });
        std::thread t2([&]() { processChannelRange(right, 2, 3, 0, midT); });
        std::thread t3([&]() { processChannelRange(right, 2, 3, midT, dimT); });
        processChannelRange(left, 0, 1, 0, midT);
        t1.join();
        t2.join();
        t3.join();
    } else {
        std::thread rightThread([&]() { processChannelRange(right, 2, 3, 0, dimT); });
        processChannelRange(left, 0, 1, 0, dimT);
        rightThread.join();
    }
    return spec;
}

// Reconstructs stereo time-domain signal from [4, dimF, dimT] flattened MDX-Net output.
inline bool mdxIstftStereo(
    const float* spec,
    size_t specLen,
    size_t nFft,
    size_t hopLength,
    size_t dimF,
    size_t dimT,
    float* outLeft,
    float* outRight,
    size_t outSamples
) {
    const size_t planeSize = dimF * dimT;
    if (!spec || !outLeft || !outRight || outSamples == 0 || nFft == 0 || hopLength == 0 ||
        dimF == 0 || dimT == 0 || specLen < 4 * planeSize) {
        return false;
    }

    const size_t maxBins = std::min(dimF, nFft / 2 + 1);
    const size_t pad = nFft / 2;
    const size_t paddedLen = outSamples + 2 * pad;
    const auto cached = getCachedMdxPlan(nFft);
    const std::vector<float>& win = cached->window;
    const MdxFftPlan& plan = cached->plan;

    auto reconstructChannel = [&](size_t chRe, size_t chIm, float* dst) {
        std::vector<std::complex<float>> fftBuf(nFft);
        std::vector<std::complex<float>> scratch(nFft);
        std::vector<float> acc(paddedLen, 0.0f);
        std::vector<float> winNorm(paddedLen, 0.0f);

        for (size_t t = 0; t < dimT; ++t) {
            std::fill(fftBuf.begin(), fftBuf.end(), std::complex<float>{0.0f, 0.0f});
            for (size_t f = 0; f < maxBins; ++f) {
                const float re = spec[chRe * planeSize + f * dimT + t];
                const float im = spec[chIm * planeSize + f * dimT + t];
                fftBuf[f] = {
                    std::isfinite(re) ? re : 0.0f,
                    std::isfinite(im) ? im : 0.0f
                };
            }
            for (size_t f = 1; f < nFft / 2; ++f) {
                fftBuf[nFft - f] = std::conj(fftBuf[f]);
            }
            plan.execute(fftBuf, scratch, true);

            const size_t offset = t * hopLength;
            for (size_t i = 0; i < nFft && (offset + i) < paddedLen; ++i) {
                const float w = win[i];
                acc[offset + i] += fftBuf[i].real() * w;
                winNorm[offset + i] += w * w;
            }
        }

        for (size_t i = 0; i < outSamples; ++i) {
            const size_t pIdx = i + pad;
            const float norm = winNorm[pIdx];
            const float val = norm > 1e-6f ? (acc[pIdx] / norm) : 0.0f;
            dst[i] = std::isfinite(val) ? val : 0.0f;
        }
    };

    std::thread rightThread([&]() { reconstructChannel(2, 3, outRight); });
    reconstructChannel(0, 1, outLeft);
    rightThread.join();
    return true;
}

} // namespace voxsplit
