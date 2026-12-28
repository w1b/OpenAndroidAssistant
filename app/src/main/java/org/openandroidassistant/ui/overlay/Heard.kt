/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

private const val FLOOR_DB = -50f
private const val CEILING_DB = -18f
private const val TRAIL_SAMPLE_S = 0.11f
private const val TRAIL_BARS = 56
private const val FLY_MS = 330
/** All the words are in his mouth by now, however many there are. */
private const val MAX_EAT_MS = 620

/**
 * The sound of what you're saying, for models that hear you directly: there's no transcript, so
 * this is what builds up above Yap, and what he eats.
 */
@Stable
class SoundTrail {
  val bars = mutableStateListOf<Float>()
  private var peak = 0f
  private var time = 0f

  fun hear(level: Float, seconds: Float) {
    peak = max(peak, level)
    time += seconds
    if (time < TRAIL_SAMPLE_S) return
    // It starts when you do.
    if (bars.isNotEmpty() || peak > 0.3f) bars.appendRolling(peak, TRAIL_BARS)
    peak = 0f
    time = 0f
  }

  fun clear() {
    bars.clear()
    peak = 0f
    time = 0f
  }
}

/** Something you said, on its way into Yap. */
class Mouthful(val id: Long, val text: String?, val bars: List<Float>) {
  private val pieces = text?.split(Regex("\\s+"))?.count { it.isNotEmpty() } ?: bars.size
  val stagger = if (pieces <= 1) 0f else min(26f, (MAX_EAT_MS - FLY_MS).toFloat() / (pieces - 1))
  val durationMs: Int = (FLY_MS + stagger * (pieces - 1).coerceAtLeast(0)).toInt()
}

/**
 * What the assistant hears: the live transcript, or the shape of your voice. When the turn ends
 * it's a [mouthful], and flies into Yap's mouth piece by piece.
 *
 * [room]: how much space above [bottom] is clear of what's already on screen, in pixels. That
 * moves up out of the way, and nothing is drawn where it hasn't left yet.
 */
@Composable
fun Heard(
  transcript: String,
  trail: SoundTrail,
  mouthful: Mouthful?,
  width: Dp,
  maxHeight: Dp,
  bottom: Dp,
  room: () -> Float,
  mouth: () -> Offset,
  onHeight: (Dp) -> Unit,
  onEaten: () -> Unit,
  calm: Boolean,
  modifier: Modifier = Modifier,
) {
  // Room for every word of a request, so they're measured once and not on every frame.
  val measurer = rememberTextMeasurer(cacheSize = 128)
  val color = MaterialTheme.colorScheme.onSurface
  val accent = MaterialTheme.colorScheme.primary
  val density = LocalDensity.current
  val eating = remember(mouthful?.id) { Animatable(0f) }
  LaunchedEffect(mouthful?.id) {
    if (mouthful == null) return@LaunchedEffect
    eating.animateTo(mouthful.durationMs.toFloat(), tween(mouthful.durationMs, easing = LinearEasing))
    onEaten()
  }
  val text = if (mouthful != null) mouthful.text.orEmpty() else transcript
  val style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center, color = color, lineBreak = LineBreak.Heading)
  // One layout for drawing it and for making room for it.
  val layout =
    remember(text, style, width, maxHeight, density) {
      if (text.isBlank()) null else with(density) { measurer.fit(text, style, (width - 48.dp).roundToPx(), maxHeight.roundToPx()) }
    }
  val live = remember(calm) { LiveWords(calm) }
  var frame by remember { mutableLongStateOf(0L) }
  remember(layout) { live.update(layout) }
  LaunchedEffect(layout) {
    var last = 0L
    do {
      val moving = withFrameNanos { now ->
        val more = live.step(if (last == 0L) 0.016f else (now - last) / 1e9f)
        last = now
        frame = now
        more
      }
    } while (moving)
  }
  val height =
    when {
      layout != null -> with(density) { layout.size.height.toDp() }
      trail.bars.isNotEmpty() || mouthful != null -> TRAIL_HEIGHT
      else -> 0.dp
    }
  SideEffect { onHeight(height) }

  Canvas(
    modifier.fillMaxSize().semantics {
      if (text.isNotEmpty()) contentDescription = text
    }
  ) {
    val base = size.height - bottom.toPx()
    // Follows him every frame, so only look while there's something to eat.
    val to = if (mouthful != null) mouth() else Offset.Zero
    if (layout != null && mouthful != null) {
      eatWords(mouthful, eating.value, layout, measurer, Offset((size.width - layout.size.width) / 2, base - layout.size.height), to)
    } else if (layout != null) {
      frame
      drawWords(live, measurer, layout.layoutInput.style, base, room())
    } else {
      drawTrail(mouthful?.bars ?: trail.bars, base - TRAIL_HEIGHT.toPx() / 2, accent, mouthful, eating.value, to, if (mouthful == null) room() else Float.MAX_VALUE)
    }
  }
}

private val TRAIL_HEIGHT = 52.dp

/** Gives every word its place in [layout], which may start partway through a long transcript. */
private fun LiveWords.update(layout: TextLayoutResult?) {
  if (layout == null) return update(emptyList()) { LiveWords.Place(0f, 0f, 0) }
  val matches = Regex("\\S+").findAll(layout.layoutInput.text.text).toList()
  update(matches.map { it.value.removePrefix("…") }) { i ->
    val range = matches[i].range
    val first = layout.getBoundingBox(range.first)
    val last = layout.getBoundingBox(range.last)
    LiveWords.Place((first.left + last.right) / 2 - layout.size.width / 2f, (first.top + first.bottom) / 2 - layout.size.height, layout.getLineForOffset(range.first))
  }
}

