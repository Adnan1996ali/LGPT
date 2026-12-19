#include <jni.h>
#include <string>
#include <atomic>
#include <android/log.h>

#define LOG_TAG "LGPT_LlamaBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static std::atomic<bool> g_stop_requested{false};
static std::string g_loaded_model_path;
static int g_context_length = 4096;
static int g_threads = 4;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeLoadModel(
    JNIEnv* env, jobject, jstring modelPath, jint contextLength, jint threads
) {
    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    g_loaded_model_path = path ? path : "";
    g_context_length = contextLength;
    g_threads = threads;
    g_stop_requested.store(false);
    env->ReleaseStringUTFChars(modelPath, path);
    LOGI("Model registered: %s (ctx=%d, threads=%d)", g_loaded_model_path.c_str(), g_context_length, g_threads);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeRequestStop(JNIEnv*, jobject) {
    g_stop_requested.store(true);
}

JNIEXPORT jboolean JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeIsStopRequested(JNIEnv*, jobject) {
    return g_stop_requested.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeResetStop(JNIEnv*, jobject) {
    g_stop_requested.store(false);
}

JNIEXPORT void JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeUnloadModel(JNIEnv*, jobject) {
    g_loaded_model_path.clear();
    g_stop_requested.store(false);
}

}
