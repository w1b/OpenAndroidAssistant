// Copyright 2026 OpenAndroidAssistant contributors
// SPDX-License-Identifier: AGPL-3.0-or-later

// JNI for model/OmniNative.kt: one LFM3-Omni model with one conversation, on llama.cpp.
// Not thread-safe except cancel(); the caller keeps everything on one thread.

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstring>
#include <fstream>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

#include "ggml-cpu.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"
#include "pace.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG(priority, ...) __android_log_print(priority, "OmniNative", __VA_ARGS__)
#else
#include <cstdio>
#define ANDROID_LOG_WARN 5
#define LOG(priority, ...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace {

constexpr int kBatch = 512;
// The most guessed tokens one step() checks, and so the most the model's state must be able to step back.
constexpr int kMaxGuess = 7;
// More would mostly wait for each other, and for whatever else the phone is doing.
constexpr int kThreads = 4;
// Only batches this long, as in the prompt, have enough work between waits for every fast core.
constexpr int kLongRead = 128;

void on_log(ggml_log_level level, const char * text, void *) {
    static std::string line;
    if (level == GGML_LOG_LEVEL_WARN || level == GGML_LOG_LEVEL_ERROR || (level == GGML_LOG_LEVEL_CONT && !line.empty())) {
        line += text;
        if (line.back() == '\n') {
            line.pop_back();
            LOG(ANDROID_LOG_WARN, "%s", line.c_str());
            line.clear();
        }
    }
}

bool has_gpu() {
    return ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_GPU) != nullptr ||
           ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_IGPU) != nullptr;
}

// The processor cores without the slowest kind. All of them if they're alike, or too few would be left.
std::vector<int> fast_cores() {
    std::vector<long> speeds;
    for (int i = 0; i < GGML_MAX_N_THREADS; i++) {
        std::ifstream file("/sys/devices/system/cpu/cpu" + std::to_string(i) + "/cpufreq/cpuinfo_max_freq");
        long speed = 0;
        if (!(file >> speed)) {
            break;
        }
        speeds.push_back(speed);
    }
    std::vector<int> fast, all;
    for (int i = 0; i < (int) speeds.size(); i++) {
        all.push_back(i);
        if (speeds[i] > *std::min_element(speeds.begin(), speeds.end())) {
            fast.push_back(i);
        }
    }
    return (int) fast.size() >= kThreads ? fast : all;
}

// Threads that stay for as long as the model does: a step is too short to start new ones for. They keep off the slowest
// cores, because all of them wait for the last one about a thousand times in every step.
ggml_threadpool * new_threads(const std::vector<int> & cores) {
    auto params = ggml_threadpool_params_default(std::max(kThreads, (int) cores.size()));
    params.poll = 1;
    for (const int core : cores) {
        params.cpumask[core] = true;
    }
    return ggml_threadpool_new(&params);
}

// Asked too much, but nothing is broken.
struct TooLong : std::runtime_error {
    TooLong() : std::runtime_error("The conversation is too long for the on-device model") {}
};

struct Engine {
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model { nullptr, llama_model_free };
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> greedy { nullptr, llama_sampler_free };
    std::unique_ptr<ggml_threadpool, decltype(&ggml_threadpool_free)> workers { nullptr, ggml_threadpool_free };
    std::unique_ptr<llama_context, decltype(&llama_free)>     ctx { nullptr, llama_free };
    std::unique_ptr<mtmd_context, decltype(&mtmd_free)>       ears { nullptr, mtmd_free };
    const llama_vocab * vocab = nullptr;

    std::atomic<bool> cancelled { false };
    llama_pos   n_past = 0;
    llama_token next   = -1; // sampled but not read yet
    bool        failed = false;
    Pace        pace;
    bool        gpu;
    int         all_threads = kThreads;

    // Runs something that uses the model. If that fails, its state can't be relied on anymore, wherever it seems to be.
    template <typename F> auto use(F f) {
        failed = true;
        try {
            auto result = f(*this);
            failed = false;
            return result;
        } catch (const TooLong &) {
            failed = false;
            throw;
        }
    }

    std::vector<uint8_t> checkpoint;
    llama_pos            checkpoint_past = 0;

