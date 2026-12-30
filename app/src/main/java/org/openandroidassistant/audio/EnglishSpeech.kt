/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

/**
 * Says dates, times, amounts, codes, addresses and abbreviations the way a person reading aloud
 * would. Each step rewrites what it recognizes into words, so later steps cannot misread it: what
 * is most specific (web addresses, dates) goes first and bare numbers last.
 */
internal object EnglishSpeech {

  fun apply(t: Rewriter, monthFirst: Boolean) {
    val s = t.text
    val digits = s.any { it.isDigit() }
    // most sentences are plain words: a look at the characters saves running the patterns
    val plain = s.all { it.isLetterOrDigit() || it in " .,:;!?'’“”\"()-—–" }
    if (!plain) t.replace(ARROW, " to ")
    if ('/' in s || '@' in s || s.indices.any { s[it] == '.' && it + 1 < s.length && s[it + 1].isLetterOrDigit() }) Addresses.apply(t)
    if (digits) {
      Dates.apply(t, monthFirst)
      Times.apply(t)
      Numbers.phones(t)
      Money.apply(t)
      Numbers.codes(t)
    }
    Abbreviations.apply(t)
    if (digits || !plain) Measures.apply(t)
    if (digits) Numbers.apply(t)
    if (!plain) symbols(t)
  }

  private val AND = Regex("\\s*&\\s*")
  private val ARROW = Regex("\\s*(?:→|⇒|[-=]>)\\s*")
  private val KEYS = Regex("\\b(Ctrl|Cmd|Alt|Shift|Win|Option|Command|Control|Fn|Meta|Super)\\s?\\+\\s?(?=\\w)")
  private val SHARP = Regex("\\b([CF])#")
  private val PLUS_PLUS = Regex("\\b([A-Z])\\+\\+")
  private val HASHTAG = Regex("(?<![\\w&])#(?=[A-Za-z])")
  private val PLUS = Regex("\\s*\\+\\s*(?=\\s|\\w)")
  private val EQUALS = Regex("\\s*={1,3}\\s*")
  private val AT = Regex("\\s@\\s?(?=\\w)|(?<=\\w)@(?=\\d)")
  private val UNDERSCORE = Regex("_+")
  private val LEFTOVER = Regex("[*#`~\\[\\]<>|\\\\^{}°]")

  private fun symbols(t: Rewriter) {
    t.replace(AND, " and ")
    t.replace(KEYS) { (if (it.groupValues[1] == "Ctrl") "Control" else if (it.groupValues[1] == "Cmd") "Command" else it.groupValues[1]) + " " }
    t.replace(SHARP) { it.groupValues[1] + " sharp" }
    t.replace(PLUS_PLUS) { it.groupValues[1] + " plus plus" }
    t.replace(HASHTAG, "hashtag ")
    t.replace(PLUS, " plus ")
    t.replace(EQUALS, " equals ")
    t.replace(AT, " at ")
    t.replace(UNDERSCORE, " ")
    t.replace(LEFTOVER, " ")
  }
}

/** Ways of saying numbers and letters that the steps share. */
internal object Say {
  /** "zero one eight": each digit. */
  fun digits(s: String): String = s.filter { it.isDigit() }.map { NumberWords.cardinal(it.toString())[0] }.joinToString(" ")

  /** Long numbers in groups of three or four digits, with a short pause between groups. */
  fun longDigits(s: String): String {
    if (s.length <= 5) return digits(s)
    val size = if (s.length % 4 == 0 || s.length % 3 != 0 && s.length % 4 != 1) 4 else 3
    return s.chunked(size).let { if (it.last().length == 1) it.dropLast(2) + (it[it.size - 2] + it.last()) else it }.joinToString(", ", transform = ::digits)
  }

  /** A number with its thousands in words; below 1000 the digits stay, which the voice reads well. */
  fun number(s: String): String {
    val n = s.replace(",", "")
    val whole = n.substringBefore('.')
    val part = n.substringAfter('.', "")
    if (whole.trimStart('0').length < 4) return n
    return NumberWords.cardinal(whole).joinToString(" ") + if (part.isEmpty()) "" else " point " + digits(part)
  }

  /** "X L", "P D F". */
  fun letters(s: String): String = s.uppercase().toList().joinToString(" ")

  fun isOne(s: String) = s.replace(",", "").trimStart('0') == "1"

  fun ordinal(n: Int): String =
    "$n" + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

  /**
   * Part of a code between dashes: "X7K" is "X 7 K", "00412" its digits, "SAVE" a word. One and two
   * digits are a number, and so are round hundreds.
   */
  fun code(s: String): String =
    RUNS.findAll(s).joinToString(" ") { m ->
      val r = m.value
      when {
        r[0].isDigit() -> codeNumber(r)
        r.length < 4 || r.none { it.lowercaseChar() in "aeiouy" } -> letters(r)
        else -> r
      }
    }

  /** Digits in a code: up to two, round hundreds and recent years are numbers, others are read one by one. */
  fun codeNumber(s: String): String =
    when {
      s == "0" || s[0] != '0' && (s.length < 3 || s.length == 3 && s.endsWith("00")) -> NumberWords.cardinal(s).joinToString(" ")
      s.length == 4 && s.toInt() in 1990..2035 -> NumberWords.year(s).joinToString(" ")
      else -> longDigits(s)
    }

  private val RUNS = Regex("\\d+|\\p{L}+")
}

/** Web and mail addresses, file names and paths. */
private object Addresses {
  private const val TLD = "com|org|net|edu|gov|mil|int|io|ai|app|dev|co|uk|us|eu|de|fr|es|it|nl|ch|at|be|se|no|dk|fi|pl|ie|ca|au|nz|in|jp|cn|kr|br|mx|ru|info|biz|me|tv|ly|gg|sh|xyz|tech|cloud|online|site|store|shop|blog|news|page|link|gl|to|fm|im|rs|so|wiki"
  private const val EXTENSION =
    "pdf|docx?|xlsx?|pptx?|csv|tsv|txt|md|rtf|odt|json|ya?ml|xml|html?|css|js|jsx|ts|tsx|py|ipynb|java|kts?|c|cc|cpp|h|hpp|rs|go|rb|php|sh|bash|zsh|bat|ps1|sql|db|log|conf|cfg|ini|toml|env|lock|gradle|zip|tar|gz|tgz|bz2|xz|7z|rar|iso|img|dmg|exe|msi|apk|aab|deb|rpm|jar|so|dll|bin|jpe?g|png|gif|svg|webp|heic|bmp|tiff?|ico|mp3|mp4|m4a|wav|flac|ogg|opus|mov|avi|mkv|webm|srt|epub|mobi|ics|vcf|key|pem|onnx|gguf|bak|tmp"
  private val MAIL = Regex("(?:mailto:)?\\b([\\w.+-]+)@((?:[\\w-]+\\.)+[A-Za-z]{2,})\\b")
  private val FILE = Regex("(?<![\\w/@.-])((?:[\\w@+-]+\\.)*[\\w@+-]*[A-Za-z_][\\w@+-]*(?:\\.[\\w@+-]+)*)\\.($EXTENSION)\\b(?![./]\\w|\\.\\w)")
  private val URL = Regex("(?<![\\w@/.-])(https?://|ftp://)?((?:[A-Za-z0-9](?:[\\w-]*[A-Za-z0-9])?\\.)+(?:$TLD)|localhost|(?<=://)[\\w.-]+)(:\\d{2,5})?\\b(?![\\w@-]|\\.\\w)(/[^\\s<>\"'“”’()\\[\\]]*)?", RegexOption.IGNORE_CASE)
  private val PATH = Regex("(?<![\\w.)/])(~|\\.{1,2})?/?(?:[\\w.@+-]+/)+[\\w.@+-]*|(?<![\\w.)/])(~|\\.{1,2})?(?:/[\\w.@+-]+){1,}/?")
  private val PIECES = Regex("[A-Za-z]+|\\d+|[^A-Za-z\\d]")
  private val CAMEL = Regex("(?<=[a-z])(?=[A-Z])")
  private val SPOKEN_AS_WORDS = setOf("com", "org", "net", "info", "biz", "app", "dev", "shop", "blog", "zip", "log", "conf", "tar", "bin", "env", "lock", "key", "img", "tech", "docs", "src", "lib", "opt", "tmp", "etc", "usr", "var", "home", "me", "so", "to", "go", "page", "java", "apk", "json", "bak", "gif", "wav", "no", "in", "at", "be", "it", "is", "my", "up", "on", "we", "by", "or", "do", "of", "an", "as", "id")
  private val SAID = mapOf("jpg" to "J peg", "jpeg" to "J peg", "json" to "jason", "yaml" to "yammel", "yml" to "yammel", "tmp" to "temp", "src" to "source", "usr" to "user", "etc" to "E T C", "docx" to "doc X", "py" to "pie", "exe" to "E X E", "gif" to "gif", "sql" to "sequel", "bak" to "back", "conf" to "conf", "config" to "config", "env" to "env", "ico" to "icon", "db" to "D B")

