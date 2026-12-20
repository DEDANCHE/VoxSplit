#include <jni.h>
#include <atomic>
#include <string>
#include <vector>

#include "bpm_detector.hpp"
#include "key_detector.hpp"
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

#if defined(VOXSPLIT_HAS_ORT)
    // TODO: Brancher la session Ort::Session (arm64-v8a / FP16) avec pauses thermiques.
    (void)out24Path;
    emitProgress(env, listener, 0, "PIPELINE ORT NON INITIALISÉ");
    return -2;
#else
    (void)out24Path;
    emitProgress(env, listener, 0, "SDK ONNX RUNTIME ABSENT DU BUILD");
    return -2;
#endif
}
