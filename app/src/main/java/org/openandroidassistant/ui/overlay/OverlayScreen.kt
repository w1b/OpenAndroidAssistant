/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.overlay

import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.openandroidassistant.model.ModelKind
import org.openandroidassistant.orchestrator.ApprovalUi
import org.openandroidassistant.orchestrator.AssistantPhase
import org.openandroidassistant.orchestrator.ConversationController
import org.openandroidassistant.orchestrator.ExchangePart
import org.openandroidassistant.orchestrator.OverlayUiState
import org.openandroidassistant.orchestrator.ToolCue
import org.openandroidassistant.orchestrator.UserEntry
import org.openandroidassistant.tools.ApprovalLevel
import org.openandroidassistant.ui.yap.GRIP_HEIGHT
import org.openandroidassistant.ui.yap.YAP_CENTER
import org.openandroidassistant.ui.yap.YAP_HEIGHT
import org.openandroidassistant.ui.yap.YapLayer
import org.openandroidassistant.ui.yap.YapMood
import org.openandroidassistant.ui.yap.YapPlace
import org.openandroidassistant.ui.yap.yapCue

/** Room above Yap's head before anything he says or shows. */
private val HEADROOM = 26.dp
/** The fade starts this far above what he shows, and is solid when it gets there: the app behind has text too. */
private val FADE = 184.dp
/** Always between what you're saying and what's above it. */
private val LIFT_GAP = 8.dp
private const val FPS = 60
private const val SLEEPING_FPS = 15
/** An approval's buttons are disabled for this long after the card appears. */
private const val BUTTONS_DELAY_MS = 600L

/**
 * The assistant overlay. Yap stands at the bottom of whatever is on screen, and what he says and
 * shows stacks up above him. Only the part behind that is covered.
 *
 * [hopFrom]: where the button that opened this is, in window pixels, so he can come out of it.
 * [onGone]: he has left the screen.
 */