  fun apply(t: Rewriter) {
    val s = t.text
    if ('.' !in s && '/' !in s && '@' !in s) return
    t.replace(FILE) { m ->
      val (name, ext) = m.destructured
      if (ext.length == 1 && name.length < 2) null
      else if (ext == "js" && name[0].isUpperCase()) "$name J S" // Node.js, Vue.js
      else address(name, full = false, ends = false) + " dot " + piece(ext, last = true)
    }
    if ('@' in s) t.replace(MAIL) { m -> address(m.groupValues[1], full = true, ends = false) + " at " + address(m.groupValues[2], full = true) }
    t.replace(URL) { m ->
      val (scheme, host, port, rest) = m.destructured
      if (scheme.isEmpty() && rest.isEmpty() && !host[0].isLetterOrDigit()) return@replace null
      val path = rest.trimEnd('.', ',', ';', ':', '!', '?')
      val site = address(host, full = true) + if (port.isEmpty()) "" else " port " + Say.digits(port)
      val end = rest.substring(path.length)
      // a long address is only noise when spoken: the site is enough
      if (path.length < 2 || scheme.isNotEmpty() || path.length > 40 || path.any { it in "?#%&=" }) site + end else site + address(path.trimEnd('/'), full = true) + end
    }
    if ('/' in t.text) t.replace(PATH) { m ->
      val p = m.value
      val end = p.takeLastWhile { it == '.' }
      val path = p.dropLast(end.length)
      val slashes = path.count { it == '/' }
      val file = path[0] in "/~." || slashes > 1 && path.none { it.isUpperCase() } || '_' in path || '.' in path.substringAfterLast('/')
      if (!file || path.length < 3 || path.none { it.isLetter() } || UNIT_LIKE.matches(path)) null else address(path, full = false).trim() + end
    }
  }

  private val UNIT_LIKE = Regex("[A-Za-z]{1,4}/[A-Za-z]{1,4}")

  /** [full]: dashes and underscores matter, as someone may type the address. */
  private fun address(s: String, full: Boolean, ends: Boolean = true): String {
    val out = StringBuilder()
    val parts = PIECES.findAll(s.replace(CAMEL, " ")).map { it.value }.toList()
    for ((i, p) in parts.withIndex()) {
      val said =
        when (p) {
          "." -> "dot"
          "/" -> if (i == 0 && !full) "slash" else "slash"
          "@" -> "at"
          "-" -> if (full) "dash" else ""
          "_" -> if (full) "underscore" else ""
          "+" -> "plus"
          "~" -> "home"
          " " -> ""
          else -> piece(p, last = ends && i == parts.size - 1)
        }
      if (said.isNotEmpty()) out.append(' ').append(said)
    }
    return if (s.startsWith("/")) out.toString() else out.toString().trimStart()
  }

  private fun piece(p: String, last: Boolean): String {
    val lower = p.lowercase()
    return when {
      p[0].isDigit() -> Say.code(p)
      p == p.uppercase() && p.length > 1 -> p
      lower in SAID -> SAID.getValue(lower)
      lower in SPOKEN_AS_WORDS -> p
      lower.length < 3 || lower.length < 4 && last || lower.none { it in "aeiouy" } -> Say.letters(p)
      else -> p
    }
  }
}

/** Dates in figures and in words. */
private object Dates {
  val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
  private const val MONTH = "January|February|March|April|May|June|July|August|September|October|November|December|Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sept?|Oct|Nov|Dec"
  private const val DAY = "Mon|Tues?|Wed|Thurs?|Thu|Fri|Sat|Sun"
  private val ISO = Regex("(?<![\\w./-])(\\d{4})[-/](0?[1-9]|1[0-2])[-/](0?[1-9]|[12]\\d|3[01])(?:T(?=\\d\\d:\\d\\d)|(?![\\w/]|-\\d))")
  private val DOTTED = Regex("(?<![\\w./-])(0?[1-9]|[12]\\d|3[01])\\.(0?[1-9]|1[0-2])\\.((?:19|20)\\d\\d)(?![\\w/-]|\\.\\d)")
  private val SLASHED = Regex("(?<![\\w./-])(\\d{1,2})([/-])(\\d{1,2})\\2((?:19|20)\\d\\d|\\d\\d)(?![\\w/-]|\\.\\d)")
  private val SHORT = Regex("(?<![\\w./,-])(\\d{1,2})/(\\d{1,2})(?![\\w/%-]|[.,]\\d)")
  private val EXPIRY = Regex("\\b(?:expir\\w*|exp\\.?|valid (?:thru|through|until|till))[^.!?]{0,12}$", RegexOption.IGNORE_CASE)
  private val CUE = Regex("\\b(?:on|by|due|until|till|since|before|after|from|arriv\\w+|deliver\\w+|dated?|deadline|expir\\w+|issued|starts?|starting|ends?|ending|begins?|beginning|between|shipped|to|and|for|the|(?:$DAY)\\w*,?)[:\\s]*$", RegexOption.IGNORE_CASE)
  private val MONTH_RANGE = Regex("\\b(\\d{1,2})(?:st|nd|rd|th)?\\s?(?:[-–]|to)\\s?(\\d{1,2})(?:st|nd|rd|th)?\\s($MONTH)\\b(?:\\.(?=\\s*[a-z\\d,]))?(?:,?\\s(\\d{4})\\b)?")
  private val RANGE_MONTH = Regex("\\b($MONTH)\\.?\\s(\\d{1,2})\\s?[-–]\\s?(\\d{1,2})(?![\\w:.]*\\d)(?:,\\s(\\d{4})\\b)?")
  private val DAY_MONTH = Regex("(\\b[Tt]he\\s)?(?<![\\w.,:/-])(\\d{1,2})(st|nd|rd|th)?(\\sof)?\\s($MONTH)\\b(?:\\.(?=\\s*[a-z\\d,]))?(?:,?\\s(\\d{4})\\b(?![:.]\\d))?")
  private val MONTH_DAY = Regex("\\b($MONTH)\\b\\.?\\s(\\d{1,2})(st|nd|rd|th)?\\b(?![:.,/]\\d|\\s?(?:%|percent|[ap]\\.?m\\b))(?:(,?\\s)((?:19|20)\\d\\d)\\b)?")
  private val MONTH_ONLY = Regex("\\b(Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sept?|Oct|Nov|Dec)\\b\\.?(?=\\s(?:19|20)\\d\\d\\b)")

  private val MONTH_YEAR = Regex("\\b(${MONTHS.joinToString("|")}),? ((?:1[1-9]|20)\\d\\d)\\b(?![:.,]\\d)")

  private fun month(name: String): String = MONTHS.first { it.startsWith(name.take(3)) }

  private fun yearWords(y: String) = NumberWords.year(y).joinToString(" ")

  private fun year(y: String) = if (y.length == 2) (if (y.toInt() < 70) "20$y" else "19$y") else y

  private fun say(day: Int, month: Int, year: String?, monthFirst: Boolean, the: Boolean): String {
    val y = year?.let { yearWords(year(it)) }
    return if (monthFirst) "${MONTHS[month - 1]} ${Say.ordinal(day)}" + (y?.let { ", $it" } ?: "") else (if (the) "the " else "") + "${Say.ordinal(day)} of ${MONTHS[month - 1]}" + (y?.let { " $it" } ?: "")
  }

  private fun afterThe(t: Rewriter, at: Int) = t.text.substring(maxOf(0, at - 4), at).equals("the ", ignoreCase = true)

  fun apply(t: Rewriter, monthFirst: Boolean) {
    t.replace(ISO) { m ->
      val (y, mo, d) = m.destructured
      if (y.toInt() !in 1000..2999) null else say(d.toInt(), mo.toInt(), y, monthFirst, !afterThe(t, m.range.first)) + if (m.value.endsWith("T")) " at " else ""
    }
    t.replace(DOTTED) { m -> m.destructured.let { (d, mo, y) -> say(d.toInt(), mo.toInt(), y, monthFirst, !afterThe(t, m.range.first)) } }
    if ('/' in t.text || SLASHED.containsMatchIn(t.text)) slashed(t, monthFirst)
    t.replace(MONTH_RANGE) { m ->
      val (a, b, mo, y) = m.destructured
      if (a.toInt() !in 1..31 || b.toInt() !in 1..31 || a.toInt() >= b.toInt()) null
      else "the ".takeIf { !afterThe(t, m.range.first) }.orEmpty() + "${Say.ordinal(a.toInt())} to the ${Say.ordinal(b.toInt())} of ${month(mo)}" + if (y.isEmpty()) "" else " " + yearWords(y)
    }
    t.replace(RANGE_MONTH) { m ->
      val (mo, a, b, y) = m.destructured
      if (a.toInt() !in 1..31 || b.toInt() !in 1..31) null else "${month(mo)} ${Say.ordinal(a.toInt())} to ${Say.ordinal(b.toInt())}" + if (y.isEmpty()) "" else ", " + yearWords(y)
    }
    t.replace(DAY_MONTH) { m ->
      val (the, d, suffix, of, mo, y) = m.destructured
      if (d.toInt() !in 1..31 || of.isNotEmpty() && suffix.isEmpty()) null
      else (if (the.isEmpty()) "the " else the) + "${Say.ordinal(d.toInt())} of ${month(mo)}" + if (y.isEmpty()) "" else " " + yearWords(y)
    }
    t.replace(MONTH_DAY) { m ->
      val (mo, d, _, sep, y) = m.destructured
      if (d.toInt() !in 1..31) null else "${month(mo)} ${Say.ordinal(d.toInt())}" + if (y.isEmpty()) "" else (if (',' in sep) ", " else " ") + yearWords(y)
    }
    t.replace(MONTH_ONLY) { month(it.groupValues[1]) }
    t.replace(MONTH_YEAR) { m -> "${m.groupValues[1]} ${yearWords(m.groupValues[2])}" }
  }

