/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import android.content.res.AssetFileDescriptor
import java.io.Closeable

/**
 * What the voice model reads for a piece of text. [ids] has the model's padding token at both ends, so
 * that `ids[i]` lines up with the i-th duration the model returns.
 */
class Phonemes(val ids: IntArray, val words: List<Word>) {
  /** A spoken word: characters [start] until [end] of the input, tokens [firstId] until [endId] of [ids]. */
  data class Word(val start: Int, val end: Int, val firstId: Int, val endId: Int)

  /**
   * This, cut into pieces of at most [max] phonemes (Paradee reads 510): at the last sentence end or
   * pause that fits, else between words. Word positions in the input stay the same.
   */
  fun split(max: Int = MAX_PHONEMES): List<Phonemes> {
    if (ids.size - 2 <= max) return listOf(this)
    val out = ArrayList<Phonemes>()
    val last = ids.size - 1
    var from = 1
    while (from < last) {
      var to = minOf(from + max, last)
      if (to < last) to = cut(from, to, max)
      val piece = words.filter { it.firstId in from until to }.map { it.copy(firstId = it.firstId - from + 1, endId = minOf(it.endId, to) - from + 1) }
      out += Phonemes(intArrayOf(0) + ids.copyOfRange(from, to) + 0, piece)
      from = if (to < last && ids[to] == SPACE) to + 1 else to
    }
    return out
  }

  private fun cut(from: Int, to: Int, max: Int): Int {
    for (i in to downTo from + max / 2) if (ids[i] == SPACE && ids[i - 1] in PAUSES) return i
    for (i in to downTo from + 1) if (ids[i] == SPACE) return i
    return to
  }

  companion object {
    const val MAX_PHONEMES = 510
    /** Ids of the space and of ; : , . ! ? — … in Paradee's vocabulary. */
    private const val SPACE = 16
    private val PAUSES = setOf(1, 2, 3, 4, 5, 6, 9, 10)

    /** Reads the array that native code returns: the number of ids, the ids, and four numbers for each word. */
    internal fun of(result: IntArray): Phonemes {
      val count = result[0]
      val words = ArrayList<Word>((result.size - 1 - count) / 4)
      for (i in 1 + count until result.size step 4) words += Word(result[i], result[i + 1], result[i + 2], result[i + 3])
      return Phonemes(result.copyOfRange(1, 1 + count), words)
    }
  }
}

/**
 * English text to the phonemes of the Paradee voice model, the way misaki and spaCy (which made the
 * voice's training data) do it. The work is done in native code (libparadee.so, src/main/cpp/paradee),
 * as it is about a hundred times slower in an app that Android runs in its interpreter. The data file is
 * mapped from an uncompressed asset, which may be closed once this is constructed.
 */
class EnglishPhonemizer internal constructor(fd: Int, offset: Long, length: Long) : Closeable {
  constructor(data: AssetFileDescriptor) : this(data.parcelFileDescriptor.fd, data.startOffset, data.length)

  private var handle = nativeLoad(fd, offset, length)

  @Synchronized
  fun phonemize(text: String, british: Boolean = false): Phonemes {
    check(handle != 0L) { "closed" }
    return Phonemes.of(checkNotNull(nativePhonemize(handle, text, british)) { "no phonemes" })
  }

  @Synchronized
  override fun close() {
    if (handle != 0L) nativeFree(handle)
    handle = 0L
  }

  private companion object {
    init {
      System.loadLibrary("paradee")
    }

    @JvmStatic external fun nativeLoad(fd: Int, offset: Long, length: Long): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativePhonemize(handle: Long, text: String, british: Boolean): IntArray?
  }
}
