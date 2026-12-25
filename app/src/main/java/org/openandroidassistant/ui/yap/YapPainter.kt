/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val BODY_X = 14f
private const val BODY_Y = -60f
private const val BODY_HALF_W = 53f
private const val BODY_HALF_H = 42f

/** Which part of him to draw: his hands go in front of a card he's holding, the rest behind it. */
enum class YapLayer { ALL, BEHIND, HANDS }

/** Draws a [Pose]. Keeps its paths between frames, so drawing him doesn't allocate much. */
class YapPainter {
  private val tail = Path()
  private val line = Path()
  private val mouth = Path()
  private val tongue = Path()

  /** [origin] is where his tail touches the ground, [unit] the size of one rig unit, in pixels. */
  fun draw(scope: DrawScope, pose: Pose, prop: YapProp?, meter: FloatArray, snore: Float, origin: Offset, unit: Float, layer: YapLayer = YapLayer.ALL) =
    with(scope) {
      withTransform({
        translate(origin.x, origin.y)
        scale(unit, unit, Offset.Zero)
      }) {
        if (layer != YapLayer.HANDS) {
          withTransform({
            rotate(pose[Joint.LEAN], Offset.Zero)
            scale(pose[Joint.SCALE_X], pose[Joint.SCALE_Y], Offset.Zero)
          }) {
            body(pose)
            face(pose, meter)
            if (snore > 0.02f) snore(pose, snore)
          }
          prop?.let { prop(it, pose[Joint.PROP_X], pose[Joint.PROP_Y], pose[Joint.PROP_TURN], pose[Joint.PROP_SIZE]) }
        }
        if (layer != YapLayer.BEHIND) {
          hand(pose, Joint.LEFT_X, mirrored = true)
          hand(pose, Joint.RIGHT_X, mirrored = false)
        }
        if (layer != YapLayer.HANDS) marks(pose[Joint.MARKS])
      }
    }

  private fun DrawScope.body(p: Pose) {
    val tx = p[Joint.TAIL_X]
    val ty = p[Joint.TAIL_Y]
    tail.rewind()
    tail.moveTo(-24f, -32f)
    tail.cubicTo(-20f, -17f, -22f + tx * 0.5f, -9f + ty * 0.5f, -30f + tx, -4f + ty)
    tail.quadraticTo(-33f + tx, -0.5f + ty, -27f + tx, -1f + ty)
    tail.cubicTo(-8f + tx * 0.5f, ty * 0.5f, 7f, -8f, 15f, -23f)
    tail.close()
    drawPath(tail, YapColors.Body)
    drawPath(tail, YapColors.Body, style = round(5f))
    drawPath(BODY, YapColors.Body)
  }

  private fun DrawScope.face(p: Pose, meter: FloatArray) {
    val fx = BODY_X + p[Joint.GAZE_X]
    val fy = BODY_Y - 5f + p[Joint.GAZE_Y]
    val w = p[Joint.METER].coerceIn(0f, 1f)
    val blush = p[Joint.BLUSH]
    if (blush > 0.02f) {
      val color = YapColors.Blush.copy(alpha = (0.55f * blush).coerceIn(0f, 1f))
      drawCircle(color, 6.5f, Offset(fx - 33f, fy + 15f))
      drawCircle(color, 6.5f, Offset(fx + 33f, fy + 15f))
    }
    eye(p, fx, fy, -1f, w, meter[1])
    eye(p, fx, fy, 1f, w, meter[3])
    if (w > 0.02f) {
      for (i in 0..2) {
        val half = (3f + 17f * meter[i * 2]) * w
        val x = fx + (i - 1) * 30f
        drawLine(YapColors.Ink, Offset(x, fy + 5f - half), Offset(x, fy + 5f + half), 8.5f * w, StrokeCap.Round)
      }
    }
    val m = p[Joint.MOUTH] * (1 - w)
    if (m > 0.02f) mouth(p, fx + p[Joint.MOUTH_X], fy + 20f, m)
    val shades = p[Joint.SHADES]
    if (shades > 0.02f) shades(fx, fy - 46f * (1 - shades), min(1f, shades * 1.6f))
  }

  /** An eye, or with [w] = 1 a bar of the meter at [level]. */
  private fun DrawScope.eye(p: Pose, fx: Float, fy: Float, side: Float, w: Float, level: Float) {
    fun mix(v: Float, bar: Float) = v + (bar - v) * w
    val half = 3f + 17f * level
    withTransform({
      translate(fx + side * mix(17f, 15f), fy + 5f * w)
      scale(-side, 1f, Offset.Zero)
      rotate(p[Joint.EYE_TILT] * (1 - w), Offset.Zero)
    }) {
      line.rewind()
      line.moveTo(mix(p[Joint.EYE_X0], 0f), mix(p[Joint.EYE_Y0], half))
      line.quadraticTo(mix(p[Joint.EYE_CX], 0f), mix(p[Joint.EYE_CY], 0f), mix(p[Joint.EYE_X1], 0f), mix(p[Joint.EYE_Y1], -half))
      drawPath(line, YapColors.Ink, style = round(mix(p[Joint.EYE_WIDTH], 8.5f).coerceAtLeast(0f)))
    }
  }