  private fun slashed(t: Rewriter, monthFirst: Boolean) {
    // one date that can only be day first (or month first) settles the others
    var first = monthFirst
    for (m in SLASHED.findAll(t.text).map { it.groupValues[1] to it.groupValues[3] } + SHORT.findAll(t.text).map { it.groupValues[1] to it.groupValues[2] }) {
      val a = m.first.toInt()
      val b = m.second.toInt()
      if (a in 13..31 && b in 1..12) first = false
      if (b in 13..31 && a in 1..12) first = true
    }
    fun date(a: Int, b: Int, y: String?, at: Int): String? {
      val (d, mo) = if (first) b to a else a to b
      return if (d in 1..31 && mo in 1..12) say(d, mo, y, monthFirst, !afterThe(t, at)) else if (mo in 1..31 && d in 1..12) say(mo, d, y, monthFirst, !afterThe(t, at)) else null
    }
    t.replace(SLASHED) { m -> date(m.groupValues[1].toInt(), m.groupValues[3].toInt(), m.groupValues[4], m.range.first) }
    t.replace(SHORT) { m ->
      val (x, y) = m.destructured
      val a = x.toInt()
      val b = y.toInt()
      val before = t.before(m)
      val zeros = x.length == 2 && y.length == 2
      when {
        a == 24 && b == 7 -> null
        a in 1..12 && b in 24..49 && x.length == 2 && EXPIRY.containsMatchIn(before) && "card" in before.lowercase() -> MONTHS[a - 1] + " " + yearWords("20$y")
        zeros && (x[0] == '0' || y[0] == '0' || a > 12 || b > 12) -> date(a, b, null, m.range.first)
        (a > 12 && b in 1..12 && a <= 31 && b !in FRACTION_PARTS || !Numbers.isFraction(a, b) || zeros) && CUE.containsMatchIn(before) -> date(a, b, null, m.range.first)
        else -> null
      }
    }
  }

  private val FRACTION_PARTS = setOf(2, 3, 4, 5, 8, 10)
}

/** Clock times, time ranges and durations. */
private object Times {
  /** "3:00 PM", "7:05am", "15:30", "4:30". */
  private const val TIME_AFTER_DASH = "([01]?\\d|2[0-4]):([0-5]\\d)(?:\\s*([ap])(?:\\.\\s?m\\b\\.?|\\s?m\\b))?(?![\\d:]|[.,]\\d)"
  private const val TIME = "(?<![\\w:.,/-])$TIME_AFTER_DASH"
  private val I = RegexOption.IGNORE_CASE
  private val CLOCK = Regex(TIME, I)
  private val RANGE = Regex("($TIME)\\s*[-–—]\\s*($TIME_AFTER_DASH)", I)
  private val HOUR = Regex("(?<![\\w:.,/-])(1[0-2]|0?[1-9])\\s*([ap])(?:\\.\\s?m\\b\\.?|\\s?m\\b)", I)
  /** "2:00-2:45 PM", "9 to 11:30am": the half of the day is said once. */
  private val HOUR_RANGE = Regex("(?<![\\w:.,/-])(1[0-2]|0?[1-9])(?::([0-5]\\d))?(\\s*[ap]\\.?\\s?m\\b\\.?)?(\\s*[-–—]\\s*|\\s(?:to|until|till|and)\\s)(1[0-2]|0?[1-9])(?::([0-5]\\d))?(\\s*[ap](?:\\.\\s?m\\b\\.?|\\s?m\\b))", I)
  private val DOTTED = Regex("(?<![\\w:.,/$€£-])(1[0-2]|0?[1-9])\\.([0-5]\\d)(?=\\s*[ap]\\.?\\s?m\\b)", I)
  private val DOTTED_RANGE = Regex("(?<![\\w:.,/$€£-])(1\\d|2[0-3]|0?\\d)\\.([0-5][05])(\\s*(?:to|until|till|and|[-–])\\s*)(1\\d|2[0-3]|0?\\d)\\.([0-5][05])(?![\\w%]|[.,]\\d|\\s?(?:%|million|billion|euros?|dollars?|pounds?|k?g|[ck]?m|per)\\b)", I)
  private val DOTTED_AT = Regex("(?<=\\bat\\s)(1\\d|2[0-3]|0?\\d)\\.(00|15|30|45)(?=\\s*(?:[.,;!?]?$|[.,;!?]\\s|(?:on|tomorrow|today|tonight|sharp|this|every)\\b))", I)
  private val HOURS_CUE = Regex("\\b(?:window|open|opens|hours|slot|shift|meeting|lunch|class|session|appointment|available|closed|break|between|runs)\\b", I)
  private val SECONDS = Regex("(?<![\\w:.,/-])(\\d{1,3}):([0-5]\\d):([0-5]\\d)(?:[.,](\\d{1,3}))?(?![\\w:])")
  private val MINUTES = Regex("(?<![\\w:.,/-])(\\d{1,3}):([0-5]\\d)(?![\\w:]|[.,]\\d)")
  private val LASTS = Regex("\\b(?:lasts|lasted|took|takes?|duration|length|long|runs? for|ran for|running time|recording|timer|lap|pace|video|track|song|clip|countdown|remaining|left)\\b[^.!?]{0,24}$", I)
  private val LONG = Regex("^\\s?(?:long|minutes?|mins?\\b|remaining|left|per (?:km|mile|kilometer))", I)
  private val SPAN = Regex("(?<![\\w:.,/-])(\\d{1,3})\\s?h(?:rs?|ours?)?\\s?([0-5]\\d|\\d(?=\\s?m))(?:\\s?m(?:ins?|inutes?)?)?\\b(?![:.]\\d)")
  private val ZONE = Regex("(?<=\\b(?:[AP] M|o'clock|[a-z]{3,9})\\s)(E|C|M|P)([SD])?T\\b")
  private val ZONES = mapOf("E" to "Eastern", "C" to "Central", "M" to "Mountain", "P" to "Pacific")

  private fun words(n: Int): String = NumberWords.cardinal(n).joinToString(" ")

  /** "three P M", "seven oh five A M", "four thirty"; 24-hour times get A M or P M. */
  private fun clock(hour: Int, minute: Int, meridiem: String, military: Boolean = false): String {
    val m = meridiem.lowercase().ifEmpty { if (hour in 13..23) "p" else if (hour == 0 || hour == 24 || military && hour < 12) "a" else "" }
    val suffix = if (m.isEmpty()) "" else " ${m.uppercase()} M"
    val h12 = if (hour % 12 == 0) 12 else hour % 12
    val minutes =
      when {
        minute == 0 -> if (suffix.isEmpty()) " o'clock" else ""
        minute < 10 -> " oh ${words(minute)}"
        else -> " ${words(minute)}"
      }
    return words(h12) + minutes + suffix
  }

  private fun units(n: Int, unit: String) = "$n $unit" + if (n == 1) "" else "s"

  fun apply(t: Rewriter) {
    val s = t.text
    if (':' in s) {
      t.replace(SECONDS) { m ->
        val (h, mi, sec, part) = m.destructured
        "${units(h.toInt(), "hour")}, ${units(mi.toInt(), "minute")} and " + if (part.isEmpty()) units(sec.toInt(), "second") else "${sec.toInt()}.$part seconds"
      }
      t.replace(MINUTES) { m ->
        val (a, b) = m.destructured
        val after = t.after(m)
        if (a.toInt() > 24 && a.length < 4 || LONG.containsMatchIn(after) || LASTS.containsMatchIn(t.before(m)))
          units(a.toInt(), "minute") + if (b == "00") "" else " and " + units(b.toInt(), "second")
        else null
      }
    }
    t.replace(HOUR_RANGE) { m ->
      val g = m.groupValues.take(4) + m.groupValues.drop(5)
      val word = m.groupValues[4].trim().let { if (it.length > 1) it else "to" }
      val end = g[6].trim().first().toString()
      // "9-11 am" is all morning; "9-5 pm" and "11-1 pm" start in the morning
      fun minutes(h: String, min: String) = h.toInt() % 12 * 60 + min.ifEmpty { "0" }.toInt()
      val start = g[3].trim().take(1).ifEmpty { if (minutes(g[1], g[2]) < minutes(g[4], g[5])) "" else if (end.lowercase() == "p") "a" else "p" }
      fun half(h: String, min: String, m: String) = clock(h.toInt(), min.ifEmpty { "0" }.toInt(), m).removeSuffix(" o'clock")
      half(g[1], g[2], start) + " $word " + half(g[4], g[5], end)
    }
    if (':' in s) t.replace(RANGE) { "${it.groupValues[1]} to ${it.groupValues[5]}" }
    if ('.' in s) {
      t.replace(DOTTED) { "${it.groupValues[1]}:${it.groupValues[2]}" }
      if (HOURS_CUE.containsMatchIn(s)) t.replace(DOTTED_RANGE) { it.groupValues.let { g -> "${g[1]}:${g[2]}${if (g[3].trim() in "-–") " to " else g[3]}${g[4]}:${g[5]}" } }
      t.replace(DOTTED_AT) { "${it.groupValues[1]}:${it.groupValues[2]}" }
    }
    // "07:05", or a morning time next to "22:00", is on the 24-hour clock
    val military = CLOCK.findAll(t.text).any { m -> m.groupValues[1].let { it[0] == '0' && it.length > 1 || it.toInt() > 12 } }
    t.replace(CLOCK) { m -> if (m.groupValues[1].toInt() == 24 && m.groupValues[2] != "00") null else clock(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3], military) }
    t.replace(HOUR) { m -> clock(m.groupValues[1].toInt(), 0, m.groupValues[2]) }
    t.replace(SPAN) { m -> units(m.groupValues[1].toInt(), "hour") + " " + units(m.groupValues[2].toInt(), "minute") }
    t.replace(ZONE) { m -> if (m.value == "PT" || m.value == "ET" || m.value.length == 3 || t.before(m).endsWith(" M ")) ZONES.getValue(m.groupValues[1]) + " time" else null }
  }
}

/** Amounts of money. */
private object Money {
  private class Unit(val one: String, val many: String, val cent: String = "", val cents: String = "")

