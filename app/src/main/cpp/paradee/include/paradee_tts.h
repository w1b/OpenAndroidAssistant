/* SPDX-License-Identifier: AGPL-3.0-or-later
 * Paradee-8M v1.3 text to speech without ONNX Runtime: phoneme ids in, 24 kHz audio out, piece by piece. */
#ifndef PARADEE_TTS_H
#define PARADEE_TTS_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

#define PARADEE_SAMPLE_RATE 24000
#define PARADEE_MAX_TOKENS 510      /* per call, without the two pads */
#define PARADEE_FRAME_SAMPLES 600   /* durations are counted in these */

enum {
  PARADEE_OK = 0,
  PARADEE_CANCELLED = 1,            /* the callback returned 0 */
  PARADEE_ERR_FILE = -1,            /* the weights could not be read or do not fit this version */
  PARADEE_ERR_ARGUMENT = -2,
  PARADEE_ERR_MEMORY = -3
};

typedef struct paradee paradee;

/* Weights are mapped, not copied, on ARM with dotprod or i8mm. The fd variant suits an uncompressed asset inside an APK; the
 * descriptor may be closed afterwards. On failure *error (may be NULL) is set and NULL returned. */
paradee* paradee_load(const char* path, int* error);
paradee* paradee_load_fd(int fd, int64_t offset, int64_t length, int* error);
void paradee_free(paradee*);
const char* paradee_load_error(void);            /* why the last load on this thread failed */

int paradee_voice_count(const paradee*);        /* order of `voices` in the model's config.json: 0 af_heart, 1 bf_isabella, 2 am_puck, 3 bm_fable */
const char* paradee_variant(const paradee*);    /* which kernels run, e.g. "fp16+i8mm" */

/* Receives the next n samples (float, nominally within -1..1; not clipped). The pointer is only valid during the call. Return 0 to stop. */
typedef int (*paradee_audio_fn)(const float* pcm, int n, void* user);

/* ids: 0..510 phoneme ids of the model's vocabulary, WITHOUT the pad at each end. speed: 1 is normal, 2 twice as fast (0.1 to 10).
 * durations: NULL, or room for n + 2 numbers: frames of 600 samples for the leading pad, every id, and the trailing pad. They are
 * complete before the first audio callback, and their sum times 600 is exactly the length of the audio.
 * An empty input gives no audio and PARADEE_OK. Runs on the calling thread. One engine serves one call at a time (a second caller
 * waits). To cancel from another thread, set a flag that the callback reads. The callback must not call back into the same engine. */
int paradee_synthesize(paradee*, const int32_t* ids, int n, int voice, float speed, int32_t* durations, paradee_audio_fn callback, void* user);

/* The noise in speech is random but repeatable: the same seed and input give the same samples. Default 0. */
void paradee_set_seed(paradee*, uint64_t seed);
/* Working memory now held, and a way to hand it back after an unusually long sentence. It is allocated again when needed. */
size_t paradee_scratch_bytes(paradee*);
void paradee_trim(paradee*);

#ifdef __cplusplus
}
#endif
#endif
