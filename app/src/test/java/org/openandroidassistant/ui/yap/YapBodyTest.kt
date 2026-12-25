/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YapBodyTest {
  private val actor = YapActor(random = Random(1))
  private val yap = YapBody(actor).apply { layout(412f, 892f, 858f) }
  private val home = 412f / 2 - YAP_CENTER * 1.32f

  private fun YapBody.run(seconds: Float, fps: Int = 60, check: () -> Unit = {}) =
    repeat((seconds * fps).toInt()) {
      step(1f / fps)
      check()
    }

  @Test
  fun popsUpAndLandsAtHome() {
    yap.popUp()
    var highest = 892f
    yap.run(2f) { highest = minOf(highest, yap.y) }
    assertTrue("rose only to $highest", highest < 858f - 40f)
    assertEquals(858f, yap.y, 0.5f)
    assertEquals(home, yap.x, 5f)
    assertTrue(yap.onFloor)
  }

  @Test
  fun hopsHomeAfterBeingThrownAtAWall() {
    yap.popUp()
    yap.run(1.5f)
    yap.grab()
    yap.carryBy(80f, -400f)
    yap.run(0.4f)
    assertFalse(yap.release(1_400f, -300f))
    yap.run(4f) { assertTrue("left the screen at ${yap.x}", yap.x in 0f..412f) }
    assertEquals(home, yap.x, 5f)
    assertEquals(858f, yap.y, 0.5f)
  }

  @Test
  fun aHardThrowDownwardsLeaves() {
    yap.popUp()
    yap.run(1.5f)
    yap.grab()
    assertTrue(yap.release(0f, 1_800f))
    yap.run(1f)
    assertEquals(YapPlace.AWAY, yap.place)
  }

  @Test
  fun canComeBackWhileLeaving() {
    yap.popUp()
    yap.run(1.5f)
    yap.leave()
    yap.run(0.2f)
    yap.popUp()
    yap.run(2f)
    assertEquals(YapPlace.FLOOR, yap.place)
    assertEquals(858f, yap.y, 0.5f)
  }

  /** Slow frames (the on-device model is using the phone) mustn't make the springs blow up. */
  @Test
  fun survivesDroppedFrames() {
    yap.popUp()
    actor.mood = YapMood.STARTLED
    for (seconds in listOf(0.016f, 0.4f, 1.5f, 0.05f, 0.2f, 0.016f)) repeat(20) { yap.step(seconds) }
    actor.mood = YapMood.IDLE
    yap.run(3f, fps = 25)
    for (joint in Joint.entries) assertTrue("$joint = ${actor.shown[joint]}", abs(actor.shown[joint]) < 200f)
    assertEquals(858f, yap.y, 1f)
  }

  @Test
  fun staysPutWithAnimationsOff() {
    val still = YapBody(YapActor(calm = true), calm = true).apply { layout(412f, 892f, 858f) }
    still.popUp()
    still.step(0.016f)
    assertEquals(home, still.x, 0.01f)
    assertEquals(858f, still.y, 0.01f)
    still.leave()
    still.step(0.016f)
    assertEquals(YapPlace.AWAY, still.place)
  }

  @Test
  fun aNewPropWaitsForTheOldOneToBePutAway() {
    yap.popUp()
    actor.mood = YapMood.BUSY
    actor.prop = YapProp.CLOUD
    yap.run(1f)
    assertEquals(YapProp.CLOUD, actor.shownProp)
    actor.prop = YapProp.UMBRELLA
    yap.step(0.016f)
    assertEquals(YapProp.CLOUD, actor.shownProp)
    yap.run(1f)
    assertEquals(YapProp.UMBRELLA, actor.shownProp)
  }
}