    Engine(const char * path, bool gpu, int n_ctx) : gpu(gpu) {
        auto mp         = llama_model_default_params();
        mp.n_gpu_layers = gpu ? -1 : 0;
        mp.load_mode    = LLAMA_LOAD_MODE_MMAP;
        ggml_backend_dev_t cpu_only[] = { nullptr };
        if (!gpu) {
            mp.devices = cpu_only;
        } else if (!has_gpu()) {
            throw std::runtime_error("This phone has no GPU the model can use");
        }
        model.reset(llama_model_load_from_file(path, mp));
        if (!model) {
            throw std::runtime_error("The model file couldn't be loaded");
        }
        vocab = llama_model_get_vocab(model.get());

        auto cp            = llama_context_default_params();
        cp.n_ctx           = n_ctx;
        cp.n_batch         = kBatch;
        cp.n_ubatch        = kBatch;
        cp.n_seq_max       = 1;
        cp.n_rs_seq        = kMaxGuess;
        cp.n_outputs_max   = kMaxGuess + 1;
        cp.n_outputs_max_per_seq = kMaxGuess + 1;
        cp.n_threads       = kThreads;
        cp.n_threads_batch = kThreads;
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
        cp.offload_kqv     = gpu;
        cp.op_offload      = gpu;
        cp.swa_full        = false;
        cp.no_perf         = true;
        // Greedy, as the model file recommends. The GPU picks the token itself: the scores of the whole vocabulary
        // are in memory that takes the CPU as long to read as the GPU needs to compute them.
        greedy.reset(llama_sampler_chain_init(llama_sampler_chain_default_params()));
        llama_sampler_chain_add(greedy.get(), llama_sampler_init_greedy());
        llama_sampler_seq_config sampler { 0, greedy.get() };
        cp.samplers   = &sampler;
        cp.n_samplers = 1;
        ctx.reset(llama_init_from_model(model.get(), cp));
        if (!ctx) {
            throw std::runtime_error("Not enough memory for the model");
        }
        const auto cores = fast_cores();
        all_threads = std::max(kThreads, (int) cores.size());
        workers.reset(new_threads(cores));
        llama_attach_threadpool(ctx.get(), workers.get(), workers.get());
    }

    std::vector<llama_token> tokenize(const std::string & text, bool special) const {
        std::vector<llama_token> out(text.size() + 1);
        const int n = llama_tokenize(vocab, text.data(), text.size(), out.data(), out.size(), false, special);
        if (n < 0) {
            throw std::runtime_error("Text couldn't be tokenized");
        }
        out.resize(n);
        return out;
    }

    void decode(llama_batch & batch) {
        if (n_past + batch.n_tokens > (int) llama_n_ctx(ctx.get())) {
            throw TooLong();
        }
        llama_set_n_threads(ctx.get(), kThreads, batch.n_tokens >= kLongRead ? all_threads : kThreads);
        if (const int r = llama_decode(ctx.get(), batch); r != 0) {
            throw std::runtime_error("The on-device model failed (" + std::to_string(r) + ")");
        }
    }

    // What follows the given token of the last batch.
    llama_token picked(int i) const {
        const llama_token token = llama_get_sampled_token_ith(ctx.get(), i);
        if (token < 0) {
            throw std::runtime_error("The on-device model didn't answer");
        }
        return token;
    }

