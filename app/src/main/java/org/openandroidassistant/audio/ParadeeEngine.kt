/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import android.content.res.AssetFileDescriptor
import java.io.Closeable

/**
 * Paradee-8M v1.3 in native code (libparadee.so): phoneme ids in, 24 kHz mono speech out, about 200 times
 * faster than real time on one core. [weights] are mapped from an uncompressed asset, which may be
 * closed once this is constructed. Calls block, one at a time.
 */
class ParadeeEngine(weights: AssetFileDescriptor) : Closeable {
  private var handle = nativeLoad(weights.parcelFileDescriptor.fd, weights.startOffset, weights.length)

  /** Which kernels this phone runs, for the log. */
  val variant: String
    get() = nativeVariant(handle)

  /**
   * 16-bit little-endian PCM for [ids], phoneme ids without the pads at the ends, at most
   * [Phonemes.MAX_PHONEMES]. [gain] makes it louder; peaks bend instead of clipping.
   */
  @Synchronized
  fun speak(ids: IntArray, voice: Int, speed: Float, gain: Float): ByteArray {
    check(handle != 0L) { "closed" }
    return nativeSpeak(handle, ids, voice, speed, gain)
  }

  @Synchronized
  override fun close() {
    if (handle != 0L) nativeFree(handle)
    handle = 0L
  }

  companion object {
    const val SAMPLE_RATE = 24_000

    init {
      System.loadLibrary("paradee")
    }

    @JvmStatic private external fun nativeLoad(fd: Int, offset: Long, length: Long): Long
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeVariant(handle: Long): String
    @JvmStatic private external fun nativeSpeak(handle: Long, ids: IntArray, voice: Int, speed: Float, gain: Float): ByteArray
  }
}