  private fun DrawScope.mouth(p: Pose, x: Float, y: Float, size: Float) {
    val open = p[Joint.MOUTH_OPEN].coerceAtLeast(0f)
    val half = p[Joint.MOUTH_WIDTH]
    val upper = p[Joint.SMILE] * (1 - open * 0.75f)
    val lower = p[Joint.SMILE] + open * 30f
    withTransform({
      translate(x, y)
      scale(size, size, Offset.Zero)
    }) {
      mouth.rewind()
      mouth.moveTo(-half, 0f)
      mouth.quadraticTo(0f, upper, half, 0f)
      mouth.quadraticTo(0f, lower, -half, 0f)
      mouth.close()
      if (open > 0.03f) drawPath(mouth, YapColors.Ink)
      drawPath(mouth, YapColors.Ink, style = round(5f))
      if (open > 0.25f) {
        val t = half * 0.62f
        val top = upper * 0.3f + (lower - upper) * 0.3f
        tongue.rewind()
        tongue.moveTo(-t, top)
        tongue.quadraticTo(0f, top - 4f * open, t, top)
        tongue.quadraticTo(0f, lower * 0.8f + 2f, -t, top)
        tongue.close()
        drawPath(tongue, YapColors.Tongue)
      }
    }
  }

  private fun DrawScope.shades(x: Float, y: Float, alpha: Float) {
    val dark = Color(0xFF0B1022).copy(alpha = alpha.coerceIn(0f, 1f))
    drawLine(dark, Offset(x - 38f, y - 6f), Offset(x + 38f, y - 6f), 5f, StrokeCap.Round)
    for (side in floatArrayOf(-18f, 18f)) {
      drawRoundRect(dark, Offset(x + side - 15.5f, y - 9f), Size(31f, 23f), CornerRadius(10f))
      drawLine(YapColors.BlueLight.copy(alpha = alpha.coerceIn(0f, 1f)), Offset(x + side - 7f, y + 3f), Offset(x + side - 1f, y - 3f), 3.4f, StrokeCap.Round)
    }
  }

  /** The snore bubble doubles as the loading bar: it grows until the model is ready, then pops. */
  private fun DrawScope.snore(p: Pose, amount: Float) {
    val r = 5f + 20f * amount
    val c = Offset(BODY_X + p[Joint.GAZE_X] + 12f + r * 0.8f, BODY_Y + 15f + p[Joint.GAZE_Y] + r * 0.35f)
    drawCircle(YapColors.BluePale.copy(alpha = 0.92f), r, c)
    line.rewind()
    line.moveTo(c.x - r * 0.55f, c.y - r * 0.05f)
    line.quadraticTo(c.x - r * 0.5f, c.y - r * 0.55f, c.x, c.y - r * 0.62f)
    drawPath(line, YapColors.Paper, style = round(3.2f))
  }

  private fun DrawScope.hand(p: Pose, first: Joint, mirrored: Boolean) {
    val i = first.ordinal
    val finger = p.values[i + 3]
    val size = p.values[i + 4]
    if (size < 0.02f) return
    withTransform({
      translate(p.values[i], p.values[i + 1])
      rotate(p.values[i + 2], Offset.Zero)
      scale(if (mirrored) -size else size, size, Offset.Zero)
    }) {
      if (finger < -0.5f) {
        // Gripping an edge: only the fingertips show over it.
        for (f in -1..1) drawLine(YapColors.Hand, Offset(f * 10f, -6f), Offset(f * 10f, if (f == 0) 8f else 6f), 9.4f, StrokeCap.Round)
        return@withTransform
      }
      drawLine(YapColors.Hand, Offset(-6f, 6f), Offset(-15f, -1f), 8f, StrokeCap.Round)
      if (finger > 0.02f) drawLine(YapColors.Hand, Offset(1f, -8f), Offset(1f, -10f - 15f * finger), 9f, StrokeCap.Round)
      drawPath(PALM, YapColors.Hand)
    }
  }

  /** Also drawn on its own, when something he threw is in the air. */
  fun DrawScope.prop(prop: YapProp, x: Float, y: Float, turn: Float, size: Float) {
    if (size < 0.02f) return
    withTransform({
      translate(x, y)
      rotate(turn, Offset.Zero)
      scale(size, size, Offset.Zero)
    }) {
      for (part in prop.parts) {
        if (part.width > 0f) drawPath(part.path, part.color, style = round(part.width)) else drawPath(part.path, part.color)
      }
    }
  }

  private fun DrawScope.marks(amount: Float) {
    if (amount < 0.02f) return
    withTransform({
      translate(66f, -100f)
      rotate(40f, Offset.Zero)
    }) {
      for (i in -1..1) {
        val a = i * 40f * PI.toFloat() / 180f
        val from = if (i == 0) 18f else 17f
        val to = from + (if (i == 0) 20f else 12f) * amount
        drawLine(YapColors.Marks, Offset(sin(a) * from, -cos(a) * from), Offset(sin(a) * to, -cos(a) * to), 9.5f * min(1f, amount * 2), StrokeCap.Round)
      }
    }
  }

  private fun round(width: Float) = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round)

  private companion object {
    val BODY =
      Path().apply {
        val k = 0.7f
        val (x, y) = BODY_X to BODY_Y
        val (a, b) = BODY_HALF_W to BODY_HALF_H
        moveTo(x, y - b)
        cubicTo(x + a * k, y - b, x + a, y - b * k, x + a, y)
        cubicTo(x + a, y + b * k, x + a * k, y + b, x, y + b)
        cubicTo(x - a * k, y + b, x - a, y + b * k, x - a, y)
        cubicTo(x - a, y - b * k, x - a * k, y - b, x, y - b)
        close()
      }
    val PALM =
      Path().apply {
        moveTo(1f, -14f)
        cubicTo(9f, -14f, 12.5f, -9f, 12.5f, -1f)
        cubicTo(12.5f, 8f, 8.5f, 13f, 1f, 13f)
        cubicTo(-6.5f, 13f, -10f, 8f, -10f, 0f)
        cubicTo(-10f, -9f, -7f, -14f, 1f, -14f)
        close()
      }
  }
}
