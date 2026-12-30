/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechNormalizerEnglishTest {

  private val normalizer = SpeechNormalizer()

  private fun check(vararg pairs: Pair<String, String>) {
    for ((written, spoken) in pairs) assertEquals(spoken, normalizer.normalize(written, "en-US"))
  }

  @Test
  fun leavesPlainTextAlone() {
    for (s in listOf(
      "I read it in 1984, and the 21st century isn't over.", "She said \"no\" - twice!", "We used state-of-the-art tools; he/she and/or they agreed.", "A 10-year-old won 3 medals.",
      "The iPhone 15 Pro and the Galaxy S24 cost 999.", "Look at the Sun. It is May.", "He sat in the sun. Mark my words: I may go in March.", "In the 1990s, 5 of 7 people agreed.", "Is it no. Or is it yes?",
    )) assertEquals(s, normalizer.normalize(s, "en-US"))
  }

  @Test
  fun saysTemperatures() =
    check(
      "It's -4°C, up from -10 °C" to "It's minus 4 degrees celsius, up from minus 10 degrees celsius",
      "68–72°F" to "68 to 72 degrees fahrenheit",
      "1° warmer" to "1 degree warmer",
      "Chill at 2-4 °C." to "Chill at 2 to 4 degrees celsius.",
    )

  @Test
  fun saysDates() {
    check(
      "due 2026-03-09." to "due March 9th, twenty twenty six.",
      "on 3/4/2025" to "on March 4th, twenty twenty five",
      "on 25/4/2025 and 3/5/2025" to "on April 25th, twenty twenty five and May 3rd, twenty twenty five",
      "born 09.11.1989" to "born November 9th, nineteen eighty nine",
      "Jan. 5 to Feb 11th, 2005" to "January 5th to February 11th, two thousand five",
      "the 4th of July" to "the 4th of July",
      "on 6 June 1944" to "on the 6th of June nineteen forty four",
      "from 12-14 May" to "from the 12th to the 14th of May",
      "Fri, 3 Oct" to "Friday, the 3rd of October",
      "Sat.-Sun., 10am-4pm" to "Saturday to Sunday, ten A M to four P M",
    )
    assertEquals("on the 3rd of April twenty twenty five", normalizer.normalize("on 3/4/2025", "en-GB"))
  }

  @Test
  fun saysTimesAndDurations() =
    check(
      "Wake me at 06:30." to "Wake me at six thirty A M.",
      "Open 08:00-17:30" to "Open eight A M to five thirty P M",
      "9-11am, then 1-2:30 p.m. today" to "nine to eleven A M, then one to two thirty P M today",
      "11-1pm" to "eleven A M to one P M",
      "from 2:00–2:45 PM" to "from two to two forty five P M",
      "between 9 and 10:30 AM" to "between nine and ten thirty A M",
      "Call at 5pm ET." to "Call at five P M Eastern time.",
      "The film lasted 2:15:00." to "The film lasted 2 hours, 15 minutes and 0 seconds.",
      "a 3:07 long song" to "a 3 minutes and 7 seconds long song",
      "It takes 1h30" to "It takes 1 hour 30 minutes",
      "a ratio of 4:3" to "a ratio of 4 to 3",
    )

  @Test
  fun saysMoney() =
    check(
      "\$1" to "1 dollar",
      "£0.01" to "1 penny",
      "\$1,299.00" to "one thousand two hundred ninety nine dollars",
      "€2.4m, \$3bn and £10k" to "2.4 million euros, 3 billion dollars and 10 thousand pounds",
      "\$5-\$10" to "5 to 10 dollars",
      "\$4.50-\$6" to "4 dollars and 50 cents to 6 dollars",
      "-\$20" to "minus 20 dollars",
      "20€ or 30 EUR" to "20 euros or 30 euros",
      "\$2 million" to "2 million dollars",
      "99¢" to "99 cents",
    )

  @Test
  fun saysCodesAndLongNumbers() =
    check(
      "Your code is 830142." to "Your code is eight three zero, one four two.",
      "Ticket AC-31077-Z" to "Ticket A C, three one zero seven seven, Z",
      "gate C3 and row 21F" to "gate C3 and row 21F",
      "Track it: 9400 1000 0000 0012 34" to "Track it: nine four zero zero, one zero zero zero, zero zero zero zero, zero zero one two, three four",
      "#7 of #3021" to "number 7 of number three zero two one",
      "a population of 83,200,000" to "a population of eighty three million two hundred thousand",
      "It has 2500 seats" to "It has two thousand five hundred seats",
      "the F-16 and a B2B deal on H2O" to "the F sixteen and a B to B deal on H two O",
    )

  @Test
  fun saysPhoneNumbers() =
    check(
      "Call (212) 555-0147" to "Call two one two, five five five, zero one four seven",
      "+44 7700 900461" to "plus four four, seven seven zero zero, nine zero zero, four six one",
      "Dial 911 now." to "Dial nine one one now.",
      "Text 40404 or 555-0199" to "Text four zero four zero four or five five five, zero one nine nine",
    )

  @Test
  fun saysAddressesAndFiles() =
    check(
      "Mail jo.doe@mail.example.org." to "Mail J O dot doe at mail dot example dot org.",
      "See https://www.example.com/a/b?c=1 now" to "See W W W dot example dot com now",
      "Open example.com/help." to "Open example dot com slash help.",
      "Saved to notes_2.txt" to "Saved to notes two dot T X T",
      "in /etc/hosts" to "in slash E T C slash hosts",
      "Use Node.js and/or ASP.NET" to "Use Node J S and/or ASP dot NET",
    )

  @Test
  fun saysVersions() =
    check(
      "Update to v3.12.1" to "Update to version 3 point 12 point 1",
      "Android 14 and Python 3.10" to "Android 14 and Python 3 point 10",
      "from 2.0 to 2.1" to "from 2 point zero to 2.1",
      "ping 192.168.1.20" to "ping one nine two dot one six eight dot 1 dot 20",
    )

  @Test
  fun saysUnitsFractionsAndArithmetic() =
    check(
      "a 5 km run is 5 km long" to "a 5 kilometer run is 5 kilometers long",
      "1 kg, 0.5 L, 20 m²" to "1 kilogram, 0.5 liters, 20 square meters",
      "90 km/h or 56 mph" to "90 kilometers per hour or 56 miles per hour",
      "He is 6'2\"" to "He is 6 foot 2",
      "speed × time, 3 m × 5 m" to "speed times time, 3 meters by 5 meters",
      "a 9×13 inch pan at 2x zoom" to "a 9 by 13 inch pan at 2 times zoom",
      "1/2 cup, 2 3/4 cups, ¼ tsp" to "one half cup, 2 and three quarters cups, one quarter teaspoon",
      "8/10 would rate it 9/10" to "8 out of 10 would rate it 9 out of 10",
      "3 + 4 = 7 and 9 − 2 = 7" to "3 plus 4 equals 7 and 9 minus 2 equals 7",
      "x² ≥ 4, ~50% done" to "x squared greater than or equal to 4, about 50 percent done",
      "22.4 kg/m² at 60 kWh/day" to "22.4 kilograms per square meter at 60 kilowatt hours per day",
      "wait 30s in the '90s" to "wait 30 seconds in the '90s",
      "between 5-7 mm" to "between 5 and 7 millimeters",
    )

  @Test
  fun saysAbbreviationsAndNumerals() =
    check(
      "Dr. Lee lives at 5 Elm Dr." to "Doctor Lee lives at 5 Elm Drive.",
      "St. Paul is on 3rd St. near the river" to "Saint Paul is on 3rd Street near the river",
      "on Main St. The bank" to "on Main Street. The bank",
      "Mount St. Helens and 12 Oak Rd. Apt 4" to "Mount Saint Helens and 12 Oak Road Apt 4",
      "Mr. and Mrs. Hart, Prof. Ito" to "Mister and Missus Hart, Professor Ito",
      "fruit, e.g. figs, etc." to "fruit, for example figs, etc.",
      "King Henry VIII and World War II" to "King Henry the 8th and World War 2",
      "No. 5 vs. no. 6" to "Number 5 versus number 6",
      "Q&A at AT&T" to "Q and A at AT and T",
    )

  @Test
  fun readsMarkdownAsProse() =
    check(
      "## Plan\n- **First**, `run` it\n- Then [stop](https://example.com/x)\n" to "Plan. First, run it. Then stop",
      "| A | B |\n|---|---|\n| 1 | 2 |" to "A, B. 1, 2",
      "Tom &amp; Jerry &lt;3<br>ok" to "Tom and Jerry less than 3 ok",
      "```\ncode\n```" to "",
      "---" to "",
    )

  @Test
  fun tellsWhereSpokenWordsComeFrom() {
    val text = "Pay \$5.20 by **3:00 PM**, Dr. Who 🎉"
    val spoken = normalizer.speak(text, "en-US")
    assertEquals("Pay 5 dollars and 20 cents by three P M, Doctor Who", spoken.text)
    fun source(word: String) = spoken.text.indexOf(word).let { i -> spoken.source(i, i + word.length) }.let { (a, b) -> text.substring(a, b) }
    assertEquals("Pay", source("Pay"))
    assertEquals("\$5.20", source("dollars"))
    assertEquals("by", source("by"))
    assertEquals("3:00 PM", source("three"))
    assertEquals("Dr.", source("Doctor"))
    assertEquals("Who", source("Who"))
  }

  @Test
  fun staysFastOnLongAndOddInput() {
    val start = System.nanoTime()
    for (s in listOf("a".repeat(20_000), "1".repeat(20_000), "1 ".repeat(5_000), "a.".repeat(5_000), "-".repeat(10_000), "1-".repeat(5_000), "*_".repeat(5_000), "/a".repeat(5_000), "<".repeat(5_000), "\uD83D", "")) normalizer.normalize(s, "en-US")
    assertTrue((System.nanoTime() - start) / 1e9 < 20)
  }
}