@Composable
fun OverlayScreen(controller: ConversationController, hopFrom: Offset?, onDismiss: () -> Unit, onGone: () -> Unit) {
  val live by controller.uiState.collectAsState()
  // Dismissing clears the state at once; what was on screen stays while he leaves.
  val lastShown = remember { arrayOf(live) }
  if (live.visible) lastShown[0] = live
  val state = lastShown[0]

  val calm = animationsOff()
  val scope = rememberCoroutineScope()
  val stage = remember(calm) { YapStage(calm, scope) }
  val trail = remember { SoundTrail() }
  val density = LocalDensity.current
  val list = rememberLazyListState()
  val browsing = remember { Browsing(list) }
  browsing.enabled = state.exchanges.size > 1
  LaunchedEffect(state.exchanges.size, live.visible) { browsing.on = false }

  BackHandler(enabled = live.visible) { if (live.typing) controller.onKeyboardToggled(false) else onDismiss() }

  BoxWithConstraints(
    Modifier.fillMaxSize()
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close", onClick = onDismiss)
      // Earlier exchanges scroll into view from anywhere, and a drag isn't a tap that closes.
      .nestedScroll(browsing)
      .scrollable(list, Orientation.Vertical, enabled = live.approval == null)
  ) {
    val height = maxHeight
    val bottomInset = with(density) { max(WindowInsets.navigationBars.getBottom(this).toDp(), WindowInsets.ime.getBottom(this).toDp()) }
    val topInset = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    var typingHeight by remember { mutableStateOf(0.dp) }
    // Typing: he stands on the text field, right above the keyboard.
    val floorInset = bottomInset + 14.dp + if (live.typing) typingHeight else 0.dp
    val unit = if (height - floorInset < 520.dp) 0.9f else 1.32f
    val headroom = (YAP_HEIGHT * unit).dp + HEADROOM
    val zone = floorInset + headroom

    val cue = yapCue(state, stage.speaking)
    SideEffect {
      stage.body.unitGoal = unit
      stage.layout(maxWidth.value, height.value, (height - floorInset).value)
      stage.cue = cue
    }

    // ---- what just happened
    val from = hopFrom?.let { with(density) { Offset(it.x.toDp().value, it.y.toDp().value) } }
    LaunchedEffect(live.visible, live.entrance?.id) {
      if (live.visible) {
        stage.arrive(live.entrance?.source, from)
      } else if (stage.body.place != YapPlace.AWAY) {
        stage.leave()
      }
    }
    var here by remember { mutableStateOf(false) }
    LaunchedEffect(stage.place) {
      if (stage.place != YapPlace.AWAY) here = true else if (here) onGone()
    }

    // He eats what you said the moment you stop; the model may still be loading. The turn it
    // becomes shows up later. Typed text and corrections come straight as a turn.
    val exchange = state.exchanges.lastOrNull()
    var mouthful by remember { mutableStateOf<Mouthful?>(null) }
    var meals by remember { mutableLongStateOf(0L) }
    fun eat(text: String?, bars: List<Float>) {
      if (stage.calm || text.isNullOrBlank() && bars.isEmpty()) return
      val food = Mouthful(++meals, text?.takeIf { it.isNotBlank() }, bars)
      mouthful = food
      stage.eat(food.durationMs.toLong())
    }
    var lastPhase by remember { mutableStateOf(state.phase) }
    // A request he has eaten before it became a turn: it takes over from the last answer right away.
    var ahead by remember { mutableStateOf<Ahead?>(null) }
    fun eatAhead(text: String?, bars: List<Float>) {
      ahead = Ahead(exchange?.id, text?.takeIf { it.isNotBlank() })
      stage.hush()
      eat(text, bars)
    }
    LaunchedEffect(state.phase) {
      val heard = lastPhase == AssistantPhase.LISTENING && (state.phase == AssistantPhase.THINKING || state.phase == AssistantPhase.WAKING_UP)
      lastPhase = state.phase
      if (heard && (trail.bars.isNotEmpty() || state.liveTranscript.isNotBlank())) {
        eatAhead(state.liveTranscript, trail.bars.toList())
      } else if (state.phase == AssistantPhase.LISTENING || state.phase == AssistantPhase.IDLE) {
        ahead = null
      }
      trail.clear()
    }
    var turn by remember { mutableLongStateOf(exchange?.id ?: -1L) }
    LaunchedEffect(exchange?.id) {
      val latest = exchange ?: return@LaunchedEffect
      if (latest.id == turn) return@LaunchedEffect
      turn = latest.id
      if (ahead == null && state.realtime == null) {
        stage.hush()
        eat((latest.user as? UserEntry.Text)?.text, emptyList())
      }
      ahead = null
    }

    // What had already happened when this screen was (re)built isn't news.
    var reactedTo by remember { mutableLongStateOf(state.tool?.takeIf { it.status == ToolCue.Status.ACTED }?.id ?: -1L) }
    val firstAnswer = remember { state.answer?.id }
    LaunchedEffect(state.tool?.id, state.tool?.status) {
      val tool = state.tool ?: return@LaunchedEffect
      if (tool.status != ToolCue.Status.ACTED || tool.id == reactedTo) return@LaunchedEffect
      reactedTo = tool.id
      if (tool.toolId == "send_message") stage.send() else stage.celebrate()
    }
    // Unless you said what to change: then he's busy eating that.
    LaunchedEffect(state.answer?.id) { if (state.answer?.approved == false && state.answer.id != firstAnswer && mouthful == null) stage.shrug() }

    var approvalTop by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(state.approval != null, approvalTop) {
      val top = approvalTop
      if (state.approval != null && top != null) stage.body.hold(top, minOf(maxWidth.value - 32f, 460f)) else if (state.approval == null) stage.body.letGo()
    }

    val now by rememberUpdatedState(state)
    LaunchedEffect(stage) {
      var last = System.nanoTime()
      stage.run(
        // Drawing at full rate slows a loading on-device model by about a second. Once it's loaded, it doesn't.
        fps = { if (stage.asleep) SLEEPING_FPS else FPS },
        voice = controller::voiceLevel,
        hearing = {
          val s = now
          val level = waveformDisplayLevel(if (s.realtime != null) s.realtime.userLevel else if (s.phase == AssistantPhase.LISTENING) s.micLevel else 0f)
          val t = System.nanoTime()
          if (s.phase == AssistantPhase.LISTENING && s.modelKind == ModelKind.AUDIO_IN) trail.hear(level, (t - last) / 1e9f)
          last = t
          level
        },
      )
    }

    // ---- the fade: only as high as what he's showing
    var listHeight by remember { mutableStateOf(0.dp) }
    var heardHeight by remember { mutableStateOf(0.dp) }
    val approving = state.approval != null
    // What's on screen makes room for what you're saying: it may be what you're answering.
    val lift by animateDpAsState(if (heardHeight > 0.dp) heardHeight + LIFT_GAP + 12.dp else 0.dp, spring(dampingRatio = 1f, stiffness = 700f), label = "lift")
    val contentTop =
      when {
        approving -> approvalTop?.let { it.dp - 44.dp } ?: (height - zone)
        else -> height - zone - if (listHeight > 0.dp) listHeight + lift else heardHeight
      }
    val shown by animateFloatAsState(if (live.visible) 1f else 0f, tween(if (live.visible) 260 else 320), label = "shown")
    val fadeTop by animateDpAsState(contentTop - FADE, spring(dampingRatio = 0.9f, stiffness = 260f), label = "fade")
    val fade = MaterialTheme.colorScheme.surface
    Canvas(Modifier.fillMaxSize()) { drawFade(fade, fadeTop.toPx(), shown) }

    // ---- what was said and shown
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
      val contentAlpha by animateFloatAsState(if (approving || !live.visible) 0f else 1f, tween(180), label = "content")
      ConversationStack(
        state = state,
        stage = stage,
        list = list,
        browsing = browsing.on,
        bottom = zone + lift,
        ahead = ahead,
        maxHeight = height - topInset - 8.dp,
        alpha = { contentAlpha },
        hidden = approving,
        waiting = mouthful != null,
        onTouched = controller::onOverlayInteraction,
        onHeight = { listHeight = it },
        modifier = Modifier.align(Alignment.BottomCenter),
      )
    }
    // Near misses around him and the buttons don't close anything.
    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(zone).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}.clearAndSetSemantics {})
    // What's behind an approval is out of sight, so it's out of reach too.
    if (approving) Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = "Close", onClick = onDismiss))
    YapCanvas(stage, if (approving) YapLayer.BEHIND else YapLayer.ALL, Modifier.align(Alignment.TopCenter))
    if (live.visible) {
      Heard(
        transcript =
          if (state.realtime != null) (exchange?.user as? UserEntry.Text)?.text?.takeIf { exchange.parts.isEmpty() }.orEmpty()
          else state.liveTranscript.takeIf { state.phase == AssistantPhase.LISTENING }.orEmpty(),
        trail = trail,
        mouthful = mouthful,
        width = min(maxWidth, 560.dp),
        maxHeight = (height - zone - topInset) * 0.6f,
        bottom = zone + 4.dp,
        room = { if (listHeight > 0.dp) with(density) { (lift - LIFT_GAP).toPx() } else Float.MAX_VALUE },
        calm = stage.calm,
        mouth = {
          stage.frame
          with(density) { Offset(stage.body.mouthX.dp.toPx(), stage.body.mouthY.dp.toPx()) }
        },
        onHeight = { heardHeight = it },
        onEaten = { mouthful = null },
      )
    }

    // ---- buttons
    val buttons = live.visible && !approving && !live.typing
    Row(
      Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = bottomInset + 14.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      SideButton(buttons) {
        val busy = state.realtime == null && (state.phase != AssistantPhase.IDLE && state.phase != AssistantPhase.LISTENING || stage.speaking)
        AnimatedContent(busy, transitionSpec = { (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut()) }, label = "left button") { stop ->
          if (stop) RoundIcon(Icons.Filled.Stop, "Stop", controller::onStopPressed)
          else RoundIcon(Icons.Filled.Keyboard, "Type instead") { controller.onKeyboardToggled(true) }
        }
      }
      SideButton(buttons) { RoundIcon(Icons.Filled.Close, "Close", onDismiss) }
    }
    if (live.typing) {
      TypingRow(
        onSend = {
          if (state.realtime == null) eatAhead(it, emptyList())
          controller.onTypedSubmit(it)
        },
        onClose = { controller.onKeyboardToggled(false) },
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 8.dp).onSizeChanged { typingHeight = with(density) { it.height.toDp() } },
      )
    }

    // ---- approval: he holds the card, with his fingers over its edge
    AnimatedVisibility(
      visible = live.visible && approving,
      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 12.dp),
      enter = slideInVertically(spring(dampingRatio = 0.68f, stiffness = 320f)) { it + 200 } + fadeIn(tween(90)),
      exit = slideOutVertically(tween(220)) { it / 2 } + scaleOut(tween(220), targetScale = 0.3f) + fadeOut(tween(200)),
    ) {
      val card = remember { arrayOf(state.approval) }
      state.approval?.let { card[0] = it }
      card[0]?.let {
        ApprovalCardView(
          it,
          onApprove = controller::onApproveTapped,
          onDecline = controller::onDeclineTapped,
          maxHeight = height - topInset - bottomInset - 12.dp - (GRIP_HEIGHT * unit).dp - 24.dp,
          modifier = Modifier.onSizeChanged { size -> approvalTop = (height - bottomInset - 12.dp - with(density) { size.height.toDp() }).value },
        )
      }
    }
    if (approving) YapCanvas(stage, YapLayer.HANDS, Modifier.align(Alignment.TopCenter))
    if (stage.throwing) {
      Canvas(Modifier.fillMaxSize()) {
        stage.frame
        with(stage) { drawFlight() }
      }
    }

    if (live.visible && !approving) YapTouch(stage, state, onTap = controller::onMicPressed, onTouched = controller::onOverlayInteraction, onThrownOff = onDismiss)
  }
}

