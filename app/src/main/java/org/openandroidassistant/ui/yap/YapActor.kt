/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private const val STEPS = 3
private const val MAX_FRAME_S = 0.04f
/** Where the edge of a card he's holding is, above his toe: right under his eyes. */
const val GRIP_HEIGHT = 44f

/**
 * Gives a pose a pulse. Every joint is on a spring toward the current mood, and what's live (the
 * mic, his voice, blinking, breathing) goes on top each frame.
 *
 * [calm] is for people who turned animations off: he takes each pose at once and doesn't fidget.
 */
class YapActor(private val calm: Boolean = false, private val random: Random = Random.Default) {
  var mood = YapMood.IDLE
  var prop: YapProp? = null
  /** Sunglasses, for sunny weather. */
  var shades = false
  /** How loud he is right now, 0..1: opens his mouth. */
  var voice = 0f
  /** How loud you are right now, 0..1: moves the meter. */
  var hearing = 0f
  /** Half the width of the card he's holding, in rig units; his fingers go over its edge. 0: none. */
  var grip = 0f
  /** The snore bubble's size, 0..1. */
  var snore = 0f

  /** What to draw: the springs plus everything live. */
  val shown = Pose.rest()
  val meter = FloatArray(5) { 0.03f }
  var shownProp: YapProp? = null
    private set
  var shownSnore = 0f
    private set

  private val current = Pose.rest()
  private val velocity = FloatArray(Joint.entries.size)
  private val goal = Pose.rest()
  /** Set by the physics each frame: how he leans and drags his toe while moving. */
  internal var leanOverride: Float? = null
  internal var toeX = 0f
  internal var toeY = 0f

  private var time = random.nextFloat() * 9f
  private var mouth = 0f
  private var blinkAt = -1f
  private var nextBlink = time + 1.5f
  private var nextLook = time + 1f
  private var lookX = 0f
  private var lookY = 0f

  /** Pushes a joint: squashes, wobbles, landings. */
  fun kick(joint: Joint, amount: Float) {
    if (!calm) velocity[joint.ordinal] += amount
  }

  /** Puts a joint somewhere at once, e.g. no leftover surprise when he enters. */
  fun snap(joint: Joint, value: Float) {
    current[joint] = value
    velocity[joint.ordinal] = 0f
  }

  fun step(seconds: Float) {
    val dt = min(seconds, MAX_FRAME_S)
    time += dt
    aim()
    val sub = dt / STEPS
    repeat(STEPS) {
      for (joint in JOINTS) {
        val i = joint.ordinal
        if (calm) {
          current.values[i] = goal.values[i]
        } else {
          velocity[i] += ((goal.values[i] - current.values[i]) * joint.stiffness - velocity[i] * joint.damping) * sub
          current.values[i] += velocity[i] * sub
        }
      }
    }
    dress(dt)
  }

  /** Where every joint is heading: the mood, then what he's holding. */
  private fun aim() {
    goal.set(mood.pose)
    if (mood.looksAround && !calm) {
      if (time > nextLook) {
        val ahead = random.nextFloat() < 0.4f
        lookX = if (ahead) 0f else random.nextFloat() * 14f - 7f
        lookY = if (ahead) 0f else random.nextFloat() * 8f - 5f
        nextLook = time + 0.9f + random.nextFloat() * 1.9f
      }
      goal[Joint.GAZE_X] += lookX
      goal[Joint.GAZE_Y] += lookY
    }
    if (shades) {
      goal[Joint.SHADES] = 1f
      goal.eyes(Eyes.DOT)
    }
    if (mood == YapMood.SERIOUS && grip > 0f) {
      goal.leftHand(YAP_CENTER - grip, -GRIP_HEIGHT, finger = -1f, size = 1.1f)
      goal.rightHand(YAP_CENTER + grip, -GRIP_HEIGHT, finger = -1f, size = 1.1f)
    }
    goal[Joint.TAIL_X] += toeX
    goal[Joint.TAIL_Y] += toeY
    leanOverride?.let { goal[Joint.LEAN] = it }

    val wanted = prop
    if (wanted != shownProp) {
      // Put the old one away before taking out the new one.
      if (shownProp == null || current[Joint.PROP_SIZE] < 0.06f || calm) {
        shownProp = wanted
        if (wanted != null) {
          val hold = holdFor(wanted)
          snap(Joint.PROP_SIZE, 0f)
          snap(Joint.PROP_X, hold.x - 30f)
          snap(Joint.PROP_Y, hold.y + 24f)
          snap(Joint.PROP_TURN, -50f)
        }
      } else {
        goal[Joint.PROP_SIZE] = 0f
      }
    }
    val held = shownProp ?: return
    val hold = holdFor(held)
    goal[Joint.PROP_X] = hold.x
    goal[Joint.PROP_Y] = hold.y
    goal[Joint.PROP_TURN] = hold.turn
    if (held == wanted) {
      goal[Joint.PROP_SIZE] = hold.size
      goal.hold(Joint.RIGHT_X, hold.hand)
      hold.otherHand?.let { goal.hold(Joint.LEFT_X, it) }
    }
  }