  private val DOLLAR = Unit("dollar", "dollars", "cent", "cents")
  private val UNITS =
    mapOf(
      "$" to DOLLAR, "US$" to DOLLAR, "€" to Unit("euro", "euros", "cent", "cents"), "£" to Unit("pound", "pounds", "penny", "pence"), "¥" to Unit("yen", "yen"),
      "₹" to Unit("rupee", "rupees", "paisa", "paise"), "₩" to Unit("won", "won"), "₿" to Unit("bitcoin", "bitcoin"), "₽" to Unit("ruble", "rubles"), "₺" to Unit("lira", "lira"),
      "A$" to Unit("Australian dollar", "Australian dollars", "cent", "cents"), "C$" to Unit("Canadian dollar", "Canadian dollars", "cent", "cents"),
      "USD" to Unit("U S dollar", "U S dollars", "cent", "cents"), "EUR" to Unit("euro", "euros", "cent", "cents"), "GBP" to Unit("pound", "pounds", "penny", "pence"),
      "CHF" to Unit("Swiss franc", "Swiss francs", "centime", "centimes"), "JPY" to Unit("yen", "yen"), "CNY" to Unit("yuan", "yuan"), "INR" to Unit("rupee", "rupees", "paisa", "paise"),
      "CAD" to Unit("Canadian dollar", "Canadian dollars", "cent", "cents"), "AUD" to Unit("Australian dollar", "Australian dollars", "cent", "cents"), "NZD" to Unit("New Zealand dollar", "New Zealand dollars", "cent", "cents"),
      "SEK" to Unit("Swedish krona", "Swedish kronor"), "NOK" to Unit("Norwegian krone", "Norwegian kroner"), "DKK" to Unit("Danish krone", "Danish kroner"), "PLN" to Unit("zloty", "zloty"),
      "CZK" to Unit("Czech koruna", "Czech koruna"), "BTC" to Unit("bitcoin", "bitcoin"),
    )
  private const val CODES = "USD|EUR|GBP|CHF|JPY|CNY|INR|CAD|AUD|NZD|SEK|NOK|DKK|PLN|CZK|BTC"
  private const val AMOUNT = "(\\d[\\d,]*(?:\\.\\d+)?|\\.\\d+)"
  private const val SCALE = "(?:\\s?(k|K|m|M|mn|mln|bn|bln|B|b|tn|T|thousand|million|billion|trillion)(?![A-Za-z]))?"
  private val RANGE = Regex("(US\\$|[$€£¥])$AMOUNT$SCALE\\s?[-–]\\s?(?:US\\$|[$€£¥])?$AMOUNT$SCALE(?![\\w,]*\\d)")
  private val BEFORE = Regex("(?:(?<![\\w)])([-−–])\\s?)?(?<![A-Za-z])(US\\$|A\\$|C\\$|[$€£¥₹₩₿₽₺]|(?:$CODES)(?=\\s?\\d))\\s?([-−])?$AMOUNT$SCALE")
  private val AFTER = Regex("(?:(?<![\\w)])([-−–]))?(?<![\\w.,])$AMOUNT$SCALE\\s?([€£₹₽₺]|\\$(?!\\d)|(?:$CODES)\\b)")
  private val THOUSANDS = Regex("(?<=\\b\\d{1,3}(?:\\.\\d{1,2})?)[kK](?=\\s[a-z]{2,}s\\b)")
  private val LARGE = Regex("(?<![\\w.,-])(\\d{1,3}(?:\\.\\d+)?)\\s?(mn|mln|bn|bln|tn|M(?=\\s[a-z]{3}))\\b")
  private val CENTS = Regex("(?<![\\w.,])(\\d+(?:\\.\\d+)?)\\s?¢")
  private val SCALES = mapOf("k" to "thousand", "m" to "million", "mn" to "million", "mln" to "million", "bln" to "billion", "b" to "billion", "bn" to "billion", "t" to "trillion", "tn" to "trillion")

  private fun scale(s: String) = SCALES[s.lowercase()] ?: s

  private fun say(minus: Boolean, unit: Unit, amount: String, scale: String): String {
    val sign = if (minus) "minus " else ""
    if (scale.isNotEmpty()) return "$sign${Say.number(amount)} ${scale(scale)} ${unit.many}"
    val n = amount.replace(",", "")
    val whole = n.substringBefore('.').trimStart('0')
    val part = n.substringAfter('.', "")
    if (part.length != 2 || unit.cent.isEmpty()) return sign + Say.number(amount) + " " + if (Say.isOne(n)) unit.one else unit.many
    val cents = part.trimStart('0')
    val small = if (cents.isEmpty()) "" else "$cents " + if (cents == "1") unit.cent else unit.cents
    if (whole.isEmpty()) return sign + small.ifEmpty { "zero ${unit.many}" }
    val large = Say.number(whole) + " " + if (whole == "1") unit.one else unit.many
    return sign + if (small.isEmpty()) large else "$large and $small"
  }

  fun apply(t: Rewriter) {
    t.replace(RANGE) { m ->
      val (sign, a, scaleA, b, scaleB) = m.destructured
      val unit = UNITS.getValue(sign)
      val to = if (t.before(m).endsWith("between ")) " and " else " to "
      if (scaleB.isEmpty() && ('.' in a || '.' in b)) say(false, unit, a, scaleA) + to + say(false, unit, b, scaleB)
      else Say.number(a) + (if (scaleA.isEmpty() || scaleA == scaleB) "" else " " + scale(scaleA)) + to + say(false, unit, b, scaleB)
    }
    t.replace(BEFORE) { m ->
      val (minus, unit, inner, amount, scale) = m.destructured
      val end = amount.takeLastWhile { it == ',' }
      say(minus.isNotEmpty() || inner.isNotEmpty(), UNITS.getValue(unit), amount.dropLast(end.length), scale) + end
    }
    t.replace(AFTER) { m ->
      val (minus, amount, scale, unit) = m.destructured
      say(minus.isNotEmpty(), UNITS.getValue(unit), amount, scale)
    }
    t.replace(LARGE) { m -> m.groupValues[1] + " " + scale(m.groupValues[2]) }
    t.replace(THOUSANDS, " thousand")
    t.replace(CENTS) { m -> m.groupValues[1] + if (m.groupValues[1] == "1") " cent" else " cents" }
  }
}

