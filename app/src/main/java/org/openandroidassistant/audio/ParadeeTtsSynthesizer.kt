/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "ParadeeTts"

/** One of Paradee's English voices. [gain] brings the voices, recorded at different levels, to the same loudness. */
data class ParadeeVoice(val index: Int, val british: Boolean, val label: String, val gain: Float)

/** The voices in assets/paradee.prd by the name kept in settings. */
val PARADEE_VOICES =
  linkedMapOf(
    "Heart" to ParadeeVoice(0, british = false, "Heart, American", 1.9f),
    "Puck" to ParadeeVoice(2, british = false, "Puck, American", 1.3f),
    "Isabella" to ParadeeVoice(1, british = true, "Isabella, British", 1.25f),
    "Fable" to ParadeeVoice(3, british = true, "Fable, British", 2.1f),
  )

/**
 * The app's own voice: Paradee-8M v1.3, which comes with the app and runs in [ParadeeEngine]. It speaks
 * English only. Both of its files are mapped from the APK, so a loaded voice takes little memory.
 */
@Singleton
class ParadeeTtsSynthesizer
@Inject
constructor(@ApplicationContext private val context: Context, private val normalizer: SpeechNormalizer) {
  private class Loaded(val engine: ParadeeEngine, val phonemizer: EnglishPhonemizer)

  private val mutex = Mutex()
  private var loaded: Loaded? = null

  /** Null if [text] has nothing this voice can say, such as text in another script. */
  suspend fun synthesize(text: String, voice: String, speed: Float): Pcm16Audio? =
    withContext(Dispatchers.Default) {
      mutex.withLock {
        runCatching {
            val (engine, phonemizer) = (loaded ?: load().also { loaded = it }).let { it.engine to it.phonemizer }
            val v = PARADEE_VOICES[voice] ?: PARADEE_VOICES.values.first()
            val started = SystemClock.elapsedRealtimeNanos()
            // Without a final mark the voice breaks off the last word.
            val phonemes = phonemizer.phonemize(if (text.trimEnd().lastOrNull()?.isLetterOrDigit() == true) "${text.trimEnd()}." else text, v.british)
            if (phonemes.words.isEmpty()) return@runCatching null
            val phonemized = SystemClock.elapsedRealtimeNanos()
            val out = ByteArrayOutputStream()
            for (part in phonemes.split()) out.write(engine.speak(part.ids.copyOfRange(1, part.ids.size - 1), v.index, speed, v.gain))
            Log.d(TAG, "phonemes_us=${(phonemized - started) / 1000} audio_us=${(SystemClock.elapsedRealtimeNanos() - phonemized) / 1000}")
            Pcm16Audio(bytes = out.toByteArray(), sampleRate = ParadeeEngine.SAMPLE_RATE)
          }
          .onFailure { error ->
            Log.e(TAG, "Paradee synthesis failed; using Android TTS", error)
            release()
          }
          .getOrNull()
      }
    }

  /** Loads the voice and runs its text rules once, so the first reply doesn't wait for that. */
  suspend fun prewarm(): Boolean =
    withContext(Dispatchers.Default) {
      mutex.withLock {
        runCatching {
            val started = SystemClock.elapsedRealtime()
            val voice = loaded ?: load().also { loaded = it }
            voice.phonemizer.phonemize(normalizer.normalize("Yapster's 1st \$5 at 3:30 PM, 72°F.", "en-US"))
            Log.i(TAG, "Ready in ${SystemClock.elapsedRealtime() - started} ms (${voice.engine.variant})")
            true
          }
          .onFailure { error ->
            Log.e(TAG, "Paradee prewarm failed", error)
            release()
          }
          .getOrDefault(false)
      }
    }

  suspend fun releaseIfLoaded() = mutex.withLock { release() }

  private fun release() {
    loaded?.engine?.close()
    loaded?.phonemizer?.close()
    loaded = null
  }

  private fun load(): Loaded {
    val engine = context.assets.openFd("paradee.prd").use(::ParadeeEngine)
    return Loaded(engine, runCatching { context.assets.openFd("g2p-en.bin").use(::EnglishPhonemizer) }.onFailure { engine.close() }.getOrThrow())
  }
}
