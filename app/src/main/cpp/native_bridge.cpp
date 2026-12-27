#include <jni.h>
#include <atomic>
#include <string>
#include <vector>

#include "bpm_detector.hpp"
#include "key_detector.hpp"
#include "mdx_stft.hpp"
#include "vocal_hp_filter.hpp"
#include "wav_export.hpp"

static std::atomic<bool> gCancelled{false};

static std::string jstringToUtf8(JNIEnv* env, jstring jstr) {
    if (!jstr) return {};
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

static std::vector<float> jfloatArrayToVector(JNIEnv* env, jfloatArray arr) {
    if (!arr) return {};
    const jsize len = env->GetArrayLength(arr);
    if (len <= 0) return {};
    std::vector<float> out(static_cast<size_t>(len));
    env->GetFloatArrayRegion(arr, 0, len, out.data());
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return {};
    }
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dedanche_acapella_NativeEngine_cancel(JNIEnv*, jobject) {
    gCancelled.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_dedanche_acapella_NativeEngine_resetCancel(JNIEnv*, jobject) {
    gCancelled.store(false);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_dedanche_acapella_NativeEngine_analyzeBpm(
    JNIEnv* env,
    jobject,
    jfloatArray jMono,
    jint sampleRate
) {
    const std::vector<float> mono = jfloatArrayToVector(env, jMono);
    if (mono.empty() || sampleRate <= 0) return 0.0f;
    return voxsplit::estimateBpm(mono, static_cast<int>(sampleRate));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dedanche_acapella_NativeEngine_analyzeKey(
    JNIEnv* env,
    jobject,
    jfloatArray jMono,
    jint sampleRate
) {
    const std::vector<float> mono = jfloatArrayToVector(env, jMono);
    if (mono.empty() || sampleRate <= 0) {
        return env->NewStringUTF("N/A");
    }
    const std::string key = voxsplit::estimateKey(mono, static_cast<int>(sampleRate));
    return env->NewStringUTF(key.c_str());
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dedanche_acapella_NativeEngine_mdxStftChunk(
    JNIEnv* env,
    jobject,
    jfloatArray jLeft,
    jfloatArray jRight,
    jint nFft,
    jint hopLength,
    jint dimF,
    jint dimT
) {
    if (gCancelled.load() || nFft <= 0 || hopLength <= 0 || dimF <= 0 || dimT <= 0) return nullptr;
    const std::vector<float> left = jfloatArrayToVector(env, jLeft);
    const std::vector<float> right = jfloatArrayToVector(env, jRight);
    const size_t n = std::min(left.size(), right.size());
    if (n == 0) return nullptr;

    const std::vector<float> spec = voxsplit::mdxStftStereo(
        left.data(),
        right.data(),
        n,
        static_cast<size_t>(nFft),
        static_cast<size_t>(hopLength),
        static_cast<size_t>(dimF),
        static_cast<size_t>(dimT)
    );
    jfloatArray result = env->NewFloatArray(static_cast<jsize>(spec.size()));
    if (!result) return nullptr;
    env->SetFloatArrayRegion(result, 0, static_cast<jsize>(spec.size()), spec.data());
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dedanche_acapella_NativeEngine_mdxIstftChunk(
    JNIEnv* env,
    jobject,
    jfloatArray jSpec,
    jint nFft,
    jint hopLength,
    jint dimF,
    jint dimT,
    jfloatArray jOutLeft,
    jfloatArray jOutRight
) {
    if (gCancelled.load() || !jSpec || !jOutLeft || !jOutRight ||
        nFft <= 0 || hopLength <= 0 || dimF <= 0 || dimT <= 0) {
        return JNI_FALSE;
    }
    const std::vector<float> spec = jfloatArrayToVector(env, jSpec);
    const jsize lenL = env->GetArrayLength(jOutLeft);
    const jsize lenR = env->GetArrayLength(jOutRight);
    const size_t outSamples = static_cast<size_t>(std::min(lenL, lenR));
    if (outSamples == 0 || spec.empty()) return JNI_FALSE;

    std::vector<float> outL(outSamples, 0.0f);
    std::vector<float> outR(outSamples, 0.0f);
    const bool ok = voxsplit::mdxIstftStereo(
        spec.data(),
        spec.size(),
        static_cast<size_t>(nFft),
        static_cast<size_t>(hopLength),
        static_cast<size_t>(dimF),
        static_cast<size_t>(dimT),
        outL.data(),
        outR.data(),
        outSamples
    );
    if (!ok) return JNI_FALSE;

    env->SetFloatArrayRegion(jOutLeft, 0, static_cast<jsize>(outSamples), outL.data());
    env->SetFloatArrayRegion(jOutRight, 0, static_cast<jsize>(outSamples), outR.data());
    return JNI_TRUE;
}

static std::vector<float> resampleCubicHermite(
    const std::vector<float>& input,
    int srcRate,
    int dstRate
) {
    if (input.empty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
        return input;
    }
    const size_t srcLen = input.size();
    const double ratio = static_cast<double>(srcRate) / static_cast<double>(dstRate);
    const size_t dstLen = std::max<size_t>(1, static_cast<size_t>(std::llround(static_cast<double>(srcLen) / ratio)));
    std::vector<float> out(dstLen, 0.0f);

    auto sampleAt = [&](ptrdiff_t idx) -> float {
        const ptrdiff_t clamped = std::clamp<ptrdiff_t>(idx, 0, static_cast<ptrdiff_t>(srcLen) - 1);
        const float v = input[static_cast<size_t>(clamped)];
        return std::isfinite(v) ? v : 0.0f;
    };

    for (size_t i = 0; i < dstLen; ++i) {
        const double pos = static_cast<double>(i) * ratio;
        const ptrdiff_t idx = static_cast<ptrdiff_t>(std::floor(pos));
        const float t = static_cast<float>(pos - static_cast<double>(idx));

        const float y0 = sampleAt(idx - 1);
        const float y1 = sampleAt(idx);
        const float y2 = sampleAt(idx + 1);
        const float y3 = sampleAt(idx + 2);

        const float a0 = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3;
        const float a1 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
        const float a2 = -0.5f * y0 + 0.5f * y2;
        const float a3 = y1;
        out[i] = ((a0 * t + a1) * t + a2) * t + a3;
    }
    return out;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dedanche_acapella_NativeEngine_postProcessAndExportWav(
    JNIEnv* env,
    jobject,
    jfloatArray jLeft,
    jfloatArray jRight,
    jint inputSampleRate,
    jint targetSampleRate,
    jint primaryBits,
    jboolean hp80Hz,
    jboolean softLimit,
    jboolean vocalGate,
    jboolean normalizePeak,
    jstring jOutPathPrimary,
    jstring jOutPathSecondary24
) {
    if (gCancelled.load() || inputSampleRate <= 0 || targetSampleRate <= 0 || !jOutPathPrimary) return JNI_FALSE;
    std::vector<float> left = jfloatArrayToVector(env, jLeft);
    std::vector<float> right = jfloatArrayToVector(env, jRight);
    const size_t rawFrames = std::min(left.size(), right.size());
    if (rawFrames == 0) return JNI_FALSE;
    left.resize(rawFrames);
    right.resize(rawFrames);

    if (inputSampleRate != targetSampleRate) {
        left = resampleCubicHermite(left, static_cast<int>(inputSampleRate), static_cast<int>(targetSampleRate));
        right = resampleCubicHermite(right, static_cast<int>(inputSampleRate), static_cast<int>(targetSampleRate));
    }

    const size_t frames = std::min(left.size(), right.size());
    left.resize(frames);
    right.resize(frames);

    if (hp80Hz == JNI_TRUE) {
        voxsplit::HighPass80Hz hpL(static_cast<float>(targetSampleRate));
        voxsplit::HighPass80Hz hpR(static_cast<float>(targetSampleRate));
        for (size_t i = 0; i < frames; ++i) {
            left[i] = hpL.process(left[i]);
            right[i] = hpR.process(right[i]);
        }
    }

    // Smooth stereo vocal noise gate (-45 dBFS) to clean silence gaps between verses
    if (vocalGate == JNI_TRUE) {
        const float sr = static_cast<float>(targetSampleRate);
        const float envRelease = std::exp(-1.0f / (sr * 0.12f));
        const float gainAttack = std::exp(-1.0f / (sr * 0.008f));
        const float gainRelease = std::exp(-1.0f / (sr * 0.080f));
        constexpr float kGateThresh = 0.0056f; // ~ -45 dBFS
        float env = 0.0f;
        float gain = 1.0f;
        for (size_t i = 0; i < frames; ++i) {
            const float l = std::isfinite(left[i]) ? left[i] : 0.0f;
            const float r = std::isfinite(right[i]) ? right[i] : 0.0f;
            const float peak = std::max(std::fabs(l), std::fabs(r));
            env = (peak > env) ? peak : (envRelease * env + (1.0f - envRelease) * peak);
            const float targetGain = (env >= kGateThresh)
                ? 1.0f
                : (env / kGateThresh) * (env / kGateThresh);
            const float coeff = (targetGain > gain) ? gainAttack : gainRelease;
            gain = coeff * gain + (1.0f - coeff) * targetGain;
            left[i] = l * gain;
            right[i] = r * gain;
        }
    }

    // Peak normalization to -1.0 dBFS (0.89125) for DAW-ready stems
    if (normalizePeak == JNI_TRUE) {
        float maxPeak = 0.0f;
        for (size_t i = 0; i < frames; ++i) {
            const float l = std::isfinite(left[i]) ? std::fabs(left[i]) : 0.0f;
            const float r = std::isfinite(right[i]) ? std::fabs(right[i]) : 0.0f;
            maxPeak = std::max(maxPeak, std::max(l, r));
        }
        if (maxPeak > 1e-4f) {
            const float scale = 0.89125f / maxPeak;
            for (size_t i = 0; i < frames; ++i) {
                left[i] *= scale;
                right[i] *= scale;
            }
        }
    }

    if (softLimit == JNI_TRUE) {
        constexpr float kThresh = 0.90f;
        constexpr float kHeadroom = 0.066f; // ceiling ~0.966 (-0.3 dBFS)
        auto softClip = [](float x) -> float {
            if (!std::isfinite(x)) return 0.0f;
            const float ax = std::fabs(x);
            if (ax <= kThresh) return x;
            const float limited = kThresh + kHeadroom * std::tanh((ax - kThresh) / kHeadroom);
            return (x >= 0.0f) ? limited : -limited;
        };
        for (size_t i = 0; i < frames; ++i) {
            left[i] = softClip(left[i]);
            right[i] = softClip(right[i]);
        }
    }

    const uint16_t bits = (primaryBits >= 24) ? 24u : 16u;
    const std::string outPrimary = jstringToUtf8(env, jOutPathPrimary);
    if (outPrimary.empty() ||
        !voxsplit::writeWavPcm(outPrimary, left, right, static_cast<uint32_t>(targetSampleRate), bits)) {
        return JNI_FALSE;
    }

    if (jOutPathSecondary24) {
        const std::string out24 = jstringToUtf8(env, jOutPathSecondary24);
        if (!out24.empty() &&
            !voxsplit::writeWavPcm(out24, left, right, static_cast<uint32_t>(targetSampleRate), 24u)) {
            return JNI_FALSE;
        }
    }
    return JNI_TRUE;
}