/**
 * Draws Yap on a canvas that moves along with him. Only that patch of the screen is redrawn every
 * frame, not all of it.
 */
@Composable
private fun YapCanvas(stage: YapStage, layer: YapLayer, modifier: Modifier) {
  // Holding a card, his hands are as far apart as it is wide.
  val width = if (stage.place == YapPlace.HOLDING) 560.dp else 420.dp
  Canvas(
    modifier.requiredSize(width, 300.dp).graphicsLayer {
      stage.frame
      translationX = (stage.body.mouthX - stage.screenWidth / 2).dp.toPx()
      translationY = (stage.body.y - 236f).dp.toPx()
      clip = true
    }
  ) {
    stage.frame
    with(stage) { drawYap(layer, Offset(size.width / 2 - (body.mouthX - body.x).dp.toPx(), 236.dp.toPx())) }
  }
}

/** A long, soft gradient; solid by the time anything has to be readable on it. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFade(color: Color, top: Float, alpha: Float) {
  if (alpha <= 0f) return
  val length = 196.dp.toPx()
  val stops = arrayOf(0f to 0f, 0.13f to 0.07f, 0.28f to 0.26f, 0.44f to 0.55f, 0.59f to 0.8f, 0.79f to 0.95f, 1f to 1f)
  drawRect(
    Brush.verticalGradient(*Array(stops.size) { stops[it].first to color.copy(alpha = stops[it].second * alpha) }, startY = top, endY = top + length),
    topLeft = Offset(0f, top),
    size = Size(size.width, (size.height - top).coerceAtLeast(0f)),
  )
}

/** Android's "Remove animations". */
@Composable
private fun animationsOff(): Boolean {
  val resolver = LocalContext.current.contentResolver
  return remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/**
 * Yap himself, to touch: tap to talk (or finish, interrupt, mute), drag to pick him up, throw him
 * off the bottom to close.
 */
@Composable
private fun YapTouch(stage: YapStage, state: OverlayUiState, onTap: () -> Unit, onTouched: () -> Unit, onThrownOff: () -> Unit) {
  val tap by rememberUpdatedState(onTap)
  val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
  val unit = stage.body.unitGoal
  val action =
    when {
      state.realtime?.muted == true -> "Unmute"
      state.realtime != null -> "Mute"
      state.phase == AssistantPhase.LISTENING -> "Done speaking"
      state.phase == AssistantPhase.IDLE -> "Speak"
      else -> "Interrupt and speak"
    }
  val doing =
    when {
      state.realtime != null -> state.realtime.activity ?: if (state.realtime.muted) "Muted" else "Listening"
      state.phase == AssistantPhase.LISTENING -> "Listening"
      state.phase == AssistantPhase.THINKING -> state.workingLabel ?: "Thinking"
      state.phase == AssistantPhase.WAKING_UP -> "Waking up"
      state.phase == AssistantPhase.SPEAKING -> "Speaking"
      else -> "Ready"
    }
  Box(
    Modifier.offset {
        stage.frame
        val dp = 1.dp.toPx()
        IntOffset(((stage.body.x + YAP_CENTER * unit - 54f * unit) * dp).roundToInt(), ((stage.body.y - (YAP_HEIGHT + 6f) * unit) * dp).roundToInt())
      }
      .size((108 * unit).dp, (110 * unit).dp)
      .onPlaced { coordinates[0] = it }
      .semantics {
        contentDescription = "Assistant"
        stateDescription = doing
        // Not while the mic is open: it would hear the screen reader.
        if (state.realtime == null && state.phase != AssistantPhase.LISTENING) liveRegion = LiveRegionMode.Polite
        role = Role.Button
        onClick(action) {
          tap()
          true
        }
      }
      .pointerInput(stage) {
        awaitEachGesture {
          val down = awaitFirstDown()
          down.consume()
          stage.touch()
          onTouched()
          // He moves with the finger, so follow it in the window rather than on him.
          fun inRoot(at: Offset) = coordinates[0]?.takeIf { it.isAttached }?.localToRoot(at) ?: at
          val velocity = VelocityTracker()
          val start = inRoot(down.position)
          var last = start
          var carried = false
          val pointer: PointerId = down.id
          while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer } ?: break
            val at = inRoot(change.position)
            velocity.addPosition(change.uptimeMillis, at)
            if (!carried && (at - start).getDistance() > viewConfiguration.touchSlop) {
              carried = true
              stage.grab()
            }
            if (carried) stage.carryBy((at.x - last.x) / density, (at.y - last.y) / density)
            last = at
            change.consume()
            if (!change.pressed) break
          }
          if (!carried) {
            tap()
          } else {
            val v = velocity.calculateVelocity()
            if (stage.release(v.x / density, v.y / density)) onThrownOff()
          }
        }
      }
  )
}

