/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveWordsTest {
  private fun String.w() = split(" ")

  @Test
  fun newWordsAreNewAndTheRestStay() {
    assertEquals(listOf(0, 1, null), LiveWords.continues("send a".w(), "send a message".w()))
    assertEquals(listOf(null), LiveWords.continues(emptyList(), listOf("send")))
  }

  @Test
  fun aCorrectedWordTakesTheOldOnesPlace() {
    assertEquals(listOf(0, 1, 2, null), LiveWords.continues("the won from".w(), "the one from work".w()))
  }

  @Test
  fun aWordSplittingInTwoDoesntDisturbItsNeighbors() {
    assertEquals(listOf(0, 1, null, 2), LiveWords.continues("im gunna go".w(), "im going to go".w()))
  }

  @Test
  fun capitalsAndPunctuationArentACorrection() {
    val words = LiveWords()
    words.update("from work".w()) { LiveWords.Place(it * 100f, 0f, 0) }
    repeat(120) { words.step(0.016f) }
    val work = words.words[1]
    words.update("From work, not".w()) { LiveWords.Place(it * 100f, 0f, 0) }
    assertSame(work, words.words[1])
    assertEquals("work,", work.text)
    assertTrue("popped again", work.grown > 0.95f)
    assertEquals(0f, words.words[2].grown)
  }

  @Test
  fun glidesWhenLinesRewrapAndThenRests() {
    val words = LiveWords()
    words.update(listOf("one")) { LiveWords.Place(0f, 0f, 0) }
    repeat(120) { words.step(0.016f) }
    assertFalse(words.step(0.016f))
    words.update(listOf("one")) { LiveWords.Place(-80f, -40f, 0) }
    assertTrue(words.step(0.016f))
    assertTrue("jumped to ${words.words[0].x}", words.words[0].x in -60f..-5f)
    repeat(120) { words.step(0.016f) }
    assertEquals(-80f, words.words[0].x, 0.5f)
    assertFalse(words.step(0.016f))
  }

  @Test
  fun aWordThatWrapsPopsUpOnItsNewLine() {
    val words = LiveWords()
    words.update("from work not".w()) { LiveWords.Place(it * 100f, -20f, 0) }
    repeat(120) { words.step(0.016f) }
    // The first word's line moves up; the other two start a new one under it.
    words.update("from work not".w()) { if (it == 0) LiveWords.Place(0f, -60f, 0) else LiveWords.Place(it * 60f, -20f, 1) }
    assertEquals("glides", -20f, words.words[0].y)
    assertEquals(60f, words.words[1].x)
    assertEquals(0f, words.words[1].grown)
  }

  @Test
  fun aLongTranscriptScrollsWithoutEverythingPopping() {
    val words = LiveWords()
    words.update("a b c".w()) { LiveWords.Place(0f, it * 30f - 90f, it) }
    repeat(120) { words.step(0.016f) }
    // The first line is gone, and the rest moved up one.
    words.update("b c d".w()) { LiveWords.Place(0f, it * 30f - 90f, it) }
    assertTrue(words.words[0].grown > 0.9f && words.words[1].grown > 0.9f)
    assertEquals(0f, words.words[2].grown)
  }
}
