/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pixels don't matter to him: everything here is in dp. */
private const val GRAVITY = 4_200f
private const val HOP_HOME = 640f
/** How far his middle is from his toe, in rig units. */
const val YAP_CENTER = 14f
/** How tall he is, in rig units. */
const val YAP_HEIGHT = 102f

enum class YapPlace {
  /** Not on screen. */
  AWAY,
  /** On his feet, or in the air on his way to them. */
  FLOOR,
  /** In your hand. */
  CARRIED,
  /** Behind a card, holding it up. */
  HOLDING,
  /** On his way out through the bottom of the screen. */
  LEAVING,
}

/**
 * Where Yap is: gravity, bouncing off the walls, being carried and thrown, and hopping back home
 * on his tail. Knows nothing about the assistant.
 */
class YapBody(val actor: YapActor, private val calm: Boolean = false) {
  var place = YapPlace.AWAY
    private set
  /** Where his toe is. */
  var x = 0f
    private set
  var y = 0f
    private set
  /** Size of one rig unit in dp; springs toward [unitGoal]. */
  var unit = 1.32f
    private set
  var unitGoal = 1.32f

  private var vx = 0f
  private var vy = 0f
  private var unitVelocity = 0f
  private var toX = 0f
  private var toY = 0f
  private var width = 412f
  private var height = 892f
  private var floor = 858f

  private val home: Float
    get() = width / 2 - YAP_CENTER * unitGoal

  val onFloor: Boolean
    get() = place == YapPlace.FLOOR && y >= floor - 4f

  /** The middle of his face. */
  val mouthX: Float
    get() = x + YAP_CENTER * unit

  val mouthY: Float
    get() = y - 45f * unit

  fun layout(width: Float, height: Float, floor: Float) {
    val moved = floor - this.floor
    // The keyboard opening or closing under him carries him along.
    if (place == YapPlace.FLOOR && moved < 0 && y > floor) {
      y = floor
      vy = 0f
    }
    this.width = width
    this.height = height
    this.floor = floor
  }

  /** Jumps up from below the screen. */
  fun popUp() = enter(home, height + YAP_HEIGHT * unitGoal, -jumpTo(height - floor + YAP_HEIGHT * unitGoal + 80f), unitGoal)

  /** Falls in from the top. */
  fun dropIn() = enter(home, -10f, 0f, unitGoal)

  /** Hops out of something on screen at ([fromX], [fromY]), growing as he goes. */
  fun hopOutOf(fromX: Float, fromY: Float) = enter(fromX - YAP_CENTER * 0.25f, min(fromY, floor - 8f), -900f, 0.3f)

  private fun enter(x: Float, y: Float, vy: Float, unit: Float) {
    place = YapPlace.FLOOR
    this.x = x
    this.y = y
    vx = 0f
    this.vy = vy
    this.unit = unit
    unitVelocity = 0f
  }

  fun hop(speed: Float = 520f) {
    if (calm || !onFloor) return
    actor.kick(Joint.SCALE_Y, -2.4f)
    vy = -speed
  }

  fun leave() {
    if (place == YapPlace.AWAY || place == YapPlace.LEAVING) return
    // A small hop: what's underneath can't be touched until he's gone.
    if (place != YapPlace.CARRIED) vy = -260f
    place = YapPlace.LEAVING
  }

  /** Holds up a card this wide by its top edge. */
  fun hold(edgeY: Float, cardWidth: Float) {
    if (place != YapPlace.HOLDING) vy = -500f
    place = YapPlace.HOLDING
    toX = home
    toY = edgeY + GRIP_HEIGHT * unitGoal
    actor.grip = (cardWidth / 2 - 56f) / unitGoal
  }

  fun letGo() {
    if (place != YapPlace.HOLDING) return
    place = YapPlace.FLOOR
    vy = -380f
  }

  fun grab() {
    place = YapPlace.CARRIED
    toX = x
    toY = y
  }

  fun carryBy(dx: Float, dy: Float) {
    toX += dx
    toY += dy
  }

  /** Lets him go at this speed. True when that throws him off the bottom of the screen. */
  fun release(speedX: Float, speedY: Float): Boolean {
    vx = speedX.coerceIn(-1_500f, 1_500f)
    vy = speedY.coerceIn(-1_900f, 1_900f)
    val thrownOff = speedY > 1_100f || toY > height + 24f
    place = if (thrownOff) YapPlace.LEAVING else YapPlace.FLOOR
    return thrownOff
  }

  fun step(seconds: Float) {
    if (place == YapPlace.AWAY) return
    val dt = min(seconds, 0.05f)
    if (calm) settle() else repeat(4) { move(dt / 4) }
    unitVelocity += ((unitGoal - unit) * 210f - unitVelocity * 20f) * dt
    unit += unitVelocity * dt
    if (calm) unit = unitGoal
    val airborne = place == YapPlace.FLOOR && y < floor - 2f
    val moving = airborne || place == YapPlace.CARRIED
    actor.toeX = if (moving) (-vx * 0.018f).coerceIn(-12f, 12f) else 0f
    actor.toeY = if (moving) (3f - vy * 0.008f).coerceIn(-8f, 11f) else 0f
    actor.leanOverride =
      when {
        place == YapPlace.CARRIED -> (vx * 0.03f).coerceIn(-34f, 34f)
        airborne -> (vx * 0.02f).coerceIn(-16f, 16f)
        else -> null
      }
    actor.step(seconds)
  }

  /** Animations are off: he's simply where he belongs. */
  private fun settle() {
    when (place) {
      YapPlace.LEAVING -> place = YapPlace.AWAY
      YapPlace.FLOOR -> {
        x = home
        y = floor
      }
      else -> {
        x = toX
        y = toY
      }
    }
    vx = 0f
    vy = 0f
  }

  private fun move(dt: Float) {
    if (place == YapPlace.CARRIED || place == YapPlace.HOLDING) {
      val (stiffness, damping) = if (place == YapPlace.CARRIED) 900f to 46f else 260f to 21f
      vx += ((toX - x) * stiffness - vx * damping) * dt
      vy += ((toY - y) * stiffness - vy * damping) * dt
      x += vx * dt
      y += vy * dt
      return
    }
    vy += GRAVITY * dt
    x += vx * dt
    y += vy * dt
    if (place == YapPlace.LEAVING) {
      if (y > height + (YAP_HEIGHT + 24f) * unit) place = YapPlace.AWAY
      return
    }
    val left = 34f * unit
    val right = width - 62f * unit
    if ((x < left && vx < 0) || (x > right && vx > 0)) {
      x = x.coerceIn(left, max(left, right))
      vx *= -0.55f
      actor.kick(Joint.SCALE_X, -3f)
      actor.kick(Joint.SCALE_Y, 2.4f)
    }
    if (y >= floor && vy > 0) land()
  }

  private fun land() {
    val speed = vy
    y = floor
    if (speed > 260f) {
      actor.kick(Joint.SCALE_Y, -speed * 0.0052f)
      actor.kick(Joint.SCALE_X, speed * 0.0042f)
      actor.kick(Joint.LEAN, vx * 0.12f)
    }
    val away = home - x
    if (abs(away) > 5f) {
      vy = -HOP_HOME
      vx = (away / (2 * HOP_HOME / GRAVITY)).coerceIn(-430f, 430f)
    } else {
      vy = if (speed > 900f) -speed * 0.24f else 0f
      vx = 0f
    }
  }

  private fun jumpTo(rise: Float) = kotlin.math.sqrt(2 * GRAVITY * rise)
}
