// JNI bridge between xyz.mdhv.clackpad.llama.LlamaCppEngine and real
// llama.cpp (vendored per this directory's CMakeLists.txt). Ported from
// Nooz's own nooz_llama_jni.cpp — same globals, same chat-template/sampling/
// decode-loop structure, same llama.cpp API calls — with JNI symbol names
// renamed to this app's package and the process-confinement guarantee moved
// from a Kotlin coroutine dispatcher to a plain single-thread
// java.util.concurrent.Executor (see LlamaCppEngine.kt's kdoc for why:
// Clackpad has no other kotlinx-coroutines dependency anywhere, and every
// other on-device AI call in this app already uses a raw background Thread,
// so a callback-style engine matches the rest of the codebase rather than
// introducing coroutines for one file). The native side itself — this file
// — is unchanged in substance from Nooz's, since the single-thread
// confinement guarantee is a Kotlin-side property either way; the native
// globals below are still process-global by design, still only ever touched
// from whichever one thread the Kotlin caller confines them to.
//
// Nooz's own file is itself adapted from llama.cpp's own maintained Android
// reference (examples/llama.android/lib/src/main/cpp/ai_chat.cpp upstream,
// at the same pinned commit), trimmed to what LlamaCppEngine actually calls
// (no benchmark harness) and to a smaller default context (Clackpad's calls
// — rewrite a message, continue a sentence — are a few dozen words at most,
// never a long chat history).
#include <android/log.h>
#include <jni.h>
#include <cmath>
#include <sstream>
#include <string>
#include <unistd.h>
#include <sampling.h>

#include "logging.h"
#include "chat.h"
#include "common.h"
#include "llama.h"

/**
 * LLama resources: context, model, batch and sampler — process-global by
 * design, exactly one of each. [xyz.mdhv.clackpad.llama.LlamaCppEngine] is
 * the only caller and confines every native call to one background thread,
 * so nothing here needs its own locking.
 */
constexpr int   N_THREADS_MIN        = 2;
constexpr int   N_THREADS_MAX        = 4;
constexpr int   N_THREADS_HEADROOM   = 2;

// Clackpad's own two capabilities (rewrite a message, continue a sentence)
// are both short single-turn prompts, nowhere near a long chat history — a
// smaller context than a general-purpose chat app needs keeps the KV cache's
// memory footprint down on a phone that's also running the rest of the app.
constexpr int   DEFAULT_CONTEXT_SIZE = 4096;
constexpr int   OVERFLOW_HEADROOM    = 4;
constexpr int   BATCH_SIZE           = 512;
constexpr float DEFAULT_SAMPLER_TEMP = 0.3f;

static llama_model             *g_model;
static llama_context           *g_context;
static llama_batch              g_batch;
static common_chat_templates_ptr g_chat_templates;
static common_sampler           *g_sampler;

extern "C"
JNIEXPORT void JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativeInit(
        JNIEnv *env, jobject /*unused*/, jstring nativeLibDir) {
    llama_log_set(clackpad_llama_android_log_callback, nullptr);

    // Loads any dynamic backend variants present in the app's native lib
    // dir. This build doesn't produce any (GGML_BACKEND_DL is off — see the
    // CMakeLists.txt comment), so in practice this call finds nothing and is
    // a harmless no-op; the CPU backend it would otherwise pick between is
    // already statically linked into libclackpad-llama.so.
    const auto *path_to_backend = env->GetStringUTFChars(nativeLibDir, nullptr);
    ggml_backend_load_all_from_path(path_to_backend);
    env->ReleaseStringUTFChars(nativeLibDir, path_to_backend);

    llama_backend_init();
    LOGi("Backend initialized; log handler set.");
}

extern "C"
JNIEXPORT jint JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativeLoad(
        JNIEnv *env, jobject /*unused*/, jstring jmodel_path) {
    llama_model_params model_params = llama_model_default_params();

    const auto *model_path = env->GetStringUTFChars(jmodel_path, nullptr);
    LOGd("%s: loading model from: %s", __func__, model_path);
    auto *model = llama_model_load_from_file(model_path, model_params);
    env->ReleaseStringUTFChars(jmodel_path, model_path);

    if (!model) {
        LOGe("%s: llama_model_load_from_file() returned null", __func__);
        return 1;
    }
    // A caller that retries nativeLoad() after a failed nativePrepare() (an
    // OOM allocating the KV cache, say) never went through nativeUnload() in
    // between — LlamaCppEngine.ensureModel() only calls that when it's
    // switching *away* from a previously successful load, not after its own
    // failure. Freeing any still-resident model here first, unconditionally,
    // means nativeLoad() can never leak the model it's about to replace on
    // any call path, not just the ones a caller happens to unload before.
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_model = model;
    return 0;
}

