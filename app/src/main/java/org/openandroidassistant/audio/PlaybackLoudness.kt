/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import kotlin.math.log10
import kotlin.math.sqrt

private const val QUIET_DB = -42f
private const val LOUD_DB = -14f

/**
 * How loud speech is at the moment it's heard. Audio is written to the speaker well before it
 * plays, so the loudness is kept by sample frame and read back at the playback position.
 */
class PlaybackLoudness(sampleRate: Int, private val channels: Int = 1) {
  private val window = (sampleRate / 50).coerceAtLeast(1)
  private val levels = ArrayDeque<Float>()
  /** The window number of the first entry in [levels]. */
  private var first = 0L
  private var sum = 0.0
  private var filled = 0

  /** Adds 16-bit little-endian PCM that plays after everything added so far. */
  @Synchronized
  fun append(pcm: ByteArray, from: Int = 0) {
    var i = from
    while (i + 1 < pcm.size) {
      val sample = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort() / 32768.0
      sum += sample * sample
      i += 2
      if (++filled == window * channels) flushWindow()
    }
  }

  /** 0..1 at [frame], counted from the first one added; 0 where nothing plays. Forgets what's before it. */
  @Synchronized
  fun at(frame: Long): Float {
    if (frame < 0) return 0f
    val wanted = frame / window
    while (first < wanted && levels.isNotEmpty()) {
      levels.removeFirst()
      first++
    }
    return if (wanted == first) levels.firstOrNull() ?: 0f else 0f
  }

  @Synchronized
  fun clear() {
    levels.clear()
    first = 0
    sum = 0.0
    filled = 0
  }

  private fun flushWindow() {
    val db = 20 * log10(sqrt(sum / filled).toFloat().coerceAtLeast(1e-6f))
    levels.addLast(((db - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0f, 1f))
    sum = 0.0
    filled = 0
  }
}
