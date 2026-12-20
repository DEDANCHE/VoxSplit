#pragma once

#include <algorithm>
#include <cmath>
#include <complex>
#include <cstddef>
#include <vector>

namespace voxsplit {

// Recursive mixed-radix Cooley-Tukey FFT supporting factors of 2, 3, and 5
// (handles n_fft = 7680 = 2^9 * 3 * 5, 6144 = 2^11 * 3, 4096 = 2^12, etc.).
inline void fftMixedRadix(std::vector<std::complex<double>>& buf, bool inverse) {
    const size_t n = buf.size();
    if (n <= 1) return;

    size_t radix = 0;
    if (n % 2 == 0) {
        radix = 2;
    } else if (n % 3 == 0) {
        radix = 3;
    } else if (n % 5 == 0) {
        radix = 5;
    } else {
        // Fallback DFT for unexpected prime sizes
        std::vector<std::complex<double>> out(n, {0.0, 0.0});
        const double sign = inverse ? 1.0 : -1.0;
        constexpr double kTwoPi = 6.28318530717958647692;
        for (size_t k = 0; k < n; ++k) {
            std::complex<double> sum{0.0, 0.0};
            for (size_t t = 0; t < n; ++t) {
                const double angle = sign * kTwoPi * static_cast<double>(k * t) / static_cast<double>(n);
                sum += buf[t] * std::complex<double>(std::cos(angle), std::sin(angle));
            }
            out[k] = sum;
        }
        buf.swap(out);
        return;
    }

    const size_t m = n / radix;
    std::vector<std::vector<std::complex<double>>> parts(radix, std::vector<std::complex<double>>(m));
    for (size_t r = 0; r < radix; ++r) {
        for (size_t i = 0; i < m; ++i) {
            parts[r][i] = buf[i * radix + r];
        }
        fftMixedRadix(parts[r], inverse);
    }

    constexpr double kTwoPi = 6.28318530717958647692;
    const double sign = inverse ? 1.0 : -1.0;
    for (size_t k = 0; k < m; ++k) {
        for (size_t j = 0; j < radix; ++j) {
            std::complex<double> sum{0.0, 0.0};
            const size_t outIdx = j * m + k;
            for (size_t r = 0; r < radix; ++r) {
                const double angle = sign * kTwoPi * static_cast<double>(outIdx * r) / static_cast<double>(n);
                sum += parts[r][k] * std::complex<double>(std::cos(angle), std::sin(angle));
            }
            buf[outIdx] = sum;
        }
    }
}

inline void computeFftInPlace(std::vector<std::complex<double>>& buf, bool inverse) {
    fftMixedRadix(buf, inverse);
    if (inverse && !buf.empty()) {
        const double invN = 1.0 / static_cast<double>(buf.size());
        for (auto& v : buf) {
            v *= invN;
        }
    }
}

inline std::vector<double> buildPeriodicHannWindow(size_t nFft) {
    std::vector<double> win(nFft, 0.0);
    if (nFft == 0) return win;
    constexpr double kTwoPi = 6.28318530717958647692;
    for (size_t i = 0; i < nFft; ++i) {
        win[i] = 0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) / static_cast<double>(nFft)));
    }
    return win;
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
    const std::vector<double> win = buildPeriodicHannWindow(nFft);
    std::vector<std::complex<double>> fftBuf(nFft);

    auto processChannel = [&](const float* signal, size_t chRe, size_t chIm) {
        for (size_t t = 0; t < dimT; ++t) {
            const ptrdiff_t frameStart = static_cast<ptrdiff_t>(t * hopLength) - static_cast<ptrdiff_t>(pad);
            for (size_t i = 0; i < nFft; ++i) {
                const ptrdiff_t idx = frameStart + static_cast<ptrdiff_t>(i);
                double s = 0.0;
                if (idx >= 0 && static_cast<size_t>(idx) < numSamples) {
                    const float raw = signal[idx];
                    s = std::isfinite(raw) ? static_cast<double>(raw) : 0.0;
                }
                fftBuf[i] = {s * win[i], 0.0};
            }
            computeFftInPlace(fftBuf, false);
            for (size_t f = 0; f < maxBins; ++f) {
                spec[chRe * planeSize + f * dimT + t] = static_cast<float>(fftBuf[f].real());
                spec[chIm * planeSize + f * dimT + t] = static_cast<float>(fftBuf[f].imag());
            }
        }
    };

    processChannel(left, 0, 1);
    processChannel(right, 2, 3);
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
    const std::vector<double> win = buildPeriodicHannWindow(nFft);
    std::vector<std::complex<double>> fftBuf(nFft);
    std::vector<double> acc(paddedLen, 0.0);
    std::vector<double> winNorm(paddedLen, 0.0);

    auto reconstructChannel = [&](size_t chRe, size_t chIm, float* dst) {
        std::fill(acc.begin(), acc.end(), 0.0);
        std::fill(winNorm.begin(), winNorm.end(), 0.0);

        for (size_t t = 0; t < dimT; ++t) {
            std::fill(fftBuf.begin(), fftBuf.end(), std::complex<double>{0.0, 0.0});
            for (size_t f = 0; f < maxBins; ++f) {
                const double re = static_cast<double>(spec[chRe * planeSize + f * dimT + t]);
                const double im = static_cast<double>(spec[chIm * planeSize + f * dimT + t]);
                fftBuf[f] = {
                    std::isfinite(re) ? re : 0.0,
                    std::isfinite(im) ? im : 0.0
                };
            }
            // Enforce Hermitian symmetry for real-valued iFFT
            for (size_t f = 1; f < nFft / 2; ++f) {
                fftBuf[nFft - f] = std::conj(fftBuf[f]);
            }
            computeFftInPlace(fftBuf, true);

            const size_t offset = t * hopLength;
            for (size_t i = 0; i < nFft && (offset + i) < paddedLen; ++i) {
                const double w = win[i];
                acc[offset + i] += fftBuf[i].real() * w;
                winNorm[offset + i] += w * w;
            }
        }

        for (size_t i = 0; i < outSamples; ++i) {
            const size_t pIdx = i + pad;
            const double norm = winNorm[pIdx];
            const double val = norm > 1e-8 ? (acc[pIdx] / norm) : 0.0;
            dst[i] = std::isfinite(val) ? static_cast<float>(val) : 0.0f;
        }
    };

    reconstructChannel(0, 1, outLeft);
    reconstructChannel(2, 3, outRight);
    return true;
}

} // namespace voxsplit
