/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

class YapActorTest {
  /** How far his eyes get from where the mood puts them, over half a minute, once he has settled into it. */
  private fun eyeMovement(mood: YapMood): Float {
    val actor = YapActor(random = Random(7))
    actor.mood = mood
    repeat(120) { actor.step(1 / 60f) }
    val joints = listOf(Joint.EYE_Y0, Joint.EYE_CY, Joint.EYE_Y1)
    var most = 0f
    repeat(1_800) {
      actor.step(1 / 60f)
      for (joint in joints) most = maxOf(most, abs(actor.shown[joint] - mood.pose[joint]))
    }
    return most
  }

  @Test fun blinksWithHisEyesOpen() = assertTrue(eyeMovement(YapMood.IDLE) > 5f)

  @Test
  fun neverBlinksWithHisEyesClosed() {
    for (mood in listOf(YapMood.ASLEEP, YapMood.JOY, YapMood.TICKLED, YapMood.GULP)) {
      val moved = eyeMovement(mood)
      assertTrue("$mood: eyes moved by $moved", moved < 0.1f)
    }
  }
}
