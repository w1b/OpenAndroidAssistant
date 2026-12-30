// SPDX-License-Identifier: AGPL-3.0-or-later
// JNI for ParadeeEngine.kt. Everything that touches every sample happens here: debug builds interpret their Kotlin.
#include "include/paradee_tts.h"
#include "src/stretch.h"
#include <algorithm>
#include <cmath>
#include <jni.h>
#include <new>
#include <string>
#include <vector>

namespace {

// Rounded to whole 25 ms frames, the model's own fast speech swallows short sounds. Up to kFastest it stays clear; the rest is made by
// playing the result faster. Asked for 1.3, the model really speaks about 1.23 times as fast.
constexpr float kFastest = 1.3f, kEffect = 0.75f;
constexpr float kKnee = 0.8f;                                                  // above this, peaks bend instead of clipping

std::vector<float> speak(paradee* e, const jint* ids, int n, int voice, float speed, int& code) {
  std::vector<float> x; x.reserve(size_t(n) * 2400);
  const float own = std::min(speed, kFastest);
  code = paradee_synthesize(e, ids, n, voice, own, nullptr, [](const float* p, int k, void* u) { auto& x = *(std::vector<float>*)u; x.insert(x.end(), p, p + k); return 1; }, &x);
  return code == PARADEE_OK && speed > 1 ? prd::stretch(x, speed / (1 + (own - 1) * kEffect)) : x;
}

jshort sample(float x) {
  const float a = std::fabs(x); if (a > kKnee) x = std::copysign(kKnee + (1 - kKnee) * std::tanh((a - kKnee) / (1 - kKnee)), x);
  return jshort(std::lround(x * 32767.0f));
}

void raise(JNIEnv* env, const char* type, const char* message) { if (!env->ExceptionCheck()) if (jclass c = env->FindClass(type)) env->ThrowNew(c, message); }

}  // namespace

extern "C" {
JNIEXPORT jlong JNICALL Java_org_openandroidassistant_audio_ParadeeEngine_nativeLoad(JNIEnv* env, jclass, jint fd, jlong offset, jlong length) {
  paradee* e = paradee_load_fd(fd, offset, length, nullptr);
  if (!e) raise(env, "java/io/IOException", paradee_load_error());
  return (jlong)e;
}
JNIEXPORT void JNICALL Java_org_openandroidassistant_audio_ParadeeEngine_nativeFree(JNIEnv*, jclass, jlong e) { paradee_free((paradee*)e); }
JNIEXPORT jstring JNICALL Java_org_openandroidassistant_audio_ParadeeEngine_nativeVariant(JNIEnv* env, jclass, jlong e) { return env->NewStringUTF(paradee_variant((paradee*)e)); }

// 16-bit little-endian PCM for the ids, which come without the pads.
JNIEXPORT jbyteArray JNICALL Java_org_openandroidassistant_audio_ParadeeEngine_nativeSpeak(JNIEnv* env, jclass, jlong e, jintArray ids, jint voice, jfloat speed, jfloat gain) {
  const jsize n = env->GetArrayLength(ids); jint in[PARADEE_MAX_TOKENS]; int code = PARADEE_ERR_ARGUMENT;
  try {
    std::vector<float> x;
    if (n <= PARADEE_MAX_TOKENS && speed >= 0.1f && speed <= 10) { env->GetIntArrayRegion(ids, 0, n, in); x = speak((paradee*)e, in, n, voice, speed, code); }
    if (code != PARADEE_OK) { raise(env, "java/lang/IllegalStateException", ("Paradee failed with code " + std::to_string(code)).c_str()); return nullptr; }
    std::vector<jshort> pcm(x.size()); std::transform(x.begin(), x.end(), pcm.begin(), [&](float s) { return sample(s * gain); });
    const jbyteArray out = env->NewByteArray(jsize(pcm.size() * 2)); if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, jsize(pcm.size() * 2), (const jbyte*)pcm.data());
    return out;
  } catch (const std::bad_alloc&) { raise(env, "java/lang/OutOfMemoryError", "Paradee"); return nullptr; }
}
}
