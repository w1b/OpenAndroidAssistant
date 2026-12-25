/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLoudnessTest {
  private val rate = 24_000

  private fun tone(ms: Int, amplitude: Double): ByteArray {
    val out = ByteArray(rate * ms / 1000 * 2)
    for (i in 0 until out.size / 2) {
      val s = (sin(2 * PI * 220 * i / rate) * amplitude * 32767).toInt()
      out[2 * i] = s.toByte()
      out[2 * i + 1] = (s shr 8).toByte()
    }
    return out
  }

  private fun frame(ms: Int) = rate * ms / 1000L

  @Test
  fun readsWhatIsPlayingNotWhatWasWritten() {
    val loudness = PlaybackLoudness(rate)
    loudness.append(tone(200, 0.3))
    loudness.append(tone(200, 0.0))
    loudness.append(tone(200, 0.05))
    assertTrue(loudness.at(frame(100)) > 0.8f)
    assertEquals(0f, loudness.at(frame(300)))
    val quiet = loudness.at(frame(500))
    assertTrue("$quiet", quiet in 0.2f..0.7f)
    assertEquals("nothing left", 0f, loudness.at(frame(700)))
  }

  @Test
  fun silentBeforeItStartsAndAfterClearing() {
    val loudness = PlaybackLoudness(rate)
    loudness.append(tone(100, 0.3))
    assertEquals(0f, loudness.at(-1))
    loudness.clear()
    assertEquals(0f, loudness.at(frame(50)))
    loudness.append(tone(100, 0.3))
    assertTrue(loudness.at(frame(50)) > 0.8f)
  }
}