/** Titles, streets, Latin and other short forms, and Roman numerals. */
private object Abbreviations {
  private const val STREETS = "Ave|Av|Rd|Blvd|Ln|Ct|Pl|Sq|Hwy|Pkwy|Terr?"
  private val STREET_WORDS = mapOf("St" to "Street", "Ave" to "Avenue", "Av" to "Avenue", "Rd" to "Road", "Blvd" to "Boulevard", "Dr" to "Drive", "Ln" to "Lane", "Ct" to "Court", "Pl" to "Place", "Sq" to "Square", "Hwy" to "Highway", "Pkwy" to "Parkway", "Ter" to "Terrace", "Terr" to "Terrace")
  private const val AFTER_STREET = "The|It|We|You|I|This|That|He|She|They|Turn|Take|Go|Then|Apt|Suite|Unit|North|South|East|West"
  /** After a name or "5th"; St and Dr only when no other name follows, as those would be Saint and Doctor. */
  private val STREET = Regex("(?<=\\b(?!(?:The|In|At|On|Of|Near|To|And|From|Visit|Is|Dear|Our)\\b)(?:[A-Z][a-z]{1,20}|[A-Z]|\\d{1,3}(?:st|nd|rd|th))\\s)(?:($STREETS)\\b|(St|Dr)\\b(?!\\.?\\s(?!(?:$AFTER_STREET)\\b)[A-Z][a-z]))\\.?")
  private val SAINT = Regex("\\bSt\\.?(?=\\s[A-Z])")
  private val TITLES =
    mapOf("Dr" to "Doctor", "Mr" to "Mister", "Mrs" to "Missus", "Ms" to "Miz", "Prof" to "Professor", "Sgt" to "Sergeant", "Capt" to "Captain", "Lt" to "Lieutenant", "Col" to "Colonel", "Gen" to "General", "Cmdr" to "Commander", "Rev" to "Reverend", "Hon" to "Honorable", "Pres" to "President", "Gov" to "Governor", "Sen" to "Senator", "Rep" to "Representative", "Mt" to "Mount", "Ft" to "Fort")
  private val TITLE = Regex("\\b(${TITLES.keys.joinToString("|")})\\b(?:\\.|(?<=Dr|Mr|Mrs|Ms))(?=\\s[A-Z]|\\sand\\s(?:Mrs|Ms|Dr|Mr)\\b)")
  private val I = RegexOption.IGNORE_CASE
  /** Whole words whose full stop belongs to them; at the end of the text the stop stays. */
  private val SHORT =
    listOf(
      "e\\.\\s?g\\." to "for example", "i\\.\\s?e\\." to "that is", "a\\.k\\.a\\.|aka" to "also known as", "etc\\." to "etc", "vs\\.?" to "versus", "approx\\." to "approximately", "dept\\." to "department",
      "govt\\." to "government", "est\\.(?=\\s[a-z])" to "estimated", "max\\.(?=\\s[a-z\\d])" to "maximum", "min\\.(?=\\s[a-z]{3})" to "minimum", "avg\\." to "average", "incl\\." to "including", "excl\\." to "excluding", "ref\\." to "reference",
      "figs\\.(?=\\s?\\d)" to "figures", "fig\\.(?=\\s?\\d)" to "figure", "vol\\.(?=\\s?\\d)" to "volume", "ch\\.(?=\\s?\\d)" to "chapter", "sec\\.(?=\\s?\\d)" to "section", "pp\\.(?=\\s?\\d)" to "pages", "pg?\\.(?=\\s?\\d)" to "page", "ed\\.(?=\\s)" to "edition",
      "ext\\.?(?=\\s?\\d)" to "extension", "nos\\.(?=\\s?\\d)" to "numbers", "no\\.(?=\\s?[A-Z]*\\d)|(?<=\\breference )no\\.|№" to "number", "tel\\." to "telephone", "apt\\.(?=\\s?\\w)" to "apartment", "inc\\." to "incorporated", "ltd\\.?" to "limited", "corp\\." to "corporation",
      "jr\\." to "junior", "sr\\." to "senior", "w/o" to "without", "w/(?=\\s?[a-z])" to "with ", "temp\\." to "temperature", "misc\\." to "miscellaneous", "assoc\\." to "associate", "asst\\." to "assistant", "cont\\." to "continued", "ca\\.(?=\\s?\\d)" to "circa",
    )
      .map { (short, long) -> Regex("(?<![\\w.])(?:$short)(?!\\w)", I) to long }
  private val FLOOR = Regex("(?<=\\d(?:st|nd|rd|th)\\s)fl\\b\\.?", I)
  private val MINUTES = Regex("(?<=\\d\\s?)min\\.(?=\\s[a-z])", I)
  private val DAYS = mapOf("Mon" to "Monday", "Tue" to "Tuesday", "Tues" to "Tuesday", "Wed" to "Wednesday", "Thu" to "Thursday", "Thur" to "Thursday", "Thurs" to "Thursday", "Fri" to "Friday", "Sat" to "Saturday", "Sun" to "Sunday")
  private const val DAY = "Mon|Tues?|Wed|Thurs?|Thu|Fri|Sat|Sun"
  private const val MONTH = "Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sept?|Oct|Nov|Dec"
  private val RANGE = Regex("\\b($DAY|$MONTH)\\.?\\s?[-–]\\s?($DAY|$MONTH)\\b(\\.?)")
  private val WEEKDAY = Regex("(?<=\\b(?:on|until|till|by|every|next|this|last|from|to|and|before|after|since|due)\\s|^)($DAY)\\b(\\.?)(?=[,.;!?)]|\\s|$)")
  private val WEEKDAY_DATE = Regex("\\b($DAY)\\b\\.?(?=,?\\s(?:the \\d|\\d|$MONTH))")
  private val SIZES = Regex("(?<![\\w-])(XXS|XS|S|M|L|XL|XXL)\\s?[-–]\\s?(XXS|XS|S|M|L|XL|XXL|XXXL)(?![\\w-])")
  private val RULERS = "Louis|Henry|Elizabeth|George|Charles|Edward|William|James|Richard|Mary|John|Paul|Philip|Napoleon|Frederick|Wilhelm|Nicholas|Alexander|Catherine|Ivan|Peter|Leo|Pius|Benedict|Gregory|Innocent|Clement|Urban|Ramses|Rameses|Ptolemy|Leopold|Ferdinand|Alfonso|Margrethe|Harald|Gustav|Carl|Karl|Christian|Olaf|Otto|Francis|Franz|Joseph|Julius|Boniface|Sixtus|Darius|Xerxes|Thutmose|Mehmed|Murad|Selim|Baldwin|Robert|Malcolm|Umberto|Emmanuel|Constantine|Theodosius"
  private val RULER = Regex("\\b(?:$RULERS|King|Queen|Pope|Emperor|Tsar|War|Part|Chapter|Act|Phase|Type|Class|Level|Stage|Volume|Book|Section)\\b", I)
  private val REIGN = Regex("(?<=\\b(?:$RULERS)\\s)([IVX]+)\\b(?!\\.\\w)")
  /** What tells "Elizabeth I ruled" from "Elizabeth I think". */
  private val REIGNED = Regex("^(?:$|[^\\s\\w]|\\s(?:of|and|or|was|had|became|ruled|reigned|died|married|is)\\b)")
  private val TITLED = Regex("(?<=\\b(?:King|Queen|Pope|Emperor|Empress|Tsar|Czar|Sultan|Prince|Duke)\\s\\p{Lu}\\p{L}{1,14}\\s)([IVX]+)\\b(?!\\.\\w)")
  private val NUMERAL = Regex("(?<=\\b(?:[Cc]hapter|[Pp]art|[Aa]ct|[Vv]olume|[Ss]ection|[Bb]ook|[Pp]hase|[Tt]ype|[Cc]lass|[Ll]evel|[Gg]rade|[Ss]tage|[Tt]itle|[Aa]rticle|[Aa]ppendix|War|Bowl|Schedule|Category|Mark|Model|Episode|Group)\\s)([IVXL]+)\\b(?!\\.\\w)")
  private val LATER = Regex("(?<=\\b[A-Z][A-Za-z]{2,20}\\s)(I{2,3}|IV|VI{1,3}|IX|XI{1,3}|XIV|XVI{0,3}|XIX|XX)\\b(?!\\.\\w)")
  /** What has to be in a text, as a word, for a group of rules to have anything to do. */
  private val SHORT_WORDS = "g e k aka etc vs approx dept govt est max min avg incl excl ref figs fig vol ch sec pp p pg ed ext nos no tel apt inc ltd corp jr sr w temp misc assoc asst cont ca fl".split(' ').toHashSet()
  private val STREET_OR_TITLE = STREET_WORDS.keys + TITLES.keys
  private val MONTHS = setOf("Jan", "Feb", "Mar", "Apr", "Jun", "Jul", "Aug", "Sep", "Sept", "Oct", "Nov", "Dec")

  private fun words(s: String): Set<String> {
    val out = HashSet<String>()
    var start = -1
    for (i in 0..s.length) {
      if (i < s.length && s[i].isLetter()) {
        if (start < 0) start = i
      } else if (start >= 0) {
        if (i - start <= 6) out += s.substring(start, i)
        start = -1
      }
    }
    return out
  }

  private fun roman(s: String): Int {
    var n = 0
    for ((i, c) in s.withIndex()) {
      val v = value(c)
      n += if (i + 1 < s.length && value(s[i + 1]) > v) -v else v
    }
    return n
  }

  private fun value(c: Char) = when (c) { 'I' -> 1; 'V' -> 5; 'X' -> 10; else -> 50 }

  fun apply(t: Rewriter) {
    val words = words(t.text)
    if (words.any { it in STREET_OR_TITLE }) {
      t.replace(TITLE) { m -> if (m.groupValues[1] == "Dr" && isStreet(t, m)) null else TITLES.getValue(m.groupValues[1]) }
      t.replace(STREET) { m -> STREET_WORDS.getValue(m.groupValues[1] + m.groupValues[2]) + stop(t, m) }
      t.replace(SAINT, "Saint")
    }
    if ('№' in t.text || words.any { it.lowercase() in SHORT_WORDS }) {
      for ((short, long) in SHORT) t.replace(short) { m -> cased(long, m.value) + if (m.value.endsWith('.')) stop(t, m) else "" }
      t.replace(FLOOR) { m -> "floor" + stop(t, m) }
      t.replace(MINUTES, "minutes")
    }
    if (words.any { it in DAYS || it in MONTHS }) {
      t.replace(RANGE) { m ->
        val (a, b) = m.destructured
        if ((a in DAYS) != (b in DAYS)) null else full(a) + " to " + full(b) + stop(t, m)
      }
      t.replace(WEEKDAY_DATE) { DAYS.getValue(it.groupValues[1]) }
      t.replace(WEEKDAY) { m ->
        if (m.groupValues[1] in setOf("Sun", "Sat") && m.groupValues[2].isEmpty()) null else DAYS.getValue(m.groupValues[1]) + if (m.groupValues[2].isEmpty()) "" else stop(t, m)
      }
    }
    if (words.any { it[0] in "SMLX" } && ('-' in t.text || '–' in t.text)) t.replace(SIZES) { m -> m.groupValues[1].let(Say::letters) + " to " + m.groupValues[2].let(Say::letters) }
    if (words.any { w -> w.all { it in "IVXL" } && w != "I" } || "I" in words && RULER.containsMatchIn(t.text)) {
      t.replace(REIGN) { m -> if (m.value == "I" && !REIGNED.containsMatchIn(t.after(m))) null else "the " + Say.ordinal(roman(m.value)) }
      t.replace(TITLED) { m -> "the " + Say.ordinal(roman(m.value)) }
      t.replace(NUMERAL) { m -> roman(m.value).toString() }
      t.replace(LATER) { m -> roman(m.value).toString() }
    }
  }

  private fun full(s: String) = DAYS[s] ?: Dates.MONTHS.first { it.startsWith(s.take(3)) }

  /** "Oak Dr. is closed": after a name and before a verb or the end. */
  private fun isStreet(t: Rewriter, m: MatchResult): Boolean = AFTER_NAME.containsMatchIn(t.before(m)) && NEXT_SENTENCE.containsMatchIn(t.after(m))

  private val AFTER_NAME = Regex("\\d\\s(?:[A-Z][a-z]+\\s)+$")
  private val NEXT_SENTENCE = Regex("^\\s(?:The|It|We|You|I|This|That|He|She|They|Turn|Take|Go|Then)\\b")

  /** The full stop of an abbreviation also ends the sentence when nothing, or a new sentence, follows. */
  private fun stop(t: Rewriter, m: MatchResult): String {
    if (!m.value.endsWith('.')) return ""
    val rest = t.after(m).trimStart('"', '”')
    return if (rest.isBlank() || NEXT_SENTENCE.containsMatchIn(rest)) "." else ""
  }

  private fun cased(long: String, short: String) = if (short[0].isUpperCase()) long.replaceFirstChar { it.uppercaseChar() } else long
}

