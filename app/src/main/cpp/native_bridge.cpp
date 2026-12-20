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

static void emitProgress(JNIEnv* env, jobject listener, jint pct, const char* status) {
    if (!listener || !status) return;
    jclass cls = env->GetObjectClass(listener);
    if (!cls) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    jmethodID method = env->GetMethodID(cls, "onProgress", "(ILjava/lang/String;)V");
    if (method) {
        jstring jstatus = env->NewStringUTF(status);
        if (jstatus) {
            env->CallVoidMethod(listener, method, pct, jstatus);
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(jstatus);
        }
    } else if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    env->DeleteLocalRef(cls);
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
    if (nFft <= 0 || hopLength <= 0 || dimF <= 0 || dimT <= 0) return nullptr;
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
    if (!jSpec || !jOutLeft || !jOutRight || nFft <= 0 || hopLength <= 0 || dimF <= 0 || dimT <= 0) {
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
    jstring jOutPathPrimary,
    jstring jOutPathSecondary24
) {
    if (inputSampleRate <= 0 || targetSampleRate <= 0 || !jOutPathPrimary) return JNI_FALSE;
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

extern "C" JNIEXPORT jint JNICALL
Java_com_dedanche_acapella_NativeEngine_extractVocalsPlanar(
    JNIEnv* env, jobject,
    jstring jModelPath,
    jstring jOutputPath16,
    jstring jOutputPath24,
    jint /*chunkSec*/,
    jint /*intraThreads*/,
    jboolean /*hp80Hz*/,
    jint /*moderatePauseMs*/,
    jint /*severePauseMs*/,
    jobject listener
) {
    gCancelled.store(false);

    const std::string modelPath = jstringToUtf8(env, jModelPath);
    const std::string out16Path = jstringToUtf8(env, jOutputPath16);
    const std::string out24Path = jstringToUtf8(env, jOutputPath24);

    if (modelPath.empty() || out16Path.empty()) {
        emitProgress(env, listener, 0, "CHEMIN MODÈLE OU SORTIE INVALIDE");
        return -1;
    }

    if (gCancelled.load()) {
        return 1;
    }

    (void)out24Path;
    emitProgress(env, listener, 0, "UTILISER MdxVocalSeparator (ORT JAVA)");
    return -2;
}
