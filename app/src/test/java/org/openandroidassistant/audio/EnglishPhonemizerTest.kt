/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phonemizer itself is native code; app/src/main/cpp/paradee/tests/run.sh checks it. */
class EnglishPhonemizerTest {

  @Test
  fun readsTheArrayFromNativeCode() {
    val p = Phonemes.of(intArrayOf(5, 0, 50, 51, 52, 0, 0, 2, 1, 3, 3, 6, 3, 4))
    assertArrayEquals(intArrayOf(0, 50, 51, 52, 0), p.ids)
    assertEquals(listOf(Phonemes.Word(0, 2, 1, 3), Phonemes.Word(3, 6, 3, 4)), p.words)
    assertTrue(Phonemes.of(intArrayOf(2, 0, 0)).words.isEmpty())
  }

  @Test
  fun splitsLongTextAtPauses() {
    // 100 sentences of two words, five and four phonemes long, with a full stop (4) and spaces (16).
    val sentence = List(5) { 50 } + 16 + List(4) { 60 } + 4
    val ids = listOf(0) + List(100) { sentence }.reduce { a, b -> a + 16 + b } + 0
    val words = List(100) { i -> listOf(Phonemes.Word(i * 11, i * 11 + 5, i * 12 + 1, i * 12 + 6), Phonemes.Word(i * 11 + 6, i * 11 + 10, i * 12 + 7, i * 12 + 11)) }.flatten()
    val pieces = Phonemes(ids.toIntArray(), words).split()
    assertEquals(3, pieces.size)
    assertEquals(words.map { it.start to it.end }, pieces.flatMap { p -> p.words.map { it.start to it.end } })
    for (p in pieces) {
      assertTrue(p.ids.size <= Phonemes.MAX_PHONEMES + 2)
      assertEquals(listOf(0, 4, 0), listOf(p.ids.first(), p.ids[p.ids.size - 2], p.ids.last()))
      for (w in p.words) assertTrue(p.ids.slice(w.firstId until w.endId).all { it == 50 || it == 60 })
    }
  }

  @Test
  fun splitsEvenWithoutSpaces() {
    val pieces = Phonemes(intArrayOf(0) + IntArray(1200) { 50 } + 0, listOf(Phonemes.Word(0, 1200, 1, 1201))).split()
    assertEquals(listOf(512, 512, 182), pieces.map { it.ids.size })
    assertEquals(1, Phonemes(intArrayOf(0, 50, 0), emptyList()).split().size)
  }
}
