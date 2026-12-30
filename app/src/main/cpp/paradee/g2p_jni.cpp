// SPDX-License-Identifier: AGPL-3.0-or-later
// JNI for EnglishPhonemizer.kt. A result crosses as one IntArray: the number of ids, the ids, then four numbers for each word.
#include "include/paradee_g2p.h"
#include <algorithm>
#include <jni.h>
#include <memory>
#include <vector>

extern "C" {
JNIEXPORT jlong JNICALL Java_org_openandroidassistant_audio_EnglishPhonemizer_nativeLoad(JNIEnv* env, jclass, jint fd, jlong offset, jlong length) {
  paradee_g2p* g = paradee_g2p_load_fd(fd, offset, length, nullptr); if (!g) env->ThrowNew(env->FindClass("java/io/IOException"), "not a phonemizer data file of this version"); return (jlong)g;
}
JNIEXPORT void JNICALL Java_org_openandroidassistant_audio_EnglishPhonemizer_nativeFree(JNIEnv*, jclass, jlong g) { paradee_g2p_free((paradee_g2p*)g); }

// Null if the voice's language is not in the file or memory ran out.
JNIEXPORT jintArray JNICALL Java_org_openandroidassistant_audio_EnglishPhonemizer_nativePhonemize(JNIEnv* env, jclass, jlong g, jstring text, jboolean british) {
  const jsize n = env->GetStringLength(text); const std::unique_ptr<jchar[]> s(new (std::nothrow) jchar[size_t(n) + 1]); if (!s) return nullptr;
  env->GetStringRegion(text, 0, n, s.get());
  const std::unique_ptr<const paradee_phonemes, void (*)(const paradee_phonemes*)> p(paradee_phonemize((const paradee_g2p*)g, s.get(), n, british, nullptr), paradee_phonemes_free); if (!p) return nullptr;
  static_assert(sizeof(paradee_word) == 4 * sizeof(jint)); const jint count = p->id_count, words = 4 * p->word_count; const jintArray out = env->NewIntArray(1 + count + words); if (!out) return nullptr;
  env->SetIntArrayRegion(out, 0, 1, &count); env->SetIntArrayRegion(out, 1, count, p->ids); if (words) env->SetIntArrayRegion(out, 1 + count, words, (const jint*)p->words);
  return out;
}
}