    void add(llama_batch & batch, llama_token token, llama_pos pos, bool output) const {
        const int i = batch.n_tokens++;
        batch.token[i]     = token;
        batch.pos[i]       = pos;
        batch.n_seq_id[i]  = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i]    = output;
    }

    // Appends tokens and, with sample, picks the token that follows. False if cancelled on the way.
    bool read(const std::vector<llama_token> & tokens, bool sample) {
        if (gpu) {
            pace.hurry(); // the processor alone doesn't gain from it
        }
        next = -1;
        int last = -1;
        llama_batch batch = llama_batch_init(kBatch, 0, 1);
        std::unique_ptr<llama_batch, void (*)(llama_batch *)> guard(&batch, [](llama_batch * b) { llama_batch_free(*b); });
        for (size_t i = 0; i < tokens.size();) {
            if (cancelled) {
                return false;
            }
            batch.n_tokens = 0;
            for (; i < tokens.size() && batch.n_tokens < kBatch; i++) {
                add(batch, tokens[i], n_past + batch.n_tokens, sample && i + 1 == tokens.size());
            }
            decode(batch);
            n_past += batch.n_tokens;
            last = batch.n_tokens - 1;
        }
        if (sample) {
            next = picked(last);
        }
        return true;
    }

    // Appends speech, wrapped in the model's audio markers.
    bool hear(const float * samples, size_t n) {
        if (!ears) {
            throw std::runtime_error("The audio part of the model isn't loaded");
        }
        next = -1;
        std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> audio(mtmd_bitmap_init_from_audio(n, samples), mtmd_bitmap_free);
        std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(mtmd_input_chunks_init(), mtmd_input_chunks_free);
        const char * marker = mtmd_default_marker();
        const mtmd_input_text text { marker, strlen(marker), false, true };
        const mtmd_bitmap * bitmaps[] = { audio.get() };
        if (mtmd_tokenize(ears.get(), chunks.get(), &text, bitmaps, 1) != 0) {
            throw std::runtime_error("The recording couldn't be read");
        }
        for (size_t i = 0; i < mtmd_input_chunks_size(chunks.get()); i++) {
            if (cancelled) {
                return false;
            }
            llama_pos past = n_past;
            if (mtmd_helper_eval_chunk_single(ears.get(), ctx.get(), mtmd_input_chunks_get(chunks.get(), i), n_past, 0, kBatch, false, &past) != 0) {
                throw std::runtime_error("The recording couldn't be read");
            }
            n_past = past;
        }
        return true;
    }

    // Reads the last sampled token together with a guess of what follows it. Returns the tokens the model really
    // picks: the part of the guess it agrees with, and one more. The result is the same as without a guess.
    // A wide step always has the same size, because every change of size costs more than the unused places.
    std::vector<llama_token> step(std::vector<llama_token> guess, bool wide) {
        if (next < 0) {
            throw std::runtime_error("Nothing to continue from");
        }
        const int n_guess = wide ? kMaxGuess : 0;
        guess.resize(n_guess, 0);
        llama_batch batch = llama_batch_init(kMaxGuess + 1, 0, 1);
        std::unique_ptr<llama_batch, void (*)(llama_batch *)> guard(&batch, [](llama_batch * b) { llama_batch_free(*b); });
        add(batch, next, n_past, true);
        for (int i = 0; i < n_guess; i++) {
            add(batch, guess[i], n_past + 1 + i, true);
        }
        const int64_t start = Pace::now();
        decode(batch);
        const int64_t submitted = Pace::now();

        std::vector<llama_token> out;
        do {
            out.push_back(picked(out.size()));
        } while ((int) out.size() <= n_guess && out.back() == guess[out.size() - 1]);
        if (gpu) {
            pace.step(start, submitted);
        }
        n_past += out.size();
        next = out.back();
        if ((int) out.size() <= n_guess && !llama_memory_seq_rm(llama_get_memory(ctx.get()), 0, n_past, -1)) {
            throw std::runtime_error("The on-device model couldn't step back");
        }
        return out;
    }

    // Remembers this point, to come back to it if a run is cancelled. Attention over the whole conversation can be
    // cut anywhere, so only the state that can't be is copied.
    void mark() {
        constexpr auto flags = LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY | LLAMA_STATE_SEQ_FLAGS_ON_DEVICE;
        checkpoint.resize(llama_state_seq_get_size_ext(ctx.get(), 0, flags));
        checkpoint.resize(llama_state_seq_get_data_ext(ctx.get(), checkpoint.data(), checkpoint.size(), 0, flags));
        checkpoint_past = n_past;
    }

    void rewind() {
        if (failed) {
            throw std::runtime_error("The on-device model stopped working");
        }
        constexpr auto flags = LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY | LLAMA_STATE_SEQ_FLAGS_ON_DEVICE;
        if (n_past == checkpoint_past) {
            return;
        }
        if (llama_state_seq_set_data_ext(ctx.get(), checkpoint.data(), checkpoint.size(), 0, flags) != checkpoint.size() ||
            !llama_memory_seq_rm(llama_get_memory(ctx.get()), 0, checkpoint_past, -1)) {
            throw std::runtime_error("The on-device model couldn't go back");
        }
        n_past = checkpoint_past;
        next   = -1;
    }

    void clear() {
        llama_memory_clear(llama_get_memory(ctx.get()), false);
        n_past = 0;
        next   = -1;
    }

    // The file keeps the position as its only "token".
    bool save(const char * path) {
        const llama_token past = n_past;
        return llama_state_seq_save_file(ctx.get(), path, 0, &past, 1) > 0;
    }

    bool restore(const char * path) {
        clear();
        llama_token past = 0;
        size_t n = 0;
        if (llama_state_seq_load_file(ctx.get(), path, 0, &past, 1, &n) == 0 || n != 1) {
            clear();
            return false;
        }
        n_past = past;
        return true;
    }
};

void raise(JNIEnv * env, const std::exception & e) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
}

std::string utf8(JNIEnv * env, jbyteArray bytes) {
    std::string out(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, out.size(), (jbyte *) out.data());
    return out;
}

struct Path {
    JNIEnv * env;
    jstring s;
    const char * c;
    Path(JNIEnv * env, jstring s) : env(env), s(s), c(env->GetStringUTFChars(s, nullptr)) {}
    ~Path() { env->ReleaseStringUTFChars(s, c); }
};

std::vector<llama_token> tokens_of(JNIEnv * env, jintArray a) {
    std::vector<llama_token> out(env->GetArrayLength(a));
    env->GetIntArrayRegion(a, 0, out.size(), out.data());
    return out;
}

jintArray int_array(JNIEnv * env, const std::vector<llama_token> & v) {
    jintArray out = env->NewIntArray(v.size());
    env->SetIntArrayRegion(out, 0, v.size(), v.data());
    return out;
}