@Composable
private fun ApprovalCardView(ui: ApprovalUi, onApprove: (Long) -> Unit, onDecline: () -> Unit, maxHeight: Dp, modifier: Modifier) {
  // It can appear right under a finger that was on its way to Close or Yap.
  var ready by remember(ui.id) { mutableStateOf(false) }
  LaunchedEffect(ui.id) {
    delay(BUTTONS_DELAY_MS)
    ready = true
  }
  Column(
    modifier.padding(horizontal = 16.dp)
      .widthIn(max = 460.dp)
      .fillMaxWidth()
      .heightIn(max = maxHeight)
      .clip(RoundedCornerShape(32.dp))
      .background(MaterialTheme.colorScheme.surfaceContainerHigh)
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
      .padding(start = 22.dp, end = 22.dp, top = 30.dp, bottom = 20.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Text(ui.card.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    // Long messages scroll; the buttons always stay on screen.
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(ui.card.target, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onSurface)
      if (ui.card.body.isNotBlank()) Text(ui.card.body, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
    }
    val hint =
      when {
        ui.realtime -> "The assistant can't hear you right now. Say yes or no, or tap."
        ui.level == ApprovalLevel.LOW && ui.listening -> "Say yes or no, or tap."
        ui.level == ApprovalLevel.CRITICAL -> "Tap, then confirm it's you."
        else -> null
      }
    hint?.let {
      Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (ui.listening) Icon(Icons.Filled.Mic, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        if (ui.level == ApprovalLevel.CRITICAL) Icon(Icons.Filled.Lock, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      FilledTonalButton(onClick = onDecline, enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text("Cancel", fontWeight = FontWeight.Bold) }
      Button(onClick = { onApprove(ui.id) }, enabled = ready, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text(ui.card.title.substringBefore(' ').ifBlank { "Approve" }, fontWeight = FontWeight.Bold) }
    }
  }
}

@Composable
private fun TypingRow(onSend: (String) -> Unit, onClose: () -> Unit, modifier: Modifier) {
  var text by rememberSaveable { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  Row(
    modifier.fillMaxWidth()
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
      .padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    RoundIcon(Icons.Filled.Mic, "Speak instead", onClose)
    TextField(
      value = text,
      onValueChange = { text = it },
      modifier = Modifier.weight(1f).focusRequester(focus),
      placeholder = { Text("Type a request") },
      shape = RoundedCornerShape(28.dp),
      colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
      keyboardActions = KeyboardActions(onSend = { if (text.isNotBlank()) onSend(text).also { text = "" } }),
      singleLine = false,
      maxLines = 4,
    )
    RoundIcon(Icons.AutoMirrored.Filled.Send, "Send") { if (text.isNotBlank()) onSend(text).also { text = "" } }
  }
}

@Composable
private fun SideButton(visible: Boolean, content: @Composable () -> Unit) {
  AnimatedVisibility(
    visible,
    enter = slideInVertically(spring(dampingRatio = 0.6f, stiffness = 400f)) { it * 2 } + fadeIn(),
    exit = slideOutVertically { it * 2 } + fadeOut(),
  ) {
    content()
  }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
  Box(
    Modifier.size(52.dp)
      .clip(CircleShape)
      .background(MaterialTheme.colorScheme.surfaceContainerHigh)
      .semantics { contentDescription = description; role = Role.Button }
      .clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
