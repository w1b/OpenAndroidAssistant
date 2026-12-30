/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic speech normalization: numerals, currency, units, abbreviations →
 * speakable form; strip anything unspeakable. Rule sets are per-locale with plain pass-through
 * as the fallback — never wrong-language expansions.
 */
@Singleton
class SpeechNormalizer @Inject constructor() {

  fun normalize(text: String, locale: String): String = speak(text, locale).text

  /** Like [normalize], and also tells which characters of [text] each spoken word stands for. */
  fun speak(text: String, locale: String): SpokenText {
    // Order matters: strip structure (markdown) first, then apply locale rules that turn symbols
    // like ° % $ into words, then strip any *remaining* unspeakables (emoji, stray symbols).
    // Stripping symbols before the rules would delete the very characters the rules consume.
    val t = Rewriter(text)
    val language = locale.lowercase().substringBefore('-')
    if (language == "en") {
      Markdown.strip(t)
      EnglishSpeech.apply(t, monthFirst = locale.substringAfter('-', "US").uppercase() in MONTH_FIRST)
    } else {
      t.replace(FENCE, " ")
      t.replace(MARKUP, " ")
      t.replace(LINK, " ")
    }
    if (t.text.any { it.code > 127 }) t.replace(UNSPEAKABLE, " ")
    t.replace(SPACES, " ")
    if (t.text.none { it.isLetterOrDigit() }) t.replace(ANY, "") // a line of dashes or bare punctuation
    t.trim()
    return t.result()
  }

  private companion object {
    val FENCE = Regex("```[\\s\\S]*?```")
    val MARKUP = Regex("[*_#`~\\[\\]<>|]")
    val LINK = Regex("https?://\\S+")
    val UNSPEAKABLE = Regex("[\\p{So}\\p{Cn}\\p{Co}\\p{Cs}\\x{1F3FB}-\\x{1F3FF}\\x{FE0F}\\x{200D}]+")
    val ANY = Regex("[\\s\\S]+")
    val SPACES = Regex("\\s{2,}|[^\\S ]")
    /** Regions that write 3/4 for the fourth of March. */
    val MONTH_FIRST = setOf("US", "PH", "PR", "GU")
  }
}

/** Takes the markup out of Markdown and leaves the words, with a stop where a line ended without one. */
private object Markdown {
  private val FENCE = Regex("```[\\s\\S]*?(?:```|$)")
  private val LINK = Regex("!?\\[([^\\]\\n]*)\\]\\([^)\\s]*(?:\\s+\"[^\"]*\")?\\)")
  private val LINE_START = Regex("(?m)^[ \\t]*(?:>[ \\t]*)*(?:#{1,6}[ \\t]+|[-*+•‣◦][ \\t]+(?:\\[[ xX]\\][ \\t]+)?)?")
  private val RULE = Regex("(?m)^[ \\t]*[-*_][-*_ \\t]{2,}$|^[ \\t|:-]*--[ \\t|:-]*$")
  private val EMPHASIS = Regex("\\*{1,3}(?=\\S)([^*\\n]+?)(?<=\\S)\\*{1,3}|(?<!\\w)_{1,3}(?=\\S)([^_\\n]+?)(?<=\\S)_{1,3}(?!\\w)|~~([^~\\n]+)~~|`+([^`\\n]+)`+")
  private val EDGE = Regex("(?m)^[ \\t]*\\|[ \\t|]*|[ \\t]*\\|[ \\t|]*$")
  private val CELL = Regex("[ \\t]*\\|[ \\t|]*")
  private val TAG = Regex("</?(?:[a-z][a-z0-9]*)(?:\\s[^<>]*)?/?>", RegexOption.IGNORE_CASE)
  private val ESCAPE = Regex("\\\\([\\\\`*_{}\\[\\]()#+.!|>~-])")
  private val LINE_END = Regex("([^\\s.,:;!?…—])[ \\t]*\\n\\s*(?=\\S)")
  private val BREAK = Regex("\\s*\\n\\s*")

  private val ENTITY = Regex("&(?:#(\\d{2,6})|#x([0-9a-fA-F]{2,5})|([a-z]{2,6}));")
  private val ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "times" to "×", "deg" to "°", "mdash" to "—", "ndash" to "–", "hellip" to "…", "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "euro" to "€", "pound" to "£", "cent" to "¢", "frac12" to "½", "middot" to "·", "bull" to "•", "copy" to "©")
  private val HYPHEN = Regex("[\u2010\u2011]")
  private val WIDE_SPACE = Regex("[\u00A0\u2002-\u200A\u202F]")

  private fun entity(m: MatchResult): String? {
    val (decimal, hex, name) = m.destructured
    if (name.isNotEmpty()) return ENTITIES[name]
    val code = if (decimal.isNotEmpty()) decimal.toInt() else hex.toInt(16)
    return if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else null
  }

  private val ENDLESS = Regex("\\S{200,}")

  fun strip(t: Rewriter) {
    // nobody can listen to a word this long, and it would make some of the patterns here run deep
    t.replace(ENDLESS) { m -> if ("://" in m.value.take(12)) m.value.take(100).substringBefore('?') else " " }
    if (t.text.any { it.code > 127 }) {
      t.replace(HYPHEN, "-")
      t.replace(WIDE_SPACE, " ")
    }
    if ('`' in t.text) t.replace(FENCE, " ")
    if ('[' in t.text) t.replace(LINK) { it.groupValues[1] }
    if ('-' in t.text || '*' in t.text || '_' in t.text) t.replace(RULE, "")
    t.replace(LINE_START) { if (it.value.isEmpty()) null else "" }
    if (t.text.any { it in "*_~`" }) repeat(2) { t.replace(EMPHASIS) { m -> m.groupValues.drop(1).first { it.isNotEmpty() } } }
    if ('\\' in t.text) t.replace(ESCAPE) { it.groupValues[1] }
    if ('|' in t.text) {
      t.replace(EDGE, "")
      t.replace(CELL, ", ")
    }
    if ('&' in t.text) t.replace(ENTITY, ::entity)
    if ('<' in t.text) t.replace(TAG, " ")
    if ('\n' in t.text) {
      t.replace(LINE_END) { it.groupValues[1] + ". " }
      t.replace(BREAK, " ")
    }
  }
}
