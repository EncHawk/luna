// libluna_llm.so: Luna's JNI shim over llama.cpp b8855 (A8, SPEC-ANDROID.md 2.4). Our own code, uses only llama.h.
//
// Threading contract (enforced by LlamaRuntime in Kotlin): every call that takes a model handle runs on one
// dedicated thread. The only calls allowed from other threads are nativeCancelSet and the nativeCancel*/
// nativeState* bookkeeping on objects that the generating thread is not using.
//
// Text crosses the boundary as UTF-8 byte arrays, never jstring: JNI's "modified UTF-8" encodes characters
// outside the BMP (emoji) as surrogate pairs, and a token piece can end in the middle of a character.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "luna_llm"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

// Generation outcome codes, mirrored by LlamaNative.Status in Kotlin.
constexpr jlong STATUS_EOG = 0;          // end-of-generation token
constexpr jlong STATUS_MAX_TOKENS = 1;   // maxTokens reached
constexpr jlong STATUS_CANCELLED = 2;    // cancel flag seen (between tokens or inside llama_decode)
constexpr jlong STATUS_CONTEXT_FULL = 3; // the next token would not fit in n_ctx
constexpr jlong STATUS_DECODE_ERROR = -1;
constexpr jlong STATUS_CALLBACK_ERROR = -2; // the Kotlin sink threw; the exception stays pending

struct CancelFlag {
    std::atomic<bool> cancelled{false};
};

struct Session {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    int n_batch = 512;
    // The flag of the request currently inside llama_decode, read by the abort callback.
    std::atomic<CancelFlag *> active{nullptr};
};

struct StateBlob {
    std::vector<uint8_t> data;
};

std::atomic<int> g_min_log_level{GGML_LOG_LEVEL_WARN};
std::atomic<int> g_last_log_level{GGML_LOG_LEVEL_INFO};

void log_to_logcat(ggml_log_level level, const char *text, void * /*user*/) {
    int lvl = level;
    if (lvl == GGML_LOG_LEVEL_CONT) lvl = g_last_log_level.load();
    else g_last_log_level.store(lvl);
    if (lvl < g_min_log_level.load()) return;
    int prio = lvl >= GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR
             : lvl == GGML_LOG_LEVEL_WARN  ? ANDROID_LOG_WARN
             : lvl == GGML_LOG_LEVEL_INFO  ? ANDROID_LOG_INFO
                                           : ANDROID_LOG_DEBUG;
    __android_log_write(prio, "llama.cpp", text);
}

bool abort_cb(void *data) {
    auto *s = static_cast<Session *>(data);
    CancelFlag *f = s->active.load(std::memory_order_acquire);
    return f != nullptr && f->cancelled.load(std::memory_order_relaxed);
}

inline Session *as_session(jlong h) { return reinterpret_cast<Session *>(h); }
inline CancelFlag *as_flag(jlong p) { return reinterpret_cast<CancelFlag *>(p); }
inline bool is_cancelled(CancelFlag *f) { return f != nullptr && f->cancelled.load(std::memory_order_relaxed); }

int64_t now_us() {
    using namespace std::chrono;
    return duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count();
}

void throw_java(JNIEnv *env, const char *cls, const std::string &msg) {
    jclass c = env->FindClass(cls);
    if (c != nullptr) env->ThrowNew(c, msg.c_str());
}

std::vector<llama_token> to_tokens(JNIEnv *env, jintArray arr) {
    jsize n = env->GetArrayLength(arr);
    std::vector<llama_token> out(static_cast<size_t>(n));
    if (n > 0) env->GetIntArrayRegion(arr, 0, n, reinterpret_cast<jint *>(out.data()));
    return out;
}

// Sets the active flag for the abort callback for the lifetime of one decode phase.
struct ActiveFlag {
    Session *s;
    ActiveFlag(Session *s_, CancelFlag *f) : s(s_) { s->active.store(f, std::memory_order_release); }
    ~ActiveFlag() { s->active.store(nullptr, std::memory_order_release); }
};

// Decodes tokens in n_batch chunks; positions continue from the sequence's current end.
// Returns STATUS_EOG (0) on success, STATUS_CANCELLED or STATUS_DECODE_ERROR otherwise.
jlong decode_all(Session *s, std::vector<llama_token> &tokens, CancelFlag *flag) {
    for (size_t i = 0; i < tokens.size(); i += static_cast<size_t>(s->n_batch)) {
        if (is_cancelled(flag)) return STATUS_CANCELLED;
        int32_t n = static_cast<int32_t>(std::min(tokens.size() - i, static_cast<size_t>(s->n_batch)));
        int32_t rc = llama_decode(s->ctx, llama_batch_get_one(tokens.data() + i, n));
        if (rc == 2) return STATUS_CANCELLED; // aborted by abort_cb
        if (rc != 0) {
            LOGE("llama_decode failed: %d (chunk at %zu, %d tokens)", rc, i, n);
            return STATUS_DECODE_ERROR;
        }
    }
    return STATUS_EOG;
}