static llama_context *init_context(llama_model *model, const int n_ctx = DEFAULT_CONTEXT_SIZE) {
    if (!model) {
        LOGe("%s: model cannot be null", __func__);
        return nullptr;
    }

    const int n_threads = std::max(N_THREADS_MIN, std::min(N_THREADS_MAX,
                                    (int) sysconf(_SC_NPROCESSORS_ONLN) - N_THREADS_HEADROOM));
    LOGi("%s: using %d threads", __func__, n_threads);

    llama_context_params ctx_params = llama_context_default_params();
    const int trained_context_size = llama_model_n_ctx_train(model);
    if (n_ctx > trained_context_size) {
        LOGw("%s: model was trained with only %d context size! Enforcing %d anyway...",
             __func__, trained_context_size, n_ctx);
    }
    ctx_params.n_ctx = n_ctx;
    ctx_params.n_batch = BATCH_SIZE;
    ctx_params.n_ubatch = BATCH_SIZE;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;

    auto *context = llama_init_from_model(g_model, ctx_params);
    if (context == nullptr) {
        LOGe("%s: llama_init_from_model() returned null", __func__);
    }
    return context;
}

static common_sampler *new_sampler(float temp) {
    common_params_sampling sparams;
    sparams.temp = temp;
    return common_sampler_init(g_model, sparams);
}

extern "C"
JNIEXPORT jint JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativePrepare(
        JNIEnv * /*env*/, jobject /*unused*/) {
    auto *context = init_context(g_model);
    if (!context) { return 1; }
    g_context = context;
    g_batch = llama_batch_init(BATCH_SIZE, 0, 1);
    g_chat_templates = common_chat_templates_init(g_model, "");
    g_sampler = new_sampler(DEFAULT_SAMPLER_TEMP);
    return 0;
}

/**
 * Completion loop's long-term state: chat management + position tracking.
 * Reset at the top of every nativeProcessSystemPrompt call, since
 * LlamaCppEngine.complete() treats every call as a fresh single turn, never
 * a continuing conversation.
 */
constexpr const char *ROLE_SYSTEM    = "system";
constexpr const char *ROLE_USER      = "user";
constexpr const char *ROLE_ASSISTANT = "assistant";

static std::vector<common_chat_msg> chat_msgs;
static llama_pos system_prompt_position;
static llama_pos current_position;

static void reset_long_term_states() {
    chat_msgs.clear();
    system_prompt_position = 0;
    current_position = 0;
    llama_memory_clear(llama_get_memory(g_context), false);
}

/**
 * Context shifting by discarding the older half of the tokens appended
 * after the system prompt — needed only if a caller ever hands the engine
 * an unusually long message; ordinary rewrite/complete calls never come
 * close to DEFAULT_CONTEXT_SIZE.
 */
static void shift_context() {
    const int n_discard = (current_position - system_prompt_position) / 2;
    LOGi("%s: discarding %d tokens", __func__, n_discard);
    llama_memory_seq_rm(llama_get_memory(g_context), 0, system_prompt_position, system_prompt_position + n_discard);
    llama_memory_seq_add(llama_get_memory(g_context), 0, system_prompt_position + n_discard, current_position, -n_discard);
    current_position -= n_discard;
}

static std::string chat_add_and_format(const std::string &role, const std::string &content) {
    common_chat_msg new_msg;
    new_msg.role = role;
    new_msg.content = content;
    auto formatted = common_chat_format_single(
            g_chat_templates.get(), chat_msgs, new_msg, role == ROLE_USER, /* use_jinja */ false);
    chat_msgs.push_back(new_msg);
    return formatted;
}

/** Completion loop's short-term state: stop position + generated-so-far text. */
static llama_pos stop_generation_position;
static std::string cached_token_chars;
static std::ostringstream assistant_ss;

static void reset_short_term_states() {
    stop_generation_position = 0;
    cached_token_chars.clear();
    assistant_ss.str("");
}

