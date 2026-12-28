/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.overlay

import kotlin.math.abs
import kotlin.math.exp

/**
 * The live transcript as words that move on their own: new ones pop in, corrected ones pop again
 * where they stand, and all of them glide to their place when the lines rewrap.
 *
 * Places are the middle of a word, in pixels: across from the middle of the screen, and up
 * (negative) from the bottom line of the text.
 */
internal class LiveWords(private val calm: Boolean = false) {
  class Word(var text: String) {
    var x = 0f
    var y = 0f
    var toX = 0f
    var toY = 0f
    var line = 0
    var placed = false
    /** 0 just arrived, 1 settled; goes a little over on the way. */
    var grown = 0f
    var speed = 0f
  }

  var words: List<Word> = emptyList()
    private set

  class Place(val x: Float, val y: Float, val line: Int)

  /**
   * [place] tells where each word goes, by index. Words glide along their line, and lines move up
   * together; a word that wraps to another line pops up there instead of crossing the others.
   */
  fun update(texts: List<String>, place: (Int) -> Place) {
    val old = words
    val from = continues(old.map { it.text }, texts)
    val scrolled = from.withIndex().firstOrNull { (_, o) -> o != null && old[o].placed }?.let { (i, o) -> place(i).line - old[o!!].line } ?: 0
    words =
      texts.mapIndexed { i, text ->
        val word = from[i]?.let(old::get) ?: Word(text)
        if (!same(word.text, text)) word.grown = minOf(word.grown, 0.45f)
        word.text = text
        val to = place(i)
        val wrapped = word.placed && to.line != word.line + scrolled
        if (wrapped) word.grown = 0f
        word.toX = to.x
        word.toY = to.y
        word.line = to.line
        if (!word.placed || wrapped || calm) {
          word.x = to.x
          word.y = to.y
          word.placed = true
        }
        if (calm) word.grown = 1f
        word
      }
  }

  /** Moves everything along. False once nothing moves any more. */
  fun step(seconds: Float): Boolean {
    val dt = seconds.coerceAtMost(0.04f)
    val glide = 1 - exp(-dt * 18f)
    var moving = false
    for (w in words) {
      w.x += (w.toX - w.x) * glide
      w.y += (w.toY - w.y) * glide
      repeat(2) {
        w.speed += ((1 - w.grown) * 520f - w.speed * 26f) * dt / 2
        w.grown += w.speed * dt / 2
      }
      if (abs(w.toX - w.x) > 0.3f || abs(w.toY - w.y) > 0.3f || abs(1 - w.grown) > 0.004f || abs(w.speed) > 0.02f) moving = true
    }
    return moving
  }

  companion object {
    private fun key(word: String) = word.lowercase().filter { it.isLetterOrDigit() }

    /** The same word, give or take capitals and punctuation, which the recognizer keeps changing. */
    fun same(a: String, b: String) = key(a) == key(b)

    /**
     * For each new word, the old one it carries on from, or null if it's new. Words that stayed are
     * matched first (longest common subsequence); what changed between two of them pairs up in order.
     */
    fun continues(old: List<String>, new: List<String>): List<Int?> {
      val a = old.map(::key)
      val b = new.map(::key)
      val length = Array(a.size + 1) { IntArray(b.size + 1) }
      for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
        length[i][j] = if (a[i] == b[j]) length[i + 1][j + 1] + 1 else maxOf(length[i + 1][j], length[i][j + 1])
      }
      val out = arrayOfNulls<Int>(b.size)
      var i = 0
      var j = 0
      var gapI = 0
      var gapJ = 0
      fun pairGap() {
        while (gapI < i && gapJ < j) out[gapJ++] = gapI++
      }
      while (i < a.size && j < b.size) {
        when {
          a[i] == b[j] -> {
            pairGap()
            out[j++] = i++
            gapI = i
            gapJ = j
          }
          length[i + 1][j] >= length[i][j + 1] -> i++
          else -> j++
        }
      }
      i = a.size
      j = b.size
      pairGap()
      return out.toList()
    }
  }
}
