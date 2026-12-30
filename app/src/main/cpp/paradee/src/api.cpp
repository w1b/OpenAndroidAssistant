// SPDX-License-Identifier: AGPL-3.0-or-later
#include "../include/paradee_tts.h"
#include "engine.h"
#include "internal.h"
#include <cmath>
#include <memory>
#include <mutex>
#include <new>
#if defined(__aarch64__)
#include <sys/auxv.h>
#ifndef HWCAP_ASIMDHP
#define HWCAP_ASIMDHP (1 << 10)
#endif
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1 << 20)
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1 << 13)
#endif
#endif

// The engine is compiled several times, each time in a namespace of its own (build files). isa: 0 plain C++, 1 dotprod, 2 i8mm kernels.
// Returns null and fills `error` if the weights do not fit.
#define PRD_VARIANT(ns) namespace ns { prd::Engine* make(const prd::Weights& w, int isa, const char* name, std::string& error); }
PRD_VARIANT(prd_f32)       // floats, any CPU
#if defined(__aarch64__)
PRD_VARIANT(prd_fp16)      // ARMv8.2 with half precision
#endif

struct paradee { prd::Weights weights; std::unique_ptr<prd::Engine> engine; std::mutex mutex; uint64_t seed = 0; };

namespace {
[[maybe_unused]] int g_force = -1;                                                            // tests: limit the instruction set (see internal.h)

prd::Engine* create(const prd::Weights& w, std::string& error) {
#if defined(__aarch64__)
  const unsigned long a = getauxval(AT_HWCAP), b = getauxval(AT_HWCAP2); int isa = (a & HWCAP_ASIMDDP) ? ((b & HWCAP2_I8MM) ? 2 : 1) : 0; bool half = a & HWCAP_ASIMDHP;
  if (g_force >= 0) { isa = std::min(isa, g_force & 3); half = half && !(g_force & 4); }
  if (half) return prd_fp16::make(w, isa, isa == 2 ? "fp16+i8mm" : isa == 1 ? "fp16+dotprod" : "fp16", error);
  return prd_f32::make(w, isa, isa == 2 ? "f32+i8mm" : isa == 1 ? "f32+dotprod" : "f32", error);
#else
  return prd_f32::make(w, 0, "f32", error);
#endif
}

thread_local std::string g_error;

template <class Open> paradee* load(Open open, int* error) {
  int code = PARADEE_OK; paradee* p = nullptr;
  try {
    auto e = std::make_unique<paradee>(); std::string& why = g_error; why.clear();
    if (!open(e->weights, why)) code = PARADEE_ERR_FILE;
    else { e->engine.reset(create(e->weights, why)); if (e->engine) p = e.release(); else code = PARADEE_ERR_FILE; }
  } catch (const std::bad_alloc&) { code = PARADEE_ERR_MEMORY; }
  if (error) *error = code;
  return p;
}
}  // namespace

void paradee_force_isa(int isa) { g_force = isa; }

int paradee_run(paradee* p, prd::Job job, int32_t* durations) {
  try {
    std::lock_guard<std::mutex> lock(p->mutex);
    job.seed = p->seed; if (durations) job.durations = [&](const int32_t* d, int n, int) { for (int i = 0; i < n; i++) durations[i] = d[i]; return true; };
    return p->engine->run(job) == prd::kDone ? PARADEE_OK : PARADEE_CANCELLED;
  } catch (const std::bad_alloc&) { return PARADEE_ERR_MEMORY; }
}

extern "C" {

paradee* paradee_load(const char* path, int* error) { return load([&](prd::Weights& w, std::string& why) { return path && w.open(path, why); }, error); }
paradee* paradee_load_fd(int fd, int64_t offset, int64_t length, int* error) { return load([&](prd::Weights& w, std::string& why) { return w.open_fd(fd, offset, length, why); }, error); }
void paradee_free(paradee* p) { delete p; }
const char* paradee_load_error(void) { return g_error.c_str(); }
int paradee_voice_count(const paradee* p) { return p ? p->weights.voices() : 0; }
const char* paradee_variant(const paradee* p) { return p ? p->engine->variant() : ""; }
void paradee_set_seed(paradee* p, uint64_t seed) { if (p) { std::lock_guard<std::mutex> lock(p->mutex); p->seed = seed; } }
size_t paradee_scratch_bytes(paradee* p) { if (!p) return 0; std::lock_guard<std::mutex> lock(p->mutex); return p->engine->scratch_bytes(); }
void paradee_trim(paradee* p) { if (p) { std::lock_guard<std::mutex> lock(p->mutex); p->engine->trim(); } }

int paradee_synthesize(paradee* p, const int32_t* ids, int n, int voice, float speed, int32_t* durations, paradee_audio_fn callback, void* user) {
  if (!p || !callback || n < 0 || n > PARADEE_MAX_TOKENS || (n && !ids) || voice < 0 || voice >= p->weights.voices() || !(speed >= 0.1f && speed <= 10.0f)) return PARADEE_ERR_ARGUMENT;
  int32_t padded[PARADEE_MAX_TOKENS + 2]; padded[0] = 0; padded[n + 1] = 0;
  for (int i = 0; i < n; i++) { if (ids[i] < 0 || ids[i] >= prd::kVocabulary) return PARADEE_ERR_ARGUMENT; padded[i + 1] = ids[i]; }
  if (!n) { if (durations) durations[0] = durations[1] = 0; return PARADEE_OK; }
  prd::Job job{}; job.ids = padded; job.n = n + 2; job.voice = voice; job.speed = speed; job.sink = [&](const float* x, int c) { return callback(x, c, user) != 0; };
  return paradee_run(p, std::move(job), durations);
}

}  // extern "C"
