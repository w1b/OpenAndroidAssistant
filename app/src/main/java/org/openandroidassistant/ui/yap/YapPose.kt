/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import androidx.compose.ui.graphics.Color

/** Yap keeps his own colors whatever the wallpaper: he's always the same guy. */
object YapColors {
  val Body = Color(0xFFFF7A33)
  val Hand = Color(0xFFFF9C5E)
  val Ink = Color(0xFF131B33)
  val Tongue = Color(0xFFFF5468)
  val Blush = Color(0xFFFF5B2E)
  val Marks = Color(0xFFFFC53D)
  val MarksLight = Color(0xFFFFE09A)
  val MarksDark = Color(0xFFE59E12)
  val Blue = Color(0xFF6F83E8)
  val BlueLight = Color(0xFFB4C2FF)
  val BluePale = Color(0xFFDDE4FF)
  val Mint = Color(0xFF7FE0B8)
  val Paper = Color.White
}

/**
 * Everything about Yap that moves. Each joint has a resting value and its own spring, so any pose
 * can turn into any other mid-move. Lengths are in rig units: he's about 106 wide and 102 tall,
 * (0,0) is the tip of his tail where he touches the ground, and up is negative.
 */
enum class Joint(val rest: Float, val stiffness: Float = 250f, val damping: Float = 20f) {
  LEAN(0f, 170f, 13f),
  SCALE_X(1f, 420f, 15f),
  SCALE_Y(1f, 420f, 15f),
  /** The toe trails behind him when he moves. */
  TAIL_X(0f, 240f, 12f),
  TAIL_Y(0f, 240f, 12f),
  GAZE_X(0f, 420f, 34f),
  GAZE_Y(0f, 420f, 34f),
  // Each eye is one round-capped curve (start, control, end, width); the right one is mirrored.
  EYE_X0(0f), EYE_Y0(10f), EYE_CX(0f), EYE_CY(0f), EYE_X1(0f), EYE_Y1(-10f), EYE_WIDTH(12f),
  EYE_TILT(0f),
  /** 1 turns his face into the sound meter: the eyes are two of its five bars. */
  METER(0f, 300f, 24f),
  MOUTH(1f, 400f, 32f),
  MOUTH_OPEN(0f, 900f, 46f),
  MOUTH_WIDTH(9f),
  MOUTH_X(0f),
  SMILE(6f),
  BLUSH(0f),
  SHADES(0f, 260f, 19f),
  // Hands float: x, y, rotation, finger (1 points, -1 grips an edge), size.
  LEFT_X(-34f), LEFT_Y(-46f), LEFT_TURN(0f), LEFT_FINGER(0f), LEFT_SIZE(0f),
  RIGHT_X(62f), RIGHT_Y(-46f), RIGHT_TURN(0f), RIGHT_FINGER(0f), RIGHT_SIZE(0f),
  PROP_X(84f), PROP_Y(-48f), PROP_TURN(0f, 180f, 11f), PROP_SIZE(0f, 360f, 19f),
  /** The three yellow lines that burst off him. */
  MARKS(0f, 380f, 26f),
}

/** A value for every [Joint]. */
@JvmInline
value class Pose(val values: FloatArray) {
  operator fun get(joint: Joint): Float = values[joint.ordinal]

  operator fun set(joint: Joint, value: Float) {
    values[joint.ordinal] = value
  }

  fun set(other: Pose) {
    other.values.copyInto(values)
  }

  companion object {
    fun rest() = Pose(FloatArray(Joint.entries.size) { Joint.entries[it].rest })
  }
}

enum class Eyes(internal vararg val curve: Float) {
  OPEN(0f, 10f, 0f, 0f, 0f, -10f, 12f),
  WIDE(0f, 12f, 0f, 0f, 0f, -12f, 15f),
  DOT(0f, 2.5f, 0f, 0f, 0f, -2.5f, 12f),
  JOY(-8f, 4f, 0f, -12f, 8f, 4f, 7.5f),
  SHUT(-8f, -2f, 0f, 8f, 8f, -2f, 6.5f),
  SQUINT(-7f, -6f, 9f, 0f, -7f, 6f, 7f),
}

internal fun Pose.eyes(eyes: Eyes) = eyes.curve.forEachIndexed { i, v -> values[Joint.EYE_X0.ordinal + i] = v }

internal fun Pose.leftHand(x: Float, y: Float, turn: Float = 0f, finger: Float = 0f, size: Float = 1f) = hand(Joint.LEFT_X, x, y, turn, finger, size)

internal fun Pose.rightHand(x: Float, y: Float, turn: Float = 0f, finger: Float = 0f, size: Float = 1f) = hand(Joint.RIGHT_X, x, y, turn, finger, size)

private fun Pose.hand(first: Joint, vararg hand: Float) = hand.forEachIndexed { i, v -> values[first.ordinal + i] = v }

/**
 * How Yap feels. [looksAround] lets his gaze wander; [still] stops the fidgeting (reading an
 * approval, asleep, being carried).
 */