private fun DrawScope.drawWords(live: LiveWords, measurer: TextMeasurer, style: TextStyle, base: Float, room: Float) {
  for (word in live.words) {
    val piece = measurer.measure(word.text, style)
    val clear = ((room + word.y - piece.size.height / 2f) / 8.dp.toPx() + 1f).coerceIn(0f, 1f)
    val alpha = clear * (word.grown * 1.7f).coerceIn(0f, 1f)
    if (alpha <= 0f) continue
    val rise = 10.dp.toPx() * (1 - word.grown)
    withTransform({
      translate(size.width / 2 + word.x, base + word.y + rise)
      val s = 0.72f + 0.28f * word.grown
      scale(s, s, Offset.Zero)
    }) {
      drawText(piece, topLeft = Offset(-piece.size.width / 2f, -piece.size.height / 2f), alpha = alpha)
    }
  }
}

/** Long requests get smaller, then keep their end in view: that's what you're saying now. */
private fun TextMeasurer.fit(text: String, style: TextStyle, width: Int, maxHeight: Int): TextLayoutResult {
  val sized = if (text.length <= 90) style else style.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
  val layout = measure(text, sized, constraints = Constraints(maxWidth = width))
  if (layout.size.height <= maxHeight || layout.lineCount < 2) return layout
  val lines = (maxHeight / layout.getLineBottom(0)).toInt().coerceAtLeast(1)
  val start = layout.getLineStart((layout.lineCount - lines).coerceAtLeast(0))
  return measure("…" + text.substring(start), sized, constraints = Constraints(maxWidth = width))
}

private fun DrawScope.eatWords(food: Mouthful, time: Float, layout: TextLayoutResult, measurer: TextMeasurer, origin: Offset, mouth: Offset) {
  val text = layout.layoutInput.text.text
  val style = layout.layoutInput.style
  Regex("\\S+").findAll(text).forEachIndexed { i, word ->
    val t = ((time - i * food.stagger) / FLY_MS).coerceIn(0f, 1f)
    if (t >= 1f) return@forEachIndexed
    val box = layout.getBoundingBox(word.range.first)
    val piece = measurer.measure(word.value, style)
    val center = origin + Offset(box.left + piece.size.width / 2f, box.top + piece.size.height / 2f)
    fly(center, mouth, t) { drawText(piece, topLeft = Offset(-piece.size.width / 2f, -piece.size.height / 2f)) }
  }
}

private fun DrawScope.drawTrail(bars: List<Float>, y: Float, color: Color, food: Mouthful?, time: Float, mouth: Offset, room: Float) {
  val clear = ((room - TRAIL_HEIGHT.toPx()) / 8.dp.toPx() + 1f).coerceIn(0f, 1f)
  if (clear <= 0f) return
  val gap = min(7.dp.toPx(), (size.width - 48.dp.toPx()) / TRAIL_BARS)
  val width = gap * 0.6f
  val left = size.width / 2 - (bars.size - 1) * gap / 2
  bars.forEachIndexed { i, level ->
    // Squared: speech sits near the top of the meter, and this brings its shape out.
    val half = max(width / 2, level * level * 25.dp.toPx())
    val at = Offset(left + i * gap, y)
    if (food == null) {
      drawLine(color, at - Offset(0f, half), at + Offset(0f, half), width, StrokeCap.Round, alpha = clear)
    } else {
      val t = ((time - i * food.stagger) / FLY_MS).coerceIn(0f, 1f)
      if (t < 1f) fly(at, mouth, t) { drawLine(color, Offset(0f, -half), Offset(0f, half), width, StrokeCap.Round) }
    }
  }
}

/** Lifts off a little, then dives into his mouth, shrinking. */
private inline fun DrawScope.fly(from: Offset, to: Offset, t: Float, crossinline draw: DrawScope.() -> Unit) {
  val lift = if (t < 0.35f) t / 0.35f else 1f
  val dive = if (t < 0.35f) 0f else ((t - 0.35f) / 0.65f).let { it * it }
  val side = if (from.x < to.x) 1f else -1f
  val up = Offset(from.x + (to.x - from.x) * 0.2f * lift, from.y - 14.dp.toPx() * lift)
  withTransform({
    translate(up.x + (to.x - up.x) * dive, up.y + (to.y - up.y) * dive)
    rotate(side * (-5f * lift + 28f * dive), Offset.Zero)
    val s = 1f - 0.05f * lift - 0.83f * dive
    scale(s, s, Offset.Zero)
  }) { draw() }
}

internal fun MutableList<Float>.appendRolling(sample: Float, capacity: Int) {
  if (capacity <= 0) return
  if (size >= capacity) removeAt(0)
  add(sample.coerceIn(0f, 1f))
}

/**
 * Maps raw normalized RMS onto the range people expect from a voice meter. Raw speech RMS is
 * generally far below 1.0, so a linear mapping makes even loud speech look nearly flat.
 */
internal fun waveformDisplayLevel(rms: Float): Float {
  if (!rms.isFinite() || rms <= 0f) return 0f
  val db = 20f * log10(rms.coerceAtMost(1f))
  return ((db - FLOOR_DB) / (CEILING_DB - FLOOR_DB)).coerceIn(0f, 1f)
}
