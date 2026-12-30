/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

/** Text made ready for speech that knows which characters of the original each part stands for. */
class SpokenText internal constructor(val text: String, private val from: IntArray, private val to: IntArray) {
  /** The characters of the original that [start] until [end] of [text] were made from, as start and end. */
  fun source(start: Int, end: Int): Pair<Int, Int> {
    if (start >= end || text.isEmpty()) return 0 to 0
    var a = Int.MAX_VALUE
    var b = 0
    for (i in start until minOf(end, text.length)) {
      a = minOf(a, from[i])
      b = maxOf(b, to[i])
    }
    return a to b
  }
}

/** Text being rewritten rule by rule. Whatever replaces a match stands for all of the match's characters. */
internal class Rewriter(var text: String) {
  private var from = IntArray(text.length) { it }
  private var to = IntArray(text.length) { it + 1 }

  /** Replaces every match of [regex]; [spoken] returns null to leave a match alone. */
  inline fun replace(regex: Regex, spoken: (MatchResult) -> String?) {
    var m = regex.find(text) ?: return
    var edit: Edit? = null
    while (true) {
      val said = spoken(m)
      if (said != null && said != m.value) edit = (edit ?: Edit()).also { it.put(m.range.first, m.range.last + 1, said) }
      m = m.next() ?: break
    }
    edit?.finish()
  }

  /** Up to 80 characters before or after a match, for rules that depend on what is around it. */
  fun before(m: MatchResult): String = text.substring(maxOf(0, m.range.first - 80), m.range.first)

  fun after(m: MatchResult): String = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 81))

  fun replace(regex: Regex, spoken: String) = replace(regex) { spoken }

  fun trim() {
    val a = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    val b = text.indexOfLast { !it.isWhitespace() } + 1
    text = if (b > a) text.substring(a, b) else ""
    from = from.copyOfRange(a, a + text.length)
    to = to.copyOfRange(a, a + text.length)
  }

  fun result() = SpokenText(text, from, to)

  /** One pass over the text: pieces that stay are copied with their origins. */
  internal inner class Edit {
    private val out = StringBuilder(text.length + 32)
    private var newFrom = IntArray(text.length + 32)
    private var newTo = IntArray(text.length + 32)
    private var done = 0

    fun put(start: Int, end: Int, said: String) {
      keep(start)
      grow(said.length)
      val same = text.indexOf(said, start) // markup taken off: what stays keeps its own place
      if (said.isNotEmpty() && same >= start && same + said.length <= end) {
        from.copyInto(newFrom, out.length, same, same + said.length)
        to.copyInto(newTo, out.length, same, same + said.length)
        out.append(said)
        done = end
        return
      }
      var a = from.getOrElse(start) { to.lastOrNull() ?: 0 }
      var b = a
      for (i in start until end) {
        a = minOf(a, from[i])
        b = maxOf(b, to[i])
      }
      for (i in said.indices) {
        newFrom[out.length + i] = a
        newTo[out.length + i] = b
      }
      out.append(said)
      done = end
    }

    fun finish() {
      keep(text.length)
      text = out.toString()
      from = newFrom.copyOf(text.length)
      to = newTo.copyOf(text.length)
    }

    private fun keep(until: Int) {
      grow(until - done)
      from.copyInto(newFrom, out.length, done, until)
      to.copyInto(newTo, out.length, done, until)
      out.append(text, done, until)
      done = until
    }

    private fun grow(n: Int) {
      if (out.length + n <= newFrom.size) return
      newFrom = newFrom.copyOf(2 * (out.length + n))
      newTo = newTo.copyOf(2 * (out.length + n))
    }
  }
}
