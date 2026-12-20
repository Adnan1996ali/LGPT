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
static const llama_vocab* g_vocab = nullptr;
static llama_sampler* g_sampler = nullptr;
static int g_context_length = 2048;
static int g_threads = 4;
static int g_n_past = 0;
static bool g_session_active = false;

static void free_sampler_locked() {
    if (g_sampler) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
}

static void free_model_locked() {
    free_sampler_locked();
    if (g_ctx) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
    g_n_past = 0;
    g_session_active = false;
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

    g_vocab = llama_model_get_vocab(g_model);
    LOGI("Model loaded successfully: %s (ctx=%d, threads=%d)", path_str.c_str(), g_context_length, g_threads);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeBeginGeneration(
    JNIEnv* env, jobject, jstring promptStr, jfloat temperature, jfloat topP, jfloat repeatPenalty
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx || !g_vocab) return JNI_FALSE;

    const char* prompt_c = env->GetStringUTFChars(promptStr, nullptr);
    std::string prompt = prompt_c ? prompt_c : "";
    env->ReleaseStringUTFChars(promptStr, prompt_c);

    g_stop_requested.store(false);
    free_sampler_locked();
    llama_memory_clear(llama_get_memory(g_ctx), true);
    g_n_past = 0;
    g_session_active = false;

    int n_prompt = -llama_tokenize(g_vocab, prompt.c_str(), prompt.size(), nullptr, 0, true, true);
    if (n_prompt <= 0) {
        LOGE("Tokenization count failed");
        return JNI_FALSE;
    }

    std::vector<llama_token> tokens(n_prompt);
    int n_tok = llama_tokenize(g_vocab, prompt.c_str(), prompt.size(), tokens.data(), tokens.size(), true, true);
    if (n_tok < 0) {
        LOGE("Tokenization failed");
        return JNI_FALSE;
    }
    tokens.resize(n_tok);

    llama_batch batch = llama_batch_get_one(tokens.data(), tokens.size());
    if (llama_decode(g_ctx, batch) != 0) {
        LOGE("Prompt decode failed");
        return JNI_FALSE;
    }
    g_n_past = tokens.size();

    auto sparams = llama_sampler_chain_default_params();
    g_sampler = llama_sampler_chain_init(sparams);
    float temp = temperature <= 0.0f ? 0.0f : temperature;
    float tp = topP;
    if (tp <= 0.0f) tp = 0.95f;
    if (tp > 1.0f) tp = 1.0f;
    float rp = repeatPenalty;
    if (rp < 1.0f) rp = 1.0f;
    llama_sampler_chain_add(g_sampler, llama_sampler_init_penalties(llama_vocab_n_tokens(g_vocab), 64, rp, 0.0f, 0.0f));
    if (temp <= 0.0f) {
        llama_sampler_chain_add(g_sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(g_sampler, llama_sampler_init_top_p(tp, 1));
        llama_sampler_chain_add(g_sampler, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(g_sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    g_session_active = true;
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeNextToken(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_session_active || !g_model || !g_ctx || !g_vocab || !g_sampler) {
        return env->NewStringUTF("");
    }
    if (g_stop_requested.load()) {
        return env->NewStringUTF("");
    }

    llama_token id = llama_sampler_sample(g_sampler, g_ctx, -1);
    if (llama_vocab_is_eog(g_vocab, id)) {
        g_session_active = false;
        return env->NewStringUTF("");
    }

    char buf[512];
    int n = llama_token_to_piece(g_vocab, id, buf, sizeof(buf), 0, true);
    std::string piece;
    if (n > 0) piece.assign(buf, n);

    llama_batch batch = llama_batch_get_one(&id, 1);
    if (llama_decode(g_ctx, batch) != 0) {
        g_session_active = false;
    } else {
        g_n_past += 1;
    }

    return env->NewStringUTF(piece.c_str());
}

JNIEXPORT void JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeEndGeneration(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    free_sampler_locked();
    g_session_active = false;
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

JNIEXPORT jstring JNICALL
Java_com_ai_lgpt_me_engine_LlamaJniBridge_nativeGenerate(
    JNIEnv* env, jobject, jstring promptStr, jint maxTokens
) {
    // Backward-compatible fallback (non-streaming). Prefer begin/next/end.
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx) {
        return env->NewStringUTF("النموذج غير محمّل.");
    }
    (void)promptStr; (void)maxTokens;
    return env->NewStringUTF("");
}

}