enum class YapMood(val looksAround: Boolean = false, val still: Boolean = false, build: Pose.() -> Unit) {
  IDLE(looksAround = true, build = {}),
  LISTENING(build = {
    set(Joint.METER, 1f)
    set(Joint.LEAN, 6f)
    rightHand(84f, -68f, 24f)
  }),
  STARTLED(build = {
    eyes(Eyes.WIDE)
    set(Joint.MOUTH_OPEN, 0.4f)
    set(Joint.MOUTH_WIDTH, 7f)
    set(Joint.SMILE, 3f)
    set(Joint.MARKS, 1f)
    leftHand(-52f, -78f, -30f)
    rightHand(80f, -80f, 30f)
  }),
  HUNGRY(build = {
    eyes(Eyes.WIDE)
    set(Joint.GAZE_Y, -7f)
    set(Joint.MOUTH_OPEN, 1f)
    set(Joint.MOUTH_WIDTH, 15f)
    set(Joint.SMILE, 5f)
    set(Joint.SCALE_Y, 1.07f)
    set(Joint.SCALE_X, 0.97f)
  }),
  GULP(build = {
    eyes(Eyes.SHUT)
    set(Joint.MOUTH_WIDTH, 6f)
    set(Joint.SMILE, 5f)
    set(Joint.SCALE_Y, 0.84f)
    set(Joint.SCALE_X, 1.12f)
    set(Joint.BLUSH, 0.8f)
  }),
  THINKING(build = {
    set(Joint.GAZE_X, 7f)
    set(Joint.GAZE_Y, -8f)
    set(Joint.MOUTH_WIDTH, 5f)
    set(Joint.MOUTH_X, 3f)
    set(Joint.SMILE, 0f)
    rightHand(43f, -22f, -14f, finger = 1f)
  }),
  /** Using the thing he's holding. */
  BUSY(build = {
    set(Joint.GAZE_X, 6f)
    set(Joint.GAZE_Y, -3f)
    set(Joint.MOUTH_WIDTH, 7f)
    set(Joint.SMILE, 3f)
  }),
  TALKING(looksAround = true, build = {
    leftHand(-54f, -38f, -12f)
    rightHand(86f, -60f, 26f)
  }),
  JOY(build = {
    eyes(Eyes.JOY)
    set(Joint.MOUTH_OPEN, 0.75f)
    set(Joint.MOUTH_WIDTH, 13f)
    set(Joint.BLUSH, 0.7f)
    leftHand(-52f, -90f, -24f)
    rightHand(80f, -92f, 24f)
  }),
  TICKLED(build = {
    eyes(Eyes.SQUINT)
    set(Joint.MOUTH_OPEN, 0.6f)
    set(Joint.MOUTH_WIDTH, 12f)
    set(Joint.BLUSH, 1f)
    leftHand(-20f, -30f, 30f)
    rightHand(48f, -30f, -30f)
  }),
  /** Holding something you have to decide on. No jokes. */
  SERIOUS(still = true, build = {
    set(Joint.MOUTH_WIDTH, 6f)
    set(Joint.SMILE, 1f)
  }),
  ASLEEP(still = true, build = {
    eyes(Eyes.SHUT)
    set(Joint.SCALE_Y, 0.87f)
    set(Joint.SCALE_X, 1.07f)
    set(Joint.MOUTH, 0.6f)
    set(Joint.MOUTH_WIDTH, 4f)
    set(Joint.SMILE, 0f)
    set(Joint.LEAN, -5f)
  }),
  WORRIED(build = {
    set(Joint.EYE_TILT, 22f)
    set(Joint.SMILE, -6f)
    set(Joint.MOUTH_WIDTH, 8f)
    set(Joint.SCALE_Y, 0.93f)
    set(Joint.SCALE_X, 1.04f)
    set(Joint.TAIL_X, 9f)
  }),
  SHRUG(build = {
    set(Joint.EYE_TILT, 9f)
    set(Joint.GAZE_Y, -4f)
    set(Joint.MOUTH_WIDTH, 7f)
    set(Joint.SMILE, -1f)
    leftHand(-60f, -58f, -60f)
    rightHand(88f, -58f, 60f)
  }),
  /** His eyes are his ears, so muted is hands over eyes. */
  MUTED(build = {
    set(Joint.MOUTH_WIDTH, 6f)
    set(Joint.SMILE, 3f)
    leftHand(-1f, -70f, 24f, size = 1.2f)
    rightHand(29f, -70f, -24f, size = 1.2f)
  }),
  CARRIED(still = true, build = {
    eyes(Eyes.WIDE)
    set(Joint.MOUTH_OPEN, 0.55f)
    set(Joint.MOUTH_WIDTH, 7f)
    set(Joint.SMILE, 2f)
    set(Joint.SCALE_Y, 1.1f)
    set(Joint.SCALE_X, 0.93f)
    leftHand(-50f, -82f, -40f)
    rightHand(78f, -84f, 40f)
  });

  internal val pose: Pose = Pose.rest().apply(build)
}
