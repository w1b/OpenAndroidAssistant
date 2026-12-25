/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.overlay

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.openandroidassistant.orchestrator.TriggerSource
import org.openandroidassistant.ui.yap.Joint
import org.openandroidassistant.ui.yap.YapActor
import org.openandroidassistant.ui.yap.YapBody
import org.openandroidassistant.ui.yap.YapColors
import org.openandroidassistant.ui.yap.YapCue
import org.openandroidassistant.ui.yap.YapLayer
import org.openandroidassistant.ui.yap.YapMood
import org.openandroidassistant.ui.yap.YapPainter
import org.openandroidassistant.ui.yap.YapPlace
import org.openandroidassistant.ui.yap.YapProp

/** Between words his voice drops out for a moment: he's still talking. */
private const val VOICE_GAP_S = 0.45f
private const val VOICE_THRESHOLD = 0.08f
private const val FLIGHT_S = 0.72f
private const val POP_S = 0.33f
private const val QUIP_S = 3.5f

/** Turns this many times in this long while carried, and he's being tickled. */
private const val SHAKES = 4
private const val SHAKE_WINDOW_S = 1.3f

/** Things he says on screen only. They're about him, so the model has no part in them. */
private val WOKE_UP = listOf("I’m up! I was up.", "Wasn’t asleep. Was loading.", "Okay. Awake. Hi.")
private val DISTURBED = listOf("Excuse me. I was loading.", "Five more seconds, please.")
private val TICKLED = listOf("Hey! That tickles.", "Okay! Okay! Stop!", "Hee. Put me down.")

/**
 * Yap in the overlay: follows the current [cue], with short moments (popping up, eating what you
 * said, being tickled) on top. None of them hold anything up; the app is already working.
 */
@Stable
class YapStage(val calm: Boolean, private val scope: CoroutineScope) {
  private val actor = YapActor(calm)
  val body = YapBody(actor, calm)
  private val painter = YapPainter()

  /** Changes every frame; reading it while drawing redraws. */
  var frame by mutableLongStateOf(0L)
    private set

  var cue = YapCue(YapMood.IDLE)
  /** The assistant's voice is audible. */
  var speaking by mutableStateOf(false)
    private set

  /** Something he says about himself, on screen only, for a moment. */
  var quip by mutableStateOf<String?>(null)
    private set
  private var quipAge = 0f
  var place by mutableStateOf(YapPlace.AWAY)
    private set

  /** Let go in mid-air: still surprised until he lands. */
  private var thrown = false
  private var moment: YapMood? = null
  private var momentJob: Job? = null
  private var sinceVoice = 10f
  /** Really asleep, not still swallowing. */
  var asleep = false
    private set
  private var asleepFor = 0f
  private var woken = false

  private var flight = -1f
  /** Something he threw is in the air. */
  var throwing by mutableStateOf(false)
    private set
  private var flightFrom = Offset.Zero
  private var flightProp = YapProp.ENVELOPE
  var screenWidth by mutableStateOf(412f)
    private set
  private var pop = -1f
  private var popAt = Offset.Zero

  private var clock = 0f
  private val turns = ArrayDeque<Float>()
  private var lastDirection = 0

  /** [fps]: at most this many frames a second; what isn't drawn costs the GPU nothing. */
  suspend fun run(fps: () -> Int, voice: () -> Float, hearing: () -> Float) {
    var last = 0L
    while (true) {
      withFrameNanos { now ->
        // A display frame early is on time: 60 on a 120 Hz screen is every other one.
        if (last != 0L && now - last < 1_000_000_000L / fps().coerceAtLeast(1) - 4_000_000L) return@withFrameNanos
        val dt = if (last == 0L) 0f else (now - last) / 1e9f
        last = now
        step(dt, voice(), hearing())
        frame = now
      }
    }
  }

  fun hush() {
    quip = null
  }

  private fun quip(lines: List<String>) {
    quip = lines.random()
    quipAge = 0f
  }

  private fun step(dt: Float, voice: Float, hearing: Float) {
    clock += dt
    quipAge += dt
    if (quip != null && quipAge > QUIP_S) quip = null
    sinceVoice = if (voice > VOICE_THRESHOLD) 0f else sinceVoice + dt
    val talking = sinceVoice < VOICE_GAP_S
    if (talking != speaking) speaking = talking

    asleep = cue.mood == YapMood.ASLEEP && moment == null && !woken
    if (asleep) {
      asleepFor += dt
      // There's no progress to read from a loading model, so it keeps growing, ever slower.
      actor.snore = 0.1f + 0.95f * (1 - exp(-asleepFor / 6f))
    } else if (actor.snore > 0f && cue.mood != YapMood.ASLEEP) {
      wakeUp()
    } else if (cue.mood != YapMood.ASLEEP) {
      asleepFor = 0f
      woken = false
    }

    if (body.onFloor || body.place != YapPlace.FLOOR) thrown = false
    val carried = body.place == YapPlace.CARRIED || thrown
    actor.voice = voice
    actor.hearing = hearing
    actor.mood =
      when {
        carried && moment != YapMood.TICKLED -> YapMood.CARRIED
        body.place == YapPlace.LEAVING && moment == null -> YapMood.JOY
        else -> moment ?: if (woken && cue.mood == YapMood.ASLEEP) YapMood.SHRUG else cue.mood
      }
    actor.prop = if (moment != null || carried || body.place == YapPlace.LEAVING) null else cue.prop
    actor.shades = cue.shades && moment == null && !carried
    body.step(dt)
    if (place != body.place) place = body.place
    if (flight >= 0f) {
      flight = (flight + dt / FLIGHT_S).let { if (it > 1f) -1f else it }
      if (flight < 0f) throwing = false
    }
    if (pop >= 0f) pop = (pop + dt / POP_S).let { if (it > 1f) -1f else it }
  }