llama_sampler *make_sampler(float temperature, float top_p, int32_t top_k, float min_p, uint32_t seed) {
    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    sp.no_perf = true;
    llama_sampler *chain = llama_sampler_chain_init(sp);
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
        return chain;
    }
    // Same order and defaults as llama-server (top_k -> top_p -> min_p -> temp -> dist), which the desktop uses.
    if (top_k > 0) llama_sampler_chain_add(chain, llama_sampler_init_top_k(top_k));
    if (top_p < 1.0f) llama_sampler_chain_add(chain, llama_sampler_init_top_p(top_p, 1));
    if (min_p > 0.0f) llama_sampler_chain_add(chain, llama_sampler_init_min_p(min_p, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(chain, llama_sampler_init_dist(seed));
    return chain;
}

long read_status_kb(const char *key) {
    FILE *f = std::fopen("/proc/self/status", "r");
    if (f == nullptr) return -1;
    char line[256];
    long kb = -1;
    size_t klen = std::strlen(key);
    while (std::fgets(line, sizeof line, f) != nullptr) {
        if (std::strncmp(line, key, klen) == 0 && line[klen] == ':') {
            kb = std::strtol(line + klen + 1, nullptr, 10);
            break;
        }
    }
    std::fclose(f);
    return kb;
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM * /*vm*/, void * /*reserved*/) {
    llama_log_set(log_to_logcat, nullptr);
    llama_backend_init();
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeSetVerbose(JNIEnv *, jclass, jboolean verbose) {
    g_min_log_level.store(verbose ? GGML_LOG_LEVEL_INFO : GGML_LOG_LEVEL_WARN);
}

JNIEXPORT jstring JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeSystemInfo(JNIEnv *env, jclass) {
    return env->NewStringUTF(llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeLoad(JNIEnv *env, jclass, jbyteArray jpath, jint n_ctx, jint n_threads,
                                               jint n_batch) {
    jsize plen = env->GetArrayLength(jpath);
    std::string path(static_cast<size_t>(plen), '\0');
    env->GetByteArrayRegion(jpath, 0, plen, reinterpret_cast<jbyte *>(path.data()));

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0; // CPU path only (A8); OpenCL/Hexagon are not compiled in
    mp.use_mmap = true;
    mp.use_mlock = false;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (model == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "llama_model_load_from_file failed: " + path);
        return 0;
    }

    auto s = std::make_unique<Session>();
    s->model = model;
    s->vocab = llama_model_get_vocab(model);
    s->n_batch = n_batch > 0 ? n_batch : 512;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(n_ctx);
    cp.n_batch = static_cast<uint32_t>(s->n_batch);
    cp.n_ubatch = static_cast<uint32_t>(s->n_batch);
    cp.n_seq_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = s.get();
    cp.no_perf = true;
    s->ctx = llama_init_from_model(model, cp);
    if (s->ctx == nullptr) {
        llama_model_free(model);
        throw_java(env, "java/lang/IllegalStateException", "llama_init_from_model failed");
        return 0;
    }
    LOGI("loaded %s: n_ctx=%u threads=%d batch=%d", path.c_str(), llama_n_ctx(s->ctx), n_threads, s->n_batch);
    return reinterpret_cast<jlong>(s.release());
}

JNIEXPORT void JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeUnload(JNIEnv *, jclass, jlong handle) {
    Session *s = as_session(handle);
    if (s == nullptr) return;
    if (s->ctx != nullptr) llama_free(s->ctx);
    if (s->model != nullptr) llama_model_free(s->model);
    delete s;
}

/** [model bytes, parameter count, n_ctx, n_ctx_train]. */
JNIEXPORT jlongArray JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeModelInfo(JNIEnv *env, jclass, jlong handle) {
    Session *s = as_session(handle);
    jlong v[4] = {
        static_cast<jlong>(llama_model_size(s->model)),
        static_cast<jlong>(llama_model_n_params(s->model)),
        static_cast<jlong>(llama_n_ctx(s->ctx)),
        static_cast<jlong>(llama_model_n_ctx_train(s->model)),
    };
    jlongArray out = env->NewLongArray(4);
    env->SetLongArrayRegion(out, 0, 4, v);
    return out;
}

JNIEXPORT jintArray JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeTokenize(JNIEnv *env, jclass, jlong handle, jbyteArray jtext,
                                                   jboolean add_special, jboolean parse_special) {
    Session *s = as_session(handle);
    jsize len = env->GetArrayLength(jtext);
    std::string text(static_cast<size_t>(len), '\0');
    env->GetByteArrayRegion(jtext, 0, len, reinterpret_cast<jbyte *>(text.data()));
    std::vector<llama_token> toks(static_cast<size_t>(len) + 8);
    int32_t n = llama_tokenize(s->vocab, text.data(), len, toks.data(), static_cast<int32_t>(toks.size()),
                               add_special, parse_special);
    if (n < 0) {
        toks.resize(static_cast<size_t>(-n));
        n = llama_tokenize(s->vocab, text.data(), len, toks.data(), static_cast<int32_t>(toks.size()), add_special,
                           parse_special);
    }
    if (n < 0) {
        throw_java(env, "java/lang/IllegalStateException", "llama_tokenize failed");
        return nullptr;
    }
    jintArray out = env->NewIntArray(n);
    env->SetIntArrayRegion(out, 0, n, reinterpret_cast<const jint *>(toks.data()));
    return out;
}

JNIEXPORT void JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeClear(JNIEnv *, jclass, jlong handle) {
    llama_memory_clear(llama_get_memory(as_session(handle)->ctx), true);
}

/** Clears the sequence and evaluates tokens (a level prefix). Returns a STATUS_* code. */
JNIEXPORT jlong JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeEvalPrefix(JNIEnv *env, jclass, jlong handle, jintArray jtokens,
                                                     jlong cancel_ptr) {
    Session *s = as_session(handle);
    std::vector<llama_token> tokens = to_tokens(env, jtokens);
    llama_memory_clear(llama_get_memory(s->ctx), true);
    CancelFlag *flag = as_flag(cancel_ptr);
    ActiveFlag active(s, flag);
    return decode_all(s, tokens, flag);
}

/** Copies sequence 0 (the evaluated prefix) into a native blob. Returns 0 on failure. */
JNIEXPORT jlong JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeStateSave(JNIEnv *, jclass, jlong handle) {
    Session *s = as_session(handle);
    size_t size = llama_state_seq_get_size(s->ctx, 0);
    if (size == 0) return 0;
    auto blob = std::make_unique<StateBlob>();
    blob->data.resize(size);
    size_t written = llama_state_seq_get_data(s->ctx, blob->data.data(), size, 0);
    if (written == 0) {
        LOGW("llama_state_seq_get_data wrote 0 of %zu bytes", size);
        return 0;
    }
    blob->data.resize(written);
    return reinterpret_cast<jlong>(blob.release());
}

/** Clears memory and restores a saved prefix into sequence 0. */
JNIEXPORT jboolean JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeStateRestore(JNIEnv *, jclass, jlong handle, jlong blob_ptr) {
    Session *s = as_session(handle);
    auto *blob = reinterpret_cast<StateBlob *>(blob_ptr);
    llama_memory_clear(llama_get_memory(s->ctx), true);
    size_t read = llama_state_seq_set_data(s->ctx, blob->data.data(), blob->data.size(), 0);
    if (read == 0) {
        LOGW("llama_state_seq_set_data failed (%zu bytes)", blob->data.size());
        llama_memory_clear(llama_get_memory(s->ctx), true);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeStateSize(JNIEnv *, jclass, jlong blob_ptr) {
    return static_cast<jlong>(reinterpret_cast<StateBlob *>(blob_ptr)->data.size());
}

JNIEXPORT void JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeStateFree(JNIEnv *, jclass, jlong blob_ptr) {
    delete reinterpret_cast<StateBlob *>(blob_ptr);
}

JNIEXPORT jlong JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeCancelNew(JNIEnv *, jclass) {
    return reinterpret_cast<jlong>(new CancelFlag());
}

JNIEXPORT void JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeCancelSet(JNIEnv *, jclass, jlong ptr) {
    as_flag(ptr)->cancelled.store(true, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeCancelFree(JNIEnv *, jclass, jlong ptr) {
    delete as_flag(ptr);
}

/**
 * Decodes `tokens` after whatever sequence 0 already holds (a restored prefix, or nothing after nativeClear),
 * then samples up to maxTokens tokens, calling sink.onToken(byte[]) with each token's UTF-8 piece (which may
 * end mid-character). The cancel flag is checked before every decode and inside llama_decode.
 *
 * Returns [status, prompt tokens, generated tokens, prompt eval us, first token us, decode us, total us].
 * "first token us" runs from entry to the first onToken call; "decode us" covers tokens 2..n.
 */
JNIEXPORT jlongArray JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeGenerate(JNIEnv *env, jclass, jlong handle, jintArray jtokens,
                                                   jint max_tokens, jfloat temperature, jfloat top_p, jint top_k,
                                                   jfloat min_p, jint seed, jlong cancel_ptr, jobject sink) {
    Session *s = as_session(handle);
    CancelFlag *flag = as_flag(cancel_ptr);
    jclass sink_cls = env->GetObjectClass(sink);
    jmethodID on_token = env->GetMethodID(sink_cls, "onToken", "([B)V");
    if (on_token == nullptr) return nullptr; // NoSuchMethodError pending

    const int64_t t0 = now_us();
    int64_t t_prompt = 0, t_first = 0, t_first_abs = 0;
    jlong n_gen = 0;
    jlong status = STATUS_MAX_TOKENS;
    std::vector<llama_token> tokens = to_tokens(env, jtokens);
    const uint32_t n_ctx = llama_n_ctx(s->ctx);

    {
        ActiveFlag active(s, flag);
        llama_memory_t mem = llama_get_memory(s->ctx);
        const llama_pos past = llama_memory_seq_pos_max(mem, 0) + 1;
        if (static_cast<size_t>(past) + tokens.size() + 1 > n_ctx) {
            status = STATUS_CONTEXT_FULL;
        } else if (tokens.empty()) {
            status = STATUS_DECODE_ERROR; // nothing to produce logits from
        } else {
            status = decode_all(s, tokens, flag);
        }
        t_prompt = now_us() - t0;

        if (status == STATUS_EOG) {
            status = STATUS_MAX_TOKENS;
            llama_sampler *smpl = make_sampler(temperature, top_p, top_k, min_p, static_cast<uint32_t>(seed));
            std::vector<char> piece(64);
            llama_pos pos = llama_memory_seq_pos_max(mem, 0) + 1;
            for (jint i = 0; i < max_tokens; ++i) {
                if (is_cancelled(flag)) { status = STATUS_CANCELLED; break; }
                llama_token tok = llama_sampler_sample(smpl, s->ctx, -1);
                if (llama_vocab_is_eog(s->vocab, tok)) { status = STATUS_EOG; break; }

                int32_t n = llama_token_to_piece(s->vocab, tok, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
                if (n < 0) {
                    piece.resize(static_cast<size_t>(-n));
                    n = llama_token_to_piece(s->vocab, tok, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
                }
                ++n_gen;
                if (n > 0) {
                    jbyteArray bytes = env->NewByteArray(n);
                    env->SetByteArrayRegion(bytes, 0, n, reinterpret_cast<const jbyte *>(piece.data()));
                    env->CallVoidMethod(sink, on_token, bytes);
                    env->DeleteLocalRef(bytes);
                    if (env->ExceptionCheck()) { status = STATUS_CALLBACK_ERROR; break; }
                }
                if (n_gen == 1) { t_first_abs = now_us(); t_first = t_first_abs - t0; }

                if (i + 1 >= max_tokens) break; // no need to decode a token we will not sample from
                if (static_cast<uint32_t>(pos) + 1 > n_ctx) { status = STATUS_CONTEXT_FULL; break; }
                if (is_cancelled(flag)) { status = STATUS_CANCELLED; break; }
                int32_t rc = llama_decode(s->ctx, llama_batch_get_one(&tok, 1));
                if (rc == 2) { status = STATUS_CANCELLED; break; }
                if (rc != 0) { LOGE("llama_decode (token %d) failed: %d", i, rc); status = STATUS_DECODE_ERROR; break; }
                ++pos;
            }
            llama_sampler_free(smpl);
        }
    }

    const int64_t t_end = now_us();
    jlong v[7] = {
        status,
        static_cast<jlong>(tokens.size()),
        n_gen,
        t_prompt,
        t_first,
        t_first_abs > 0 ? t_end - t_first_abs : 0,
        t_end - t0,
    };
    jlongArray out = env->NewLongArray(7);
    if (out != nullptr) env->SetLongArrayRegion(out, 0, 7, v);
    return out;
}

/** [VmRSS kB, VmHWM kB] of this process. */
JNIEXPORT jlongArray JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeMemoryUsage(JNIEnv *env, jclass) {
    jlong v[2] = {read_status_kb("VmRSS"), read_status_kb("VmHWM")};
    jlongArray out = env->NewLongArray(2);
    env->SetLongArrayRegion(out, 0, 2, v);
    return out;
}

/** Resets VmHWM to the current RSS (Linux clear_refs "5"), so a benchmark can measure the peak of one phase. */
JNIEXPORT jboolean JNICALL
Java_app_luna_chess_llm_LlamaNative_nativeResetPeakRss(JNIEnv *, jclass) {
    FILE *f = std::fopen("/proc/self/clear_refs", "w");
    if (f == nullptr) return JNI_FALSE;
    bool ok = std::fputs("5", f) >= 0;
    ok = (std::fclose(f) == 0) && ok;
    return ok ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
