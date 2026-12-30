/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

/** English number words, without "and", hyphens or commas: 1234 is "one thousand two hundred thirty four". */
internal object NumberWords {
  private val SMALL =
    ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen " +
        "eighteen nineteen")
      .split(' ')
  private val TENS = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
  private val GROUPS =
    "hundred thousand million billion trillion quadrillion quintillion sextillion septillion octillion nonillion decillion"
      .split(' ')
  private val ORDINALS =
    mapOf(
      "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth",
      "twelve" to "twelfth",
    )

  /** The whole number written as [digits]; past 36 digits it is read digit by digit. */
  fun cardinal(digits: String): List<String> {
    val n = digits.trimStart('0')
    if (n.isEmpty()) return listOf(SMALL[0])
    if (n.length > 3 * GROUPS.size) return digits.map { SMALL[it - '0'] }
    val out = ArrayList<String>()
    val groups = (n.length + 2) / 3
    for (g in groups - 1 downTo 0) {
      val end = n.length - 3 * g
      val value = n.substring(maxOf(0, end - 3), end).toInt()
      if (value == 0) continue
      if (value >= 100) {
        out += SMALL[value / 100]
        out += GROUPS[0]
      }
      val rest = value % 100
      if (rest in 1..19) out += SMALL[rest]
      if (rest >= 20) {
        out += TENS[rest / 10]
        if (rest % 10 > 0) out += SMALL[rest % 10]
      }
      if (g > 0) out += GROUPS[g]
    }
    return out
  }

  fun cardinal(n: Int): List<String> = cardinal(n.toString())

  fun ordinal(digits: String): List<String> {
    val words = cardinal(digits)
    val last = words.last()
    val th = ORDINALS[last] ?: if (last.endsWith('y')) last.dropLast(1) + "ieth" else last + "th"
    return words.dropLast(1) + th
  }

  /** A four-digit number read as a year: "nineteen eighty four", "twenty oh five", "two thousand one". */
  fun year(digits: String): List<String> {
    val high = digits.toInt() / 100
    val low = digits.toInt() % 100
    if (high == 0 || high % 10 == 0 && low < 10) return cardinal(digits)
    return cardinal(high) + if (low == 0) listOf("hundred") else if (low < 10) listOf("oh", SMALL[low]) else cardinal(low)
  }

  /** "12.50" is "twelve point five": trailing zeros go, as in Python's float. */
  fun decimal(number: String): List<String> {
    val whole = cardinal(number.substringBefore('.').ifEmpty { "0" })
    val part = number.substringAfter('.', "").trimEnd('0')
    return if (part.isEmpty()) whole else whole + "point" + part.map { SMALL[it - '0'] }
  }
}