  fun layout(width: Float, height: Float, floor: Float) {
    screenWidth = width
    body.layout(width, height, floor)
  }

  // ------------------------------------------------------------------ moments

  private fun moments(vararg beats: Pair<YapMood, Long>, then: () -> Unit = {}) {
    momentJob?.cancel()
    momentJob =
      scope.launch {
        try {
          for ((mood, ms) in beats) {
            moment = mood
            delay(if (calm) 0 else ms)
          }
          then()
        } finally {
          if (momentJob === coroutineContext[Job]) moment = null
        }
      }
  }

  /** Someone called: he comes in the way they called him, or perks up if he's here already. */
  fun arrive(source: TriggerSource?, from: Offset?) {
    if (body.place == YapPlace.AWAY || body.place == YapPlace.LEAVING) {
      actor.snap(Joint.MARKS, 0f)
      actor.snap(Joint.PROP_SIZE, 0f)
      quip = null
      when {
        source == TriggerSource.QS_TILE -> body.dropIn()
        source == TriggerSource.IN_APP && from != null -> body.hopOutOf(from.x, from.y)
        else -> body.popUp()
      }
      moments((if (source == TriggerSource.QS_TILE) YapMood.CARRIED else YapMood.STARTLED) to 560L)
    } else {
      quip = null
      body.hop(420f)
      moments(YapMood.STARTLED to 320L)
    }
  }

  fun leave() {
    momentJob?.cancel()
    moment = null
    body.leave()
  }

  /** Eats what you said. */
  fun eat(flightMs: Long) =
    moments(YapMood.HUNGRY to flightMs, YapMood.GULP to 300L)

  /** Did something you asked for. */
  fun celebrate() {
    body.hop(480f)
    moments(YapMood.JOY to 750L)
  }

  fun shrug() = moments(YapMood.SHRUG to 900L)

  /** Throws the letter off the screen: it's really been sent. */
  fun send() {
    flightFrom = Offset(body.mouthX + 38f, body.mouthY - 40f)
    flightProp = YapProp.ENVELOPE
    if (!calm) {
      flight = 0f
      throwing = true
    }
    actor.kick(Joint.LEAN, 260f)
    celebrate()
  }

  private fun wakeUp() {
    burst()
    actor.snore = 0f
    asleepFor = 0f
    quip(WOKE_UP)
    body.hop(700f)
    moments(YapMood.STARTLED to 520L)
  }

  private fun burst() {
    if (calm) return
    popAt = Offset(body.mouthX + 18f * body.unit, body.mouthY)
    pop = 0f
  }

  // ------------------------------------------------------------------ hands on

  fun touch() = actor.kick(Joint.SCALE_Y, -2f)

  fun grab() {
    if (actor.snore > 0f) {
      burst()
      actor.snore = 0f
      woken = true
    }
    turns.clear()
    lastDirection = 0
    momentJob?.cancel()
    moment = null
    body.grab()
  }

  fun carryBy(dx: Float, dy: Float) {
    body.carryBy(dx, dy)
    val direction = if (dx > 2f) 1 else if (dx < -2f) -1 else 0
    if (direction == 0 || direction == lastDirection) return
    if (lastDirection != 0) turns.addLast(clock)
    lastDirection = direction
    while (turns.isNotEmpty() && clock - turns.first() > SHAKE_WINDOW_S) turns.removeFirst()
    if (turns.size >= SHAKES) {
      turns.clear()
      quip(TICKLED)
      moments(YapMood.TICKLED to 1_600L)
    }
  }

  /** Lets go at this speed. True when he was thrown off the screen. */
  fun release(speedX: Float, speedY: Float): Boolean {
    val gone = body.release(speedX, speedY)
    thrown = !gone
    if (!gone && woken) quip(DISTURBED)
    return gone
  }

  // ------------------------------------------------------------------ drawing

  /** [toe]: where his toe is in this canvas, which moves with him. */
  fun DrawScope.drawYap(layer: YapLayer, toe: Offset) {
    if (body.place == YapPlace.AWAY) return
    val dp = 1.dp.toPx()
    painter.draw(this, actor.shown, actor.shownProp, actor.meter, actor.shownSnore, toe, body.unit * dp, layer)
    if (layer == YapLayer.HANDS) return
    if (pop >= 0f) {
      val eased = 1 - (1 - pop) * (1 - pop)
      for (i in 0 until 8) {
        val a = i / 8f * 2 * PI.toFloat()
        val r = 22f + 38f * eased
        drawCircle(YapColors.BluePale, 5f * dp * max(0.2f, 1 - pop), toe + Offset((popAt.x - body.x + cos(a) * r) * dp, (popAt.y - body.y + sin(a) * r) * dp))
      }
    }
  }

  /** What he threw, over everything else. */
  fun DrawScope.drawFlight() {
    if (flight < 0f) return
    val dp = 1.dp.toPx()
    val t = flight
    val x = flightFrom.x + (screenWidth + 70f - flightFrom.x) * (0.45f * t + 0.55f * t * t)
    val y = flightFrom.y - 640f * (1.5f * t - 0.5f * t * t)
    with(painter) { prop(flightProp, x * dp, y * dp, 48f * t, (1.5f - 0.8f * t) * dp) }
  }
}