/** Units, degrees, percentages, fractions and arithmetic. */
private object Measures {
  private const val PER_UNIT = "second|sec|s|minute|min|hour|hr|h|day|d|night|week|wk|month|mo|year|yr|person|user|item|unit|kg|lb|km|mile|mi|liter|litre|l|L|ml|mL|dl|dL|gal|kWh|m²|m³|cm³|m2|sq ft"
  private const val N = "(?<![\\w.,/'’-])((?:[-−]\\s?)?\\d[\\d,]*(?:\\.\\d+)?|(?:[-−]\\s?)?\\.\\d+)"
  /** Unit, spoken for one, spoken for several. */
  private val UNITS: Map<String, Pair<String, String>> =
    HashMap<String, Pair<String, String>>().apply {
      fun add(units: String, one: String, many: String = one + "s") = units.split(' ').forEach { put(it, one to many) }
      add("km", "kilometer"); add("m", "meter"); add("cm", "centimeter"); add("mm", "millimeter"); add("µm μm um", "micrometer"); add("nm", "nanometer")
      add("mi", "mile"); add("ft", "foot", "feet"); add("yd yds", "yard"); add("nmi", "nautical mile")
      add("kg kgs", "kilogram"); add("g", "gram"); add("mg", "milligram"); add("µg μg mcg", "microgram"); add("lb lbs", "pound"); add("oz", "ounce")
      add("L l", "liter"); add("ml mL", "milliliter"); add("cl cL", "centiliter"); add("dl dL", "deciliter"); add("tsp", "teaspoon"); add("tbsp", "tablespoon"); add("gal", "gallon"); add("pt pts", "pint"); add("qt", "quart")
      add("km/h kmh kph", "kilometer per hour", "kilometers per hour"); add("mph", "mile per hour", "miles per hour"); add("m/s", "meter per second", "meters per second"); add("km/s", "kilometer per second", "kilometers per second"); add("ft/s", "foot per second", "feet per second")
      add("hrs hr h", "hour"); add("min mins", "minute"); add("sec secs s", "second"); add("ms", "millisecond"); add("µs μs", "microsecond"); add("ns", "nanosecond")
      add("KB kB", "kilobyte"); add("MB", "megabyte"); add("GB", "gigabyte"); add("TB", "terabyte"); add("PB", "petabyte"); add("KiB", "kibibyte"); add("MiB", "mebibyte"); add("GiB", "gibibyte")
      add("kbps Kbps", "kilobit per second", "kilobits per second"); add("Mbps Mbit/s", "megabit per second", "megabits per second"); add("Gbps Gbit/s", "gigabit per second", "gigabits per second"); add("MB/s", "megabyte per second", "megabytes per second"); add("GB/s", "gigabyte per second", "gigabytes per second")
      add("W", "watt"); add("kW", "kilowatt"); add("MW", "megawatt"); add("GW", "gigawatt"); add("Wh", "watt hour"); add("kWh", "kilowatt hour"); add("MWh", "megawatt hour"); add("mAh", "milliamp hour"); add("Ah", "amp hour"); add("mA", "milliamp"); add("V", "volt"); add("mV", "millivolt"); add("kV", "kilovolt")
      add("Hz", "hertz", "hertz"); add("kHz", "kilohertz", "kilohertz"); add("MHz", "megahertz", "megahertz"); add("GHz", "gigahertz", "gigahertz"); add("dB", "decibel"); add("hp", "horsepower", "horsepower"); add("rpm", "R P M", "R P M"); add("fps", "frame per second", "frames per second")
      add("Pa", "pascal"); add("hPa", "hectopascal"); add("kPa", "kilopascal"); add("psi", "P S I", "P S I"); add("mbar", "millibar"); add("J", "joule"); add("kJ", "kilojoule"); add("kcal", "kilocalorie"); add("cal", "calorie"); add("Nm", "newton meter")
      add("ha", "hectare"); add("ppm", "part per million", "parts per million"); add("px", "pixel"); add("MP", "megapixel"); add("lm", "lumen"); add("mmol", "millimole")
      for ((u, one, many) in listOf(Triple("km", "kilometer", "kilometers"), Triple("m", "meter", "meters"), Triple("cm", "centimeter", "centimeters"), Triple("mm", "millimeter", "millimeters"), Triple("ft", "foot", "feet"), Triple("in", "inch", "inches"), Triple("mi", "mile", "miles"))) {
        add("$u² $u^2 ${u}2 sq$u", "square $one", "square $many")
        add("$u³ $u^3 ${u}3", "cubic $one", "cubic $many")
      }
    }
  private val UNIT = Regex("$N((?:\\s[-–]\\s|[-–])\\d[\\d,]*(?:\\.\\d+)?)?([  ]?)(${UNITS.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})(?![\\w²³^]|/(?!(?:$PER_UNIT)(?![\\w²³]))[a-z]|['’](?!s?\\s))(\\.(?=\\s+[a-z]))?")
  /** Tells "wait 30s" from "in her 30s". */
  private val WAIT = Regex("\\b(?:wait|for|after|every|within|takes?|took|timer|lasts?|another|only|under)\\s$", RegexOption.IGNORE_CASE)
  private val PART_OF = Regex("(?<=\\b(?:half|quarter|quarters|third|thirds|eighth|eighths)\\s)(tsp|tbsp|mi|km|lb|oz|ml|kg|ft|hr|gal|pt|qt|L)\\b")
  /** "a 5 km run" is a five kilometer run. */
  private val BEFORE_NOUN = Regex("\\b(?:an?|the|this|that|each|every|your|our|my|its|his|her)\\s$", RegexOption.IGNORE_CASE)
  private val NOUN = Regex("^\\s(?!(?:of|to|from|and|or|by|per|in|on|at|for|with|is|are|was|were|has|have|had|will|can|before|after|later|earlier|ago|away|apart|each|every|long|wide|tall|high|deep|thick|total|more|less|that|you|we|it|they|between|into|off|as|than|if|when|mark|limit is)\\b)[a-z]{3,}")
  private val PER = Regex("(?<=[a-z²³]|\\d)\\s?/\\s?($PER_UNIT)(?![\\w²³/])")
  private val PER_WORDS = mapOf("sec" to "second", "s" to "second", "min" to "minute", "hr" to "hour", "h" to "hour", "d" to "day", "wk" to "week", "mo" to "month", "yr" to "year", "kg" to "kilogram", "lb" to "pound", "km" to "kilometer", "mi" to "mile", "litre" to "liter", "l" to "liter", "L" to "liter", "ml" to "milliliter", "mL" to "milliliter", "dl" to "deciliter", "dL" to "deciliter", "gal" to "gallon", "kWh" to "kilowatt hour", "m²" to "square meter", "m³" to "cubic meter", "cm³" to "cubic centimeter", "m2" to "square meter", "sq ft" to "square foot")
  private val DEGREES = Regex("(?:(?<![\\w)])([-−–])\\s?)?(\\d+(?:[.,]\\d+)?)\\s?(?:°|º|˚)(?:\\s?([CFK])\\b)?")
  private val SCALE_SIGN = Regex("\\s?(℃|℉)")
  private val DEGREE_RANGE = Regex("(?<![\\w.,])([-−]?\\d+(?:\\.\\d+)?)\\s?(°\\s?[CF]?)?(?:\\s[-–]\\s|[-–])(?=[-−]?\\d+(?:\\.\\d+)?\\s?°)")
  private val FEET_INCHES = Regex("(?<![\\w.])(\\d{1,2})\\s?['′’]\\s?(\\d{1,2}(?:\\.\\d)?)\\s?(?:\"|″|”|'')")
  private val INCHES = Regex("(?<=\\d)\\s?(?:″|\"(?=\\s(?:x|×|by|wide|long|tall|deep|screen|display|monitor|pipe|thick)))")
  private val IN = Regex("(?<=\\d)\\s?in\\b\\.?(?=\\s(?:wide|long|tall|high|deep|thick|x|×|by)\\b|[,;)])")
  private val PERCENT = Regex("\\s?[%％]")
  private val GLYPHS = mapOf('½' to "one half", '⅓' to "one third", '⅔' to "two thirds", '¼' to "one quarter", '¾' to "three quarters", '⅕' to "one fifth", '⅖' to "two fifths", '⅗' to "three fifths", '⅘' to "four fifths", '⅙' to "one sixth", '⅚' to "five sixths", '⅛' to "one eighth", '⅜' to "three eighths", '⅝' to "five eighths", '⅞' to "seven eighths")
  private val GLYPH = Regex("(?:(?<!\\d)(\\d+)\\s?)?([½⅓⅔¼¾⅕⅖⅗⅘⅙⅚⅛⅜⅝⅞])")
  private val MIXED = Regex("(?<![\\w./,-])(\\d{1,3})[\\s-](\\d)/(\\d{1,2})(?![\\w/]|[.,]\\d)")
  private val PLAIN = Regex("(?<![\\w./,-])(\\d{1,6})\\s?[/⁄]\\s?(\\d{1,6})(?![\\w/%-]|[.,]\\d)")
  private val BY = Regex("(?<=\\d)\\s?[×xX✕]\\s?(?=\\d)")
  private val CROSS = Regex("(?<=\\S)\\s?×\\s?(?=\\S)")
  private val SIZE_CUE = Regex("(?i)\\b(?:room|photo|image|screen|size|sized|dimensions?|measures?|inch(?:es)?|foot|feet|met(?:er|re)s?|centimet(?:er|re)s?|cm|mm|resolution|pixels?|px|board|plot|area|rug|table|box|frame|grid|matrix|print|picture|banner|garden|bed)\\b")
  private val TIMES = Regex("(?<=\\d)\\s?(?:×|x\\b)(?=\\s|[.,;!?)]|$)")
  private val PLUS_MINUS = Regex("\\s?±\\s?|\\s?\\+/[-−]\\s?")
  private val COMPARE = listOf(Regex("\\s?(?:≤|<=)\\s?") to " less than or equal to ", Regex("\\s?(?:≥|>=)\\s?") to " greater than or equal to ", Regex("\\s?(?:≠|!=)\\s?") to " not equal to ", Regex("\\s?(?:≈|≃)\\s?") to " about ", Regex("\\s?<\\s?(?=[-−$€£]?\\d)") to " less than ", Regex("\\s?>\\s?(?=[-−$€£]?\\d)") to " greater than ", Regex("(?<![\\w~])~\\s?(?=[$€£]?\\d)") to "about ", Regex("\\s?÷\\s?") to " divided by ", Regex("√\\s?(?=\\d)") to "the square root of ")
  private val POWER = Regex("(?<=[\\w)])(?:²|\\^2\\b)")
  private val CUBE = Regex("(?<=[\\w)])(?:³|\\^3\\b)")
  private val TO_THE = Regex("(?<=[\\w)])\\^\\(?([-−]?\\w+)\\)?")
  private val MINUS_SUM = Regex("(?<=\\d)\\s?−\\s?(?=\\d)|(?<=\\d)\\s?[-–]\\s?(?=\\d+(?:\\.\\d+)?\\s?=)")
  private val NEGATIVE = Regex("(?<=^|[\\s(\\[=×÷+,:])[-−](?=\\.?\\d)")
  private val RATIO = Regex("(?<![\\w:.,/])(\\d{1,4}(?:\\.\\d+)?):(\\d[\\d,]*(?:\\.\\d+)?)(?![\\w:])")