Engine * engine(jlong handle) {
    return reinterpret_cast<Engine *>(handle);
}

} // namespace

#define JNI(type, name) extern "C" JNIEXPORT type JNICALL Java_org_openandroidassistant_model_OmniNative_##name

JNI(jlong, load)(JNIEnv * env, jobject, jstring path, jboolean gpu, jint n_ctx) {
    llama_log_set(on_log, nullptr);
    mtmd_helper_log_set(on_log, nullptr);
    try {
        return reinterpret_cast<jlong>(new Engine(Path(env, path).c, gpu, n_ctx));
    } catch (const std::exception & e) {
        raise(env, e);
        return 0;
    }
}

JNI(void, loadEars)(JNIEnv * env, jobject, jlong h, jstring path, jboolean gpu) {
    auto params      = mtmd_context_params_default();
    params.use_gpu   = gpu;
    params.n_threads = kThreads;
    params.warmup    = false;
    params.audio_input_only = true;
    auto * e = engine(h);
    params.threadpool = e->workers.get();
    e->ears.reset(mtmd_init_from_file(Path(env, path).c, e->model.get(), params));
    if (!e->ears) {
        raise(env, std::runtime_error("The audio part of the model couldn't be loaded"));
    }
}

JNI(void, free)(JNIEnv *, jobject, jlong h) {
    delete engine(h);
}

JNI(jintArray, tokenize)(JNIEnv * env, jobject, jlong h, jbyteArray text, jboolean special) {
    try {
        return int_array(env, engine(h)->tokenize(utf8(env, text), special));
    } catch (const std::exception & e) {
        raise(env, e);
        return nullptr;
    }
}

JNI(jbyteArray, piece)(JNIEnv * env, jobject, jlong h, jint token) {
    char buf[256];
    const int n = std::max(0, llama_token_to_piece(engine(h)->vocab, token, buf, sizeof(buf), 0, true));
    jbyteArray out = env->NewByteArray(n);
    env->SetByteArrayRegion(out, 0, n, (const jbyte *) buf);
    return out;
}

JNI(jboolean, isEnd)(JNIEnv *, jobject, jlong h, jint token) {
    return llama_vocab_is_eog(engine(h)->vocab, token);
}

JNI(jboolean, read)(JNIEnv * env, jobject, jlong h, jintArray tokens, jboolean sample) {
    try {
        return engine(h)->use([&](Engine & e) { return e.read(tokens_of(env, tokens), sample); });
    } catch (const std::exception & e) {
        raise(env, e);
        return false;
    }
}

JNI(jboolean, hear)(JNIEnv * env, jobject, jlong h, jfloatArray samples) {
    std::vector<float> pcm(env->GetArrayLength(samples));
    env->GetFloatArrayRegion(samples, 0, pcm.size(), pcm.data());
    try {
        return engine(h)->use([&](Engine & e) { return e.hear(pcm.data(), pcm.size()); });
    } catch (const std::exception & e) {
        raise(env, e);
        return false;
    }
}

JNI(jint, next)(JNIEnv *, jobject, jlong h) {
    return engine(h)->next;
}

JNI(jintArray, step)(JNIEnv * env, jobject, jlong h, jintArray guess, jboolean wide) {
    try {
        return int_array(env, engine(h)->use([&](Engine & e) { return e.step(tokens_of(env, guess), wide); }));
    } catch (const std::exception & e) {
        raise(env, e);
        return nullptr;
    }
}

JNI(jint, position)(JNIEnv *, jobject, jlong h) {
    return engine(h)->n_past;
}

JNI(void, setCancelled)(JNIEnv *, jobject, jlong h, jboolean cancelled) {
    engine(h)->cancelled = cancelled;
}

JNI(void, mark)(JNIEnv * env, jobject, jlong h) {
    try {
        engine(h)->use([](Engine & e) { return e.mark(), true; });
    } catch (const std::exception & e) {
        raise(env, e);
    }
}

JNI(void, rewind)(JNIEnv * env, jobject, jlong h) {
    try {
        engine(h)->rewind();
    } catch (const std::exception & e) {
        raise(env, e);
    }
}

JNI(void, clear)(JNIEnv * env, jobject, jlong h) {
    try {
        engine(h)->clear();
    } catch (const std::exception & e) {
        raise(env, e);
    }
}

JNI(jboolean, save)(JNIEnv * env, jobject, jlong h, jstring path) {
    try {
        return engine(h)->save(Path(env, path).c);
    } catch (const std::exception & e) {
        raise(env, e);
        return false;
    }
}

JNI(jboolean, restore)(JNIEnv * env, jobject, jlong h, jstring path) {
    try {
        return engine(h)->restore(Path(env, path).c);
    } catch (const std::exception & e) {
        raise(env, e);
        return false;
    }
}
