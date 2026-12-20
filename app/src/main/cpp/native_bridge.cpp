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

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dedanche_acapella_NativeEngine_postProcessAndExportWav(
    JNIEnv* env,
    jobject,
    jfloatArray jLeft,
    jfloatArray jRight,
    jint sampleRate,
    jboolean hp80Hz,
    jstring jOutPath16,
    jstring jOutPath24
) {
    if (sampleRate <= 0 || !jOutPath16) return JNI_FALSE;
    std::vector<float> left = jfloatArrayToVector(env, jLeft);
    std::vector<float> right = jfloatArrayToVector(env, jRight);
    const size_t frames = std::min(left.size(), right.size());
    if (frames == 0) return JNI_FALSE;
    left.resize(frames);
    right.resize(frames);

    if (hp80Hz == JNI_TRUE) {
        voxsplit::HighPass80Hz hpL(static_cast<float>(sampleRate));
        voxsplit::HighPass80Hz hpR(static_cast<float>(sampleRate));
        for (size_t i = 0; i < frames; ++i) {
            left[i] = hpL.process(left[i]);
            right[i] = hpR.process(right[i]);
        }
    }

    const std::string out16 = jstringToUtf8(env, jOutPath16);
    if (out16.empty() || !voxsplit::writeWavPcm(out16, left, right, static_cast<uint32_t>(sampleRate), 16)) {
        return JNI_FALSE;
    }

    if (jOutPath24) {
        const std::string out24 = jstringToUtf8(env, jOutPath24);
        if (!out24.empty() && !voxsplit::writeWavPcm(out24, left, right, static_cast<uint32_t>(sampleRate), 24)) {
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