  fun apply(t: Rewriter) {
    t.replace(PLUS_MINUS) { m -> if (m.range.first == 0) "plus or minus " else " plus or minus " }
    val s = t.text
    if (s.any { it.isDigit() }) {
      if ('/' in s || '⁄' in s) fractions(t)
      t.replace(FEET_INCHES) { "${it.groupValues[1]} foot ${it.groupValues[2]}" }
      if ('"' in s || '″' in s) t.replace(INCHES, " inches")
      t.replace(IN, " inches")
      if (s.any { it in "°º˚℃℉" }) {
        t.replace(SCALE_SIGN) { if (it.groupValues[1] == "℃") "°C" else "°F" }
        t.replace(DEGREE_RANGE) { it.groupValues[1] + " to " }
        t.replace(DEGREES) { m ->
          val (minus, n, scale) = m.destructured
          (if (minus.isEmpty()) "" else "minus ") + n + (if (scale == "K") " kelvin" else if (n == "1") " degree" else " degrees") + when (scale) { "C" -> " celsius"; "F" -> " fahrenheit"; else -> "" }
        }
      }
      t.replace(BY) { if (it.value.any { c -> c == 'x' || c == 'X' } || SIZE_CUE.containsMatchIn(t.text) || LENGTH_AFTER.containsMatchIn(t.after(it))) " by " else " times " }
      t.replace(TIMES, " times")
      t.replace(UNIT) { m ->
        val (n, range, space, unit, dot) = m.destructured
        if (space.isEmpty() && (unit == "s" && '.' !in n && !WAIT.containsMatchIn(t.before(m)) || unit == "h" && n.length > 2 || unit in "LVWJ")) return@replace null
        val (one, many) = UNITS.getValue(unit)
        val single = range.isEmpty() && Say.isOne(n.trimStart('-', '−', ' ')) || BEFORE_NOUN.containsMatchIn(t.before(m)) && NOUN.containsMatchIn(t.after(m))
        n + range + " " + if (single) one else many
      }
      t.replace(PER) { " per " + (PER_WORDS[it.groupValues[1]] ?: it.groupValues[1]) }
      t.replace(RATIO) { "${it.groupValues[1]} to ${it.groupValues[2]}" }
    }
    t.replace(GLYPH) { m ->
      val said = GLYPHS.getValue(m.groupValues[2][0])
      if (m.groupValues[1].isEmpty()) said else m.groupValues[1] + " and " + said.replace("one half", "a half").replace("one quarter", "a quarter")
    }
    if ('×' in t.text) t.replace(CROSS) { m -> if (SIZE_CUE.containsMatchIn(t.before(m).takeLast(12))) " by " else " times " }
    t.replace(PART_OF) { UNITS.getValue(it.value).first }
    for ((sign, words) in COMPARE) t.replace(sign, words)
    t.replace(MINUS_SUM, " minus ")
    t.replace(NEGATIVE, "minus ")
    t.replace(POWER, " squared")
    t.replace(CUBE, " cubed")
    t.replace(TO_THE) { " to the power of " + it.groupValues[1].replace("-", "minus ").replace("−", "minus ") }
    t.replace(PERCENT) { m -> if (m.range.last + 1 < t.text.length && t.text[m.range.last + 1].isLetterOrDigit()) " percent " else " percent" }
  }

  private val LENGTH_AFTER = Regex("^\\d[\\d,.]*\\s?(?:[ckm]?m|ft|in|inch(?:es)?|feet|px)\\b")
  private val PARTS = Regex("(?i)\\b(?:step|page|part|slide|episode|chapter|question|round|day|week|stage|level|lesson|file|item)\\s$")
  private val SCORE = Regex("(?i)\\b(?:score[ds]?|rate[ds]?|rating|got|gave|gives?|review|pain|rank\\w*|answer\\w*|correct|passed|completed|done)\\b")

  private fun fractions(t: Rewriter) {
    t.replace(MIXED) { m ->
      val (whole, a, b) = m.destructured
      if (Numbers.isFraction(a.toInt(), b.toInt())) "$whole and " + (if (a == "1" && b in setOf("2", "4")) "a" + Numbers.fraction(1, b.toInt()).removePrefix("one") else Numbers.fraction(a.toInt(), b.toInt())) else null
    }
    t.replace(PLAIN) { m ->
      val a = m.groupValues[1].toInt()
      val b = m.groupValues[2].toInt()
      val before = t.before(m)
      when {
        a == 24 && b == 7 -> "twenty four seven"
        a == b -> "$a $b"
        PARTS.containsMatchIn(before) -> "$a of $b"
        b in setOf(5, 10, 20, 50, 100) && a <= b && SCORE.containsMatchIn(t.text) -> "$a out of $b"
        Numbers.isFraction(a, b) -> Numbers.fraction(a, b)
        a == 1 && (b == 10 || b == 100 || b == 1000) -> "one " + NumberWords.ordinal(b.toString()).last()
        b == 10 || b == 100 || a <= b && b > 12 -> "$a out of $b"
        else -> "$a slash $b"
      }
    }
  }
}

/** Phone numbers, codes, versions, ranges and bare numbers. */
private object Numbers {
  private val I = RegexOption.IGNORE_CASE
  private val PLUS_PHONE = Regex("(?<![\\w+])\\+(\\d{1,3})((?:[\\s.-]?\\(?\\d{1,5}\\)?){2,6})(?![\\w-])")
  private val US_PHONE = Regex("(?<![\\w.-])(?:(1)[\\s.-])?(?:\\((\\d{3})\\)\\s?|(\\d{3})[\\s.-])(\\d{3})[\\s.-](\\d{4})(?![\\w-]|[.]\\d)")
  private val ZERO_PHONE = Regex("(?<![\\w.,-]|\\d )\\(?0\\d{2,4}\\)?(?:[ -]\\d{2,7}){1,4}(?![\\w-]|[.,]\\d)")
  private val LOCAL_PHONE = Regex("(?<![\\w.-])(\\d{3})-(\\d{4})(?![\\w-]|[.]\\d)")
  private val DIGITS = Regex("\\d+")
  private const val ID_WORDS =
    "order|numbers?|no|ids?|pin|codes?|passcode|password|otp|reference|ref|tracking|account|ticket|case|invoice|confirmation|parcel|transaction|policy|receipt|reservation|booking|serial|licen[cs]e|plate|payment|container|shipment|delivery note|claim|batch|contract|extension|ext|imei|iban|zip|postcode|card|sku|barcode|purchase order|po|hotline|fax|mobile|telephone|ends? (?:in|with)|ending (?:in|with)|enter|dial|call|phone|ring|text"
  /** Something shortly before names a number that is read digit by digit. */
  private val ID = Regex("\\b(?:$ID_WORDS)\\b[\\s:#]*(?:(?!(?:for|of|costs?|worth|about|over|under|nearly|almost|around|than|in|since|by|between|placed|cost|total)\\b)[\\w'’]+[\\s:,#]+){0,3}$", I)
  private val DIAL = Regex("\\b(?:call|dial|ring|text|phone|sms|enter)\\b[^.!?]{0,24}$", I)
  /** The same for numbers that look like years, which need the word right before them. */
  private val ID_NEAR = Regex("\\b(?:$ID_WORDS)[\\s:#]*(?:(?:is|was|=)\\s)?$", I)
  private val GROUPS = Regex("(?<![\\w.,/-])(?:[A-Z]{1,3} )?(?:[A-Z]*\\d[A-Z\\d]*)(?: (?:[A-Z]*\\d[A-Z\\d]*|[A-Z]{1,3}(?=\\s\\d|[.,;!?]|$))){1,12}(?![\\w/%:-]|[.,]\\d)")
  private val THOUSANDS = Regex("(?<![\\w.,])\\d{1,3}(?:[   ]\\d{3}){1,8}(?![\\w.,-]*\\d)")
  private val CODE = Regex("(?<![\\w@./$€£-])(?=[A-Za-z-]*\\d)[A-Za-z\\d]+(?:[-–][A-Za-z\\d]+)*(?![\\w@-]|\\.\\d|/\\w)")
  private val HASH = Regex("(?<![\\w&])#\\s?(?=[A-Z]*-?\\d)")
  private val NUMBER_CODE = Regex("(?<=\\bnumber )(\\d{4,})(?![\\w-]|[.,]\\d)")
  private val VERSION_CUE = Regex("\\b(?:v|version|release|firmware|kernel|patch|build|library|upgrad\\w+|updat\\w+|downgrad\\w+|i?os|ipados|macos|watchos|tvos|visionos|android|python|node(?:\\.?js)?|java|javascript|typescript|php|ruby|go|rust|swift|kotlin|gradle|agp|ubuntu|debian|fedora|windows|chrome|chromium|firefox|safari|linux|postgres\\w*|mysql|redis|django|react|vue|angular|npm|pnpm|docker|kubernetes|bluetooth|usb|http|tls|vulkan|opengl|cuda|numpy|pytorch|tensorflow|git)\\b", I)
  private val V = Regex("\\b[vV]\\.?\\s?(?=\\d+(?:\\.\\d+)+)|\\bv(?=\\d{1,3}\\b)")
  private val VERSION = Regex("(?<![\\w.,$€£-])(\\d{1,5}(?:\\.\\d{1,9}){2,8})(?:-(\\w+))?(?![\\w-]|\\.\\d)")
  private val POINT = Regex("(?<![\\w.,$€£-])(\\d{1,3})\\.(\\d{2})(?!\\w|[.,]\\d|\\s?(?:%|percent|degrees|[a-z]*(?:meters?|grams?|bytes?|liters?|inch|inches|dollars|euros|pounds|million|billion))\\b)")
  private val YEARS = Regex("(?<![\\w.,/-])((?:1[0-9]|20)\\d\\d)\\s?[-–]\\s?((?:1[0-9]|20)\\d\\d|\\d\\d)(?![\\w-]|[.,]\\d)")
  private val RANGE = Regex("(?<![\\w.,/-])(\\d[\\d,]*(?:\\.\\d+)?)(?:\\s[-–—]\\s?|[-–—]\\s?)(\\d[\\d,]*(?:\\.\\d+)?)(?![\\w-]|\\.\\d)")
  private val BETWEEN = Regex("\\bbetween\\s$", I)
  private val LARGE = Regex("(?<![\\w.,-])(\\d{1,3}(?:,\\d{3})+|\\d{4,}|0\\d+)(\\.\\d+)?(?![\\w]|[.,]\\d|-[A-Z\\d])")
  private val LARGE_WORD = Regex("(?<![\\w.,])(\\d{1,3}(?:,\\d{3})+)(?=-[a-z])")
  private val PRODUCT = Regex("\\b(?!(?:The|A|In|On|At|By|For|From|To|Of|And|About|Over|Under|Only|Nearly|Almost|Some|There|We|You|It|I|Our|Your|My|With|Add|Send|Get|Buy|Pay|Up)\\b)[A-Z][A-Za-z]*\\s$")
  private val SMALL_LETTER = Regex("(?<![\\w.,-])(\\d{1,4})([a-e])(?![\\w'’-])")

