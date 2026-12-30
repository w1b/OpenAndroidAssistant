/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import android.content.Context
import android.system.Os
import java.io.File

/**
 * libomni.so (src/main/cpp): one model with one conversation. Everything blocks, belongs on one thread except
 * [setCancelled], and throws [IllegalStateException] when it fails.
 */
internal object OmniNative {
  /** The library reads its settings once, so in one process only the first [engine]'s count. */
  fun loadLibrary(context: Context, engine: Engine) {
    // Compiled shaders are kept where Android clears them with every app update.
    Os.setenv("GGML_VK_CACHE_DIR", File(context.codeCacheDir, "omni").apply { mkdirs() }.path, true)
    for ((name, value) in engine.environment) Os.setenv(name, value, true)
    System.loadLibrary("omni")
  }

  external fun load(path: String, gpu: Boolean, contextTokens: Int): Long

  /** Adds the audio encoder, for [hear]. */
  external fun loadEars(handle: Long, path: String, gpu: Boolean)

  external fun free(handle: Long)

  /** [special]: the model's own markers in [text] become their tokens; otherwise they stay plain text. */
  external fun tokenize(handle: Long, text: ByteArray, special: Boolean): IntArray

  /** The token's UTF-8 bytes, which can stop in the middle of a character. */
  external fun piece(handle: Long, token: Int): ByteArray

  external fun isEnd(handle: Long, token: Int): Boolean

  /** Appends [tokens]. With [sample] the model then picks the [next] one. False when cancelled on the way. */
  external fun read(handle: Long, tokens: IntArray, sample: Boolean): Boolean

  /** Appends 16 kHz mono speech. False when cancelled on the way. */
  external fun hear(handle: Long, samples: FloatArray): Boolean

  /** The token picked last, which isn't part of the conversation until [step] reads it. */
  external fun next(handle: Long): Int

  /**
   * Reads [next] and returns what the model picks after it. A [wide] step also reads up to 7 guessed tokens, in less
   * than twice the time, and returns the part of [guess] the model agrees with, then one token of its own. A wrong
   * guess changes nothing. Switching between narrow and wide steps takes extra time, so do it rarely.
   */
  external fun step(handle: Long, guess: IntArray, wide: Boolean): IntArray

  /** Tokens in the conversation. */
  external fun position(handle: Long): Int

  external fun setCancelled(handle: Long, cancelled: Boolean)

  /** Remembers this point of the conversation for [rewind]. */
  external fun mark(handle: Long)

  external fun rewind(handle: Long)

  external fun clear(handle: Long)

  external fun save(handle: Long, path: String): Boolean

  /** Replaces the conversation with a saved one. False, leaving it empty, when the file doesn't fit this model. */
  external fun restore(handle: Long, path: String): Boolean
}