static int decode_tokens_in_batches(
        llama_context *context,
        llama_batch &batch,
        const llama_tokens &tokens,
        const llama_pos start_pos,
        const bool compute_last_logit = false) {
    for (int i = 0; i < (int) tokens.size(); i += BATCH_SIZE) {
        const int cur_batch_size = std::min((int) tokens.size() - i, BATCH_SIZE);
        common_batch_clear(batch);

        if (start_pos + i + cur_batch_size >= DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM) {
            LOGw("%s: current batch won't fit into context! Shifting...", __func__);
            shift_context();
        }

        for (int j = 0; j < cur_batch_size; j++) {
            const llama_token token_id = tokens[i + j];
            const llama_pos position = start_pos + i + j;
            const bool want_logit = compute_last_logit && (i + j == (int) tokens.size() - 1);
            common_batch_add(batch, token_id, position, {0}, want_logit);
        }

        const int decode_result = llama_decode(context, batch);
        if (decode_result) {
            LOGe("%s: llama_decode failed w/ %d", __func__, decode_result);
            return 1;
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativeProcessSystemPrompt(
        JNIEnv *env, jobject /*unused*/, jstring jsystem_prompt) {
    reset_long_term_states();
    reset_short_term_states();

    const auto *system_prompt = env->GetStringUTFChars(jsystem_prompt, nullptr);
    std::string formatted_system_prompt(system_prompt);

    const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_chat_template) {
        formatted_system_prompt = chat_add_and_format(ROLE_SYSTEM, system_prompt);
    }
    env->ReleaseStringUTFChars(jsystem_prompt, system_prompt);

    const auto system_tokens = common_tokenize(g_context, formatted_system_prompt,
                                                has_chat_template, has_chat_template);

    const int max_batch_size = DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM;
    if ((int) system_tokens.size() > max_batch_size) {
        LOGe("%s: system prompt too long for context! %d tokens, max: %d",
             __func__, (int) system_tokens.size(), max_batch_size);
        return 1;
    }

    if (decode_tokens_in_batches(g_context, g_batch, system_tokens, current_position)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    system_prompt_position = current_position = (int) system_tokens.size();
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativeProcessUserPrompt(
        JNIEnv *env, jobject /*unused*/, jstring juser_prompt, jint n_predict) {
    reset_short_term_states();

    const auto *const user_prompt = env->GetStringUTFChars(juser_prompt, nullptr);
    std::string formatted_user_prompt(user_prompt);

    const bool has_chat_template = common_chat_templates_was_explicit(g_chat_templates.get());
    if (has_chat_template) {
        formatted_user_prompt = chat_add_and_format(ROLE_USER, user_prompt);
    }
    env->ReleaseStringUTFChars(juser_prompt, user_prompt);

    auto user_tokens = common_tokenize(g_context, formatted_user_prompt, has_chat_template, has_chat_template);

    const int user_prompt_size = (int) user_tokens.size();
    const int max_batch_size = DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM;
    if (user_prompt_size > max_batch_size) {
        const int skipped_tokens = user_prompt_size - max_batch_size;
        user_tokens.resize(max_batch_size);
        LOGw("%s: user prompt too long! Skipped %d tokens!", __func__, skipped_tokens);
    }

    if (decode_tokens_in_batches(g_context, g_batch, user_tokens, current_position, true)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    current_position += user_prompt_size;
    stop_generation_position = current_position + user_prompt_size + n_predict;
    return 0;
}

static bool is_valid_utf8(const char *string) {
    if (!string) { return true; }
    const auto *bytes = (const unsigned char *) string;
    int num;
    while (*bytes != 0x00) {
        if ((*bytes & 0x80) == 0x00) {
            num = 1;
        } else if ((*bytes & 0xE0) == 0xC0) {
            num = 2;
        } else if ((*bytes & 0xF0) == 0xE0) {
            num = 3;
        } else if ((*bytes & 0xF8) == 0xF0) {
            num = 4;
        } else {
            return false;
        }
        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) { return false; }
            bytes += 1;
        }
    }
    return true;
}

extern "C"
JNIEXPORT jstring JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativeGenerateNextToken(
        JNIEnv *env, jobject /*unused*/) {
    if (current_position >= DEFAULT_CONTEXT_SIZE - OVERFLOW_HEADROOM) {
        LOGw("%s: context full! Shifting...", __func__);
        shift_context();
    }

    if (current_position >= stop_generation_position) {
        return nullptr;
    }

    const auto new_token_id = common_sampler_sample(g_sampler, g_context, -1);
    common_sampler_accept(g_sampler, new_token_id, true);

    common_batch_clear(g_batch);
    common_batch_add(g_batch, new_token_id, current_position, {0}, true);
    if (llama_decode(g_context, g_batch) != 0) {
        LOGe("%s: llama_decode() failed for generated token", __func__);
        return nullptr;
    }
    current_position++;

    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), new_token_id)) {
        chat_add_and_format(ROLE_ASSISTANT, assistant_ss.str());
        return nullptr;
    }

    auto new_token_chars = common_token_to_piece(g_context, new_token_id);
    cached_token_chars += new_token_chars;

    jstring result;
    if (is_valid_utf8(cached_token_chars.c_str())) {
        result = env->NewStringUTF(cached_token_chars.c_str());
        assistant_ss << cached_token_chars;
        cached_token_chars.clear();
    } else {
        // A multi-byte UTF-8 character can span more than one token; hold
        // the partial bytes until a later token completes it rather than
        // ever handing Kotlin an invalid string.
        result = env->NewStringUTF("");
    }
    return result;
}

extern "C"
JNIEXPORT void JNICALL
Java_xyz_mdhv_clackpad_llama_LlamaCppEngine_nativeUnload(
        JNIEnv * /*unused*/, jobject /*unused*/) {
    reset_short_term_states();
    if (g_context) {
        chat_msgs.clear();
        system_prompt_position = 0;
        current_position = 0;
    }
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    g_chat_templates.reset();
    if (g_batch.token) { llama_batch_free(g_batch); g_batch = {}; }
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
}