  fun isFraction(a: Int, b: Int) = a in 1 until b && (b in setOf(2, 3, 4, 5, 6, 8) || b in setOf(16, 32, 64) && a % 2 == 1) && gcd(a, b) == 1

  private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

  /** "one quarter", "two thirds", "five sixteenths". */
  fun fraction(a: Int, b: Int): String {
    val part = when (b) { 2 -> "half"; 4 -> "quarter"; else -> NumberWords.ordinal(b.toString()).joinToString(" ") }
    return NumberWords.cardinal(a).joinToString(" ") + " " + part + if (a == 1) "" else "s"
  }

  private fun groups(s: String) = DIGITS.findAll(s).joinToString(", ") { Say.longDigits(it.value) }

  fun phones(t: Rewriter) {
    if ('+' in t.text) t.replace(PLUS_PHONE) { m -> if (m.groupValues[2].count { it.isDigit() } < 6) null else "plus " + Say.digits(m.groupValues[1]) + ", " + groups(m.groupValues[2]) }
    t.replace(US_PHONE) { m -> m.groupValues.drop(1).filter { it.isNotEmpty() }.joinToString(", ", transform = Say::digits) }
    t.replace(ZERO_PHONE) { m -> if (m.value.count { it.isDigit() } < 7) null else groups(m.value) }
    t.replace(LOCAL_PHONE) { m -> if (DIAL.containsMatchIn(t.before(m))) groups(m.value) else null }
  }

  fun codes(t: Rewriter) {
    t.replace(HASH, "number ")
    t.replace(EPISODE) { m -> "season ${m.groupValues[1].toInt()} episode ${m.groupValues[2].toInt()}" }
    t.replace(COUNT, "times ")
    t.replace(GROUPS) { m ->
      val digits = m.value.count { it.isDigit() }
      val zeros = m.value.split(' ').any { it.length > 1 && it[0] == '0' }
      val before = t.before(m)
      if (digits < 5 || !(ID.containsMatchIn(before) || zeros || digits >= 11 && !THOUSANDS.matches(m.value))) null
      else m.value.split(' ').joinToString(", ") { p -> if (p.all { it.isDigit() }) Say.longDigits(p) else Say.code(p) }
    }
    t.replace(THOUSANDS) { m -> if (m.value[0] == '0') null else m.value.filter { it.isDigit() } }
    t.replace(CODE) { m -> code(m.value, ID.containsMatchIn(t.before(m))) }
    t.replace(NUMBER_CODE) { Say.longDigits(it.groupValues[1]) }
  }

  /** How to say a word with digits in it, or null when it is not a code ("5-star", "3rd", "10-15"). */
  private fun code(s: String, isId: Boolean): String? {
    val parts = s.split('-', '–')
    val letters = s.any { it.isLetter() }
    if (parts.size == 1) {
      if (!letters) return null
      TO.matchEntire(s)?.let { return "${it.groupValues[1]} to ${it.groupValues[2]}" }
      var changes = 0
      for (i in 1 until s.length) if (s[i].isDigit() != s[i - 1].isDigit()) changes++
      // "B12" and "PS5" read well as they are; "3kTx9Q" and "X7K" need spelling out
      return if (changes > 1 && s.any { it.isUpperCase() } && s.length > 2 && !SHORT_NAMES.matches(s)) Say.code(s) else if (isId && changes == 1 && s.count { it.isDigit() } > 3) Say.code(s) else null
    }
    if (parts.any { p -> p.length > 2 && p.any { it.isLowerCase() } }) return null
    if (!letters) {
      if (parts.size == 2 && !(isId && parts.any { it.length > 3 }) && !parts.any { it.length > 1 && it[0] == '0' } && !(parts[0].length > 3 && parts[1].length > 2 && !YEARS.matches(s))) return null
      if (parts.size > 2 && parts.all { it.length < 3 } && !isId) return null
      return parts.joinToString(", ", transform = Say::codeNumber)
    }
    if (!isId) MODEL.matchEntire(s)?.let { m ->
      val (name, n, tail) = m.destructured
      return Say.letters(name) + " " + if (tail == "s") n + tail else (hundreds(n) + " " + tail).trim()
    }
    val simple = parts.size == 2 && parts.all { p -> p.all { it.isDigit() } || p.all { it.isLetter() } }
    return parts.joinToString(if (simple) " " else ", ") { p -> Say.code(p) }
  }

  /** "F-150", "B-52", "X-43A", "MiG-29s": "one fifty", "fifty two". */
  private val MODEL = Regex("([A-Z]{1,3})-([1-9]\\d{0,2})([A-Z]|s)?")

  private fun hundreds(s: String): String {
    val rest = s.takeLast(2)
    if (s.length < 3 || rest == "00") return NumberWords.cardinal(s).joinToString(" ")
    return NumberWords.cardinal(s.take(1)).first() + " " + (if (rest[0] == '0') "oh " else "") + NumberWords.cardinal(rest).joinToString(" ")
  }

  private val SHORT_NAMES = Regex("[A-Z]\\d[a-z]")
  private val EPISODE = Regex("\\bS(\\d{1,2})\\s?E(\\d{1,3})\\b")
  private val COUNT = Regex("(?<=\\()[x×](?=\\d+\\))")
  /** "B2B" is business to business; "H2O" is not. */
  private val TO = Regex("([BCPMGVDE])2([BCPMGVD])")
  private val ENDS_IN_ZERO = Regex("(?<![\\w.,$€£-])(\\d{1,3})\\.(\\d*0)(?![\\w]|[.,]\\d|\\spercent)")

  fun apply(t: Rewriter) {
    val s = t.text
    if ('.' in s) versions(t)
    t.replace(ENDS_IN_ZERO) { m -> "${m.groupValues[1]} point ${Say.digits(m.groupValues[2])}" }
    t.replace(YEARS) { m -> "${m.groupValues[1]} to ${m.groupValues[2]}" }
    t.replace(RANGE) { m ->
      val (a, b) = m.destructured
      val end = b.takeLastWhile { it == ',' }
      val word = if (BETWEEN.containsMatchIn(t.before(m))) "and" else "to"
      "$a $word ${b.dropLast(end.length)}$end"
    }
    t.replace(SMALL_LETTER) { m -> "${m.groupValues[1]} ${m.groupValues[2].uppercase()}" }
    t.replace(LARGE_WORD) { m -> Say.number(m.groupValues[1]) }
    t.replace(LARGE) { m ->
      val (n, part) = m.destructured
      val before = t.before(m)
      when {
        ',' in n -> Say.number(n + part)
        part.isNotEmpty() -> if (n[0] == '0' && n.length > 1 && n.any { it != '0' }) null else Say.number(n + part)
        n[0] == '0' || n.length > 7 -> Say.longDigits(n)
        if (n.toInt() in 1800..2099) ID_NEAR.containsMatchIn(before) else ID.containsMatchIn(before) || DIAL.containsMatchIn(before) -> Say.longDigits(n)
        n.length == 4 && (n.toInt() in 1100..2099 || PRODUCT.containsMatchIn(before)) -> null
        else -> Say.number(n)
      }
    }
    t.replace(EMERGENCY) { m -> if (DIAL.containsMatchIn(t.before(m))) Say.digits(m.value) else null }
  }

  private val EMERGENCY = Regex("(?<![\\w.,:/$€£-])[1-9]\\d{2}(?![\\w%-]|[.,:/]\\d|\\s(?:times|people|items|minutes|hours|days|dollars|euros|pounds|meters|percent|degrees))")

  private fun versions(t: Rewriter) {
    t.replace(V, "version ")
    t.replace(VERSION) { m ->
      val (n, tail) = m.destructured
      val parts = n.split('.')
      val address = parts.size == 4 && parts.all { it.length <= 3 && it.toInt() < 256 } && !VERSION_CUE.containsMatchIn(t.text)
      parts.joinToString(if (address) " dot " else " point ") { if (it.length < 3 && (it[0] != '0' || it == "0")) it else Say.digits(it) } + if (tail.isEmpty()) "" else " dash " + Say.code(tail)
    }
    if (VERSION_CUE.containsMatchIn(t.text))
      t.replace(POINT) { m -> if (m.groupValues[2][0] == '0' || !VERSION_CUE.containsMatchIn(t.before(m))) null else "${m.groupValues[1]} point ${m.groupValues[2]}" }
  }
}
