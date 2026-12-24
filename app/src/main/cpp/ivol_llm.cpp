// IVOL: minimal llama.cpp bridge for on-device translation (IvolLlm.kt).
// Built twice: libivol_llm.so (official llama.cpp, full model) and libivol_llm_light.so
// (IVOL_LLM_LIGHT: llama.cpp PR #19357 with 2-bit kernels, light model).
// Text crosses JNI as UTF-8 byte arrays: JNI "modified UTF-8" breaks emoji.
#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <cstdlib>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#ifdef IVOL_LLM_LIGHT
#define JNI_FN(name) Java_com_android_inputmethod_latin_ivol_LlmLight_##name
#else
#define JNI_FN(name) Java_com_android_inputmethod_latin_ivol_LlmFull_##name
#endif

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "IvolLlm", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "IvolLlm", __VA_ARGS__)

namespace {

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
#ifndef IVOL_LLM_LIGHT
    llama_batch_ext *batch = nullptr;
#endif
};

std::atomic<bool> g_cancel{false};

void logCallback(ggml_log_level level, const char *text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) LOGE("%s", text);
}

bool abortCallback(void *) { return g_cancel.load(); }

void destroy(Engine *e) {
    if (!e) return;
#ifndef IVOL_LLM_LIGHT
    if (e->batch) llama_batch_ext_free(e->batch);
#endif
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

#ifdef IVOL_LLM_LIGHT
bool decode(Engine *e, const llama_token *tokens, int32_t n, llama_pos) {
    // Positions continue automatically from the context memory.
    return llama_decode(e->ctx, llama_batch_get_one(const_cast<llama_token *>(tokens), n)) == 0;
}
#else
bool decode(Engine *e, const llama_token *tokens, int32_t n, llama_pos pos0) {
    llama_batch_ext_clear(e->batch);
    for (int32_t i = 0; i < n; i++) {
        const int32_t idx = llama_batch_ext_add_token(e->batch, 0, tokens[i]);
        if (idx < 0) return false;
        const llama_pos pos = pos0 + i;
        if (!llama_batch_ext_set_pos(e->batch, idx, &pos)) return false;
        if (i == n - 1) llama_batch_ext_set_output_logits(e->batch, idx, true);
    }
    return llama_process(e->ctx, LLAMA_PROCESS_TYPE_DECODE, e->batch) == 0;
}
#endif

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
JNI_FN(nativeLoad)(
        JNIEnv *env, jobject, jstring jpath, jstring jlibDir, jint threads, jint ctxTokens) {
    static bool initialized = false;  // calls come from one worker thread
    if (!initialized) {
        llama_log_set(logCallback, nullptr);
#ifdef IVOL_LLM_LIGHT
        (void) jlibDir;  // the CPU backend is linked in
        setenv("GGML_KLEIDIAI_SME", "0", 1);  // SME kernels are not tested on phones
#else
        const char *libDir = env->GetStringUTFChars(jlibDir, nullptr);
        ggml_backend_load_all_from_path(libDir);  // picks the best CPU build for this phone
        env->ReleaseStringUTFChars(jlibDir, libDir);
#endif
        llama_backend_init();
        initialized = true;
    }
    if (ggml_backend_dev_count() == 0) {
        LOGE("no CPU backend found");
        return 0;
    }
    auto *e = new Engine();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    e->model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(jpath, path);
    if (!e->model) { destroy(e); return 0; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = ctxTokens;
    cp.n_batch = ctxTokens;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    cp.abort_callback = abortCallback;
    e->ctx = llama_init_from_model(e->model, cp);
    if (!e->ctx) { destroy(e); return 0; }
#ifndef IVOL_LLM_LIGHT
    e->batch = llama_batch_ext_init(e->ctx);
    if (!e->batch) { destroy(e); return 0; }
#endif
    LOGI("%s", llama_print_system_info());
    return reinterpret_cast<jlong>(e);
}

// Returns the generated text, or null on error, cancel or when the answer does not fit the context.
extern "C" JNIEXPORT jbyteArray JNICALL
JNI_FN(nativeGenerate)(
        JNIEnv *env, jobject, jlong handle, jbyteArray jprompt) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return nullptr;
    const llama_vocab *vocab = llama_model_get_vocab(e->model);

    std::string prompt(env->GetArrayLength(jprompt), '\0');
    env->GetByteArrayRegion(jprompt, 0, (jsize) prompt.size(), reinterpret_cast<jbyte *>(&prompt[0]));
    const int32_t len = (int32_t) prompt.size();
    const int32_t n = -llama_tokenize(vocab, prompt.data(), len, nullptr, 0, true, true);
    const int32_t nCtx = (int32_t) llama_n_ctx(e->ctx);
    if (n <= 0 || n >= nCtx) { LOGE("prompt does not fit: %d tokens", n); return nullptr; }
    std::vector<llama_token> tokens(n);
    if (llama_tokenize(vocab, prompt.data(), len, tokens.data(), n, true, true) < 0) return nullptr;

    llama_memory_clear(llama_get_memory(e->ctx), true);
    // Greedy + light repetition penalty: the same settings the model was tested with on the phone.
    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
#ifdef IVOL_LLM_LIGHT
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(64, 1.05f, 0.0f, 0.0f));
#else
    llama_sampler_chain_add(smpl,
            llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0.0f, 0.0f));
#endif
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    for (llama_token t : tokens) llama_sampler_accept(smpl, t);

    std::string out;
    bool finished = false;
    int32_t pos = n;
    if (decode(e, tokens.data(), n, 0)) {
        while (!g_cancel.load()) {
            const llama_token t = llama_sampler_sample(smpl, e->ctx, -1);
            if (llama_vocab_is_eog(vocab, t)) { finished = true; break; }
            char buf[256];
            const int32_t k = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
            if (k > 0) out.append(buf, k);
            if (pos >= nCtx || !decode(e, &t, 1, pos)) break;
            pos++;
        }
    }
    llama_sampler_free(smpl);
    LOGI("prompt %d tokens, generated %d, finished=%d", n, pos - n, finished);
    if (!finished) return nullptr;
    jbyteArray res = env->NewByteArray((jsize) out.size());
    if (res) env->SetByteArrayRegion(res, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return res;
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeSetCancel)(JNIEnv *, jobject, jboolean cancel) {
    g_cancel.store(cancel);
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeFree)(JNIEnv *, jobject, jlong handle) {
    destroy(reinterpret_cast<Engine *>(handle));
}
