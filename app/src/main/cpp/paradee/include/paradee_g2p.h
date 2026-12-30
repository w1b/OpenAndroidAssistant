/* SPDX-License-Identifier: AGPL-3.0-or-later
 * English text to the phoneme ids that the Paradee voices read, with the place of every word. */
#ifndef PARADEE_G2P_H
#define PARADEE_G2P_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif

typedef struct paradee_g2p paradee_g2p;

/* Characters start until end of the text (UTF-16 units), ids first_id until end_id of the result. */
typedef struct { int32_t start, end, first_id, end_id; } paradee_word;

/* ids has the model's pad (0) at both ends, so ids[i] goes with the i-th duration of paradee_synthesize. */
typedef struct { const int32_t* ids; int32_t id_count; const paradee_word* words; int32_t word_count; } paradee_phonemes;

/* The data file (assets/g2p-en.bin) is mapped; the descriptor may be closed afterwards. On failure *error (may be NULL) is set to a
 * PARADEE_ERR_* code of paradee_tts.h and NULL returned. */
paradee_g2p* paradee_g2p_load(const char* path, int* error);
paradee_g2p* paradee_g2p_load_fd(int fd, int64_t offset, int64_t length, int* error);
void paradee_g2p_free(paradee_g2p*);

/* text: any UTF-16, need not be well formed. british: 0 American, 1 British. Free the result with paradee_phonemes_free. Several
 * threads may use one paradee_g2p at the same time. NULL on failure, with *error set. */
const paradee_phonemes* paradee_phonemize(const paradee_g2p*, const uint16_t* text, int32_t length, int british, int* error);
void paradee_phonemes_free(const paradee_phonemes*);

#ifdef __cplusplus
}
#endif
#endif