  private fun holdFor(prop: YapProp) = if (mood == YapMood.TALKING || mood == YapMood.IDLE) prop.aside else prop.hold

  private fun Pose.hold(first: Joint, hand: FloatArray) {
    val i = first.ordinal
    values[i] = hand[0]
    values[i + 1] = hand[1]
    values[i + 2] = hand[2]
    values[i + 3] = hand.getOrElse(3) { 0f }
    values[i + 4] = 1f
  }

  /** Closed eyes are drawn as arcs, so they start off to the side: there's no lid left to blink. */
  private val eyesOpen: Boolean
    get() = goal[Joint.EYE_X0] == 0f && abs(current[Joint.EYE_X0]) < 1.5f

  /** The live layer: breathing, blinking, talking, hearing. */
  private fun dress(dt: Float) {
    shown.set(current)
    if (!calm) {
      if (time > nextBlink) {
        blinkAt = time
        nextBlink = time + if (random.nextFloat() < 0.2f) 0.28f else 1.8f + random.nextFloat() * 2.8f
      }
      val blink = (time - blinkAt) / 0.15f
      if (blink in 0f..1f && eyesOpen) {
        val lid = max(0.12f, abs(blink * 2 - 1))
        shown[Joint.EYE_Y0] *= lid
        shown[Joint.EYE_CY] *= lid
        shown[Joint.EYE_Y1] *= lid
      }
      val asleep = mood == YapMood.ASLEEP
      val breath = sin(time * if (asleep) 1.9f else 2.6f) * if (asleep) 0.03f else if (mood.still) 0.004f else 0.014f
      shown[Joint.SCALE_Y] *= 1 + breath
      shown[Joint.SCALE_X] *= 1 - breath * 0.7f
      if (!mood.still) {
        shown[Joint.LEFT_Y] += sin(time * 2.6f + 1f) * 1.6f
        shown[Joint.RIGHT_Y] += sin(time * 2.6f) * 1.6f
      }
    }
    mouth += (voice - mouth) * min(1f, dt * 26f)
    if (mouth > 0.02f) {
      shown[Joint.MOUTH_OPEN] = max(shown[Joint.MOUTH_OPEN], mouth * 0.85f)
      shown[Joint.MOUTH_WIDTH] += mouth * 3f
      if (!calm) {
        shown[Joint.SCALE_Y] *= 1 + mouth * 0.05f
        shown[Joint.SCALE_X] *= 1 - mouth * 0.025f
        shown[Joint.GAZE_Y] -= mouth * 1.5f
        if (!mood.still) {
          shown[Joint.LEFT_Y] -= mouth * 5f
          shown[Joint.RIGHT_Y] -= mouth * if (shownProp == null) 9f else 4f
          shown[Joint.PROP_Y] -= if (shownProp == null) 0f else mouth * 4f
          shown[Joint.LEAN] += sin(time * 5.2f) * 2.2f * min(1f, mouth * 2)
        }
      }
    }
    for (i in meter.indices) {
      val wobble = if (calm) 1f else 0.72f + 0.4f * sin(time * (9f + i * 2.7f) + i * 1.9f)
      val to = (hearing * METER_SHAPE[i] * wobble).coerceIn(0.03f, 1f)
      meter[i] += (to - meter[i]) * min(1f, dt * if (to > meter[i]) 30f else 11f)
    }
    shownSnore = snore * if (calm) 1f else 1 + sin(time * 1.9f) * 0.1f
  }

  private companion object {
    val JOINTS = Joint.entries.toTypedArray()
    val METER_SHAPE = floatArrayOf(0.5f, 0.9f, 0.65f, 1f, 0.45f)
  }
}
