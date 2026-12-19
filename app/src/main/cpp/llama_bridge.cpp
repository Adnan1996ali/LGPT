#include <jni.h>
#include <string>
#include <vector>
#include <atomic>
#include <mutex>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LGPT_LlamaBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static std::atomic<bool> g_stop_requested{false};
static std::mutex g_mutex;
static llama_model* g_model = nullptr;
static llama_context* g_ctx = nullptr;
static int g_context_length = 2048;
static int g_threads = 4;

static void free_model_locked() {
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeLoadModel(
    JNIEnv* env, jobject, jstring modelPath, jint contextLength, jint threads
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    free_model_locked();

    const char* path = env->GetStringUTFChars(modelPath, nullptr);
    std::string path_str = path ? path : "";
    env->ReleaseStringUTFChars(modelPath, path);

    if (path_str.empty()) return JNI_FALSE;

    g_context_length = contextLength > 0 ? contextLength : 2048;
    g_threads = threads > 0 ? threads : 4;
    g_stop_requested.store(false);

    llama_backend_init();

    llama_model_params mparams = llama_model_default_params();
    mparams.use_mmap = true;

    g_model = llama_model_load_from_file(path_str.c_str(), mparams);
    if (!g_model) {
        LOGE("Failed to load model: %s", path_str.c_str());
        return JNI_FALSE;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = g_context_length;
    cparams.n_threads = g_threads;
    cparams.n_threads_batch = g_threads;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (!g_ctx) {
        LOGE("Failed to create llama context");
        free_model_locked();
        return JNI_FALSE;
    }

    LOGI("Model loaded successfully: %s (ctx=%d, threads=%d)", path_str.c_str(), g_context_length, g_threads);
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeGenerate(
    JNIEnv* env, jobject, jstring promptStr, jint maxTokens
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        return env->NewStringUTF("النموذج غير محمّل.");
    }

    const char* prompt_c = env->GetStringUTFChars(promptStr, nullptr);
    std::string prompt = prompt_c ? prompt_c : "";
    env->ReleaseStringUTFChars(promptStr, prompt_c);

    g_stop_requested.store(false);

    const llama_vocab* vocab = llama_model_get_vocab(g_model);
    int n_prompt = -llama_tokenize(vocab, prompt.c_str(), prompt.size(), nullptr, 0, true, true);
    if (n_prompt <= 0) {
        return env->NewStringUTF("");
    }

    std::vector<llama_token> tokens(n_prompt);
    if (llama_tokenize(vocab, prompt.c_str(), prompt.size(), tokens.data(), tokens.size(), true, true) < 0) {
        return env->NewStringUTF("فشل في تحليل النص (Tokenization).");
    }

    llama_memory_clear(llama_get_memory(g_ctx), true);

    llama_batch batch = llama_batch_get_one(tokens.data(), tokens.size());
    if (llama_decode(g_ctx, batch) != 0) {
        return env->NewStringUTF("فشل في معالجة السياق (Decode).");
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string output;
    int limit = maxTokens > 0 ? maxTokens : 256;

    for (int i = 0; i < limit; ++i) {
        if (g_stop_requested.load()) break;

        llama_token id = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;

        char buf[256];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            output.append(buf, n);
        }

        batch = llama_batch_get_one(&id, 1);
        if (llama_decode(g_ctx, batch) != 0) break;
    }

    llama_sampler_free(smpl);
    return env->NewStringUTF(output.c_str());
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
    std::lock_guard<std::mutex> lock(g_mutex);
    free_model_locked();
    g_stop_requested.store(false);
}

}
