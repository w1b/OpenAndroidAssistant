/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.halilibo.richtext.commonmark.Markdown
import com.halilibo.richtext.ui.material3.RichText
import org.openandroidassistant.orchestrator.AssistantPhase
import org.openandroidassistant.orchestrator.Exchange
import org.openandroidassistant.orchestrator.ExchangePart
import org.openandroidassistant.orchestrator.OverlayUiState
import org.openandroidassistant.orchestrator.UserEntry

/** A request on its way to becoming a turn, after the exchange [after]. [text] is null when only the model heard it. */
internal class Ahead(val after: Long?, val text: String?)

/**
 * Whether the user is looking back at earlier exchanges. Dragging down starts it, dragging back up
 * past the latest one ends it. The scroll position alone can't tell: with room for everything,
 * there's nothing to scroll.
 */
@Stable
internal class Browsing(private val list: LazyListState) : NestedScrollConnection {
  var on by mutableStateOf(false)
  /** There's something to look back at. */
  var enabled = false

  override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
    if (available.y > 0 && enabled) on = true
    if (available.y < 0 && !list.canScrollBackward) on = false
    return Offset.Zero
  }
}

/**
 * What was said and shown, stacked up above Yap. The latest exchange has the screen to itself;
 * earlier ones are a scroll up away.
 */
@Composable
internal fun ConversationStack(
  state: OverlayUiState,
  stage: YapStage,
  list: LazyListState,
  browsing: Boolean,
  ahead: Ahead?,
  bottom: Dp,
  maxHeight: Dp,
  alpha: () -> Float,
  /** Out of the way: he's holding an approval. */
  hidden: Boolean,
  /** He's still eating the question: the answer waits. */
  waiting: Boolean,
  onTouched: () -> Unit,
  onHeight: (Dp) -> Unit,
  modifier: Modifier,
) {
  val density = LocalDensity.current
  val exchanges = state.exchanges
  val latest = exchanges.lastOrNull()?.takeIf { ahead == null || it.id != ahead.after }
  val earlier = if (latest == null) exchanges else exchanges.dropLast(1)
  val remark = remark(state, latest) ?: stage.quip?.takeIf { latest?.parts.orEmpty().none { it is ExchangePart.Speech && it.text.isNotBlank() } }
  val label = state.workingLabel ?: state.realtime?.activity ?: "Waking up the on-device model".takeIf { state.phase == AssistantPhase.WAKING_UP }

  var latestHeight by remember { mutableStateOf(0.dp) }
  LaunchedEffect(exchanges.size) { list.scrollToItem(0) }
  // A reply taller than the screen follows his voice, so it scrolls without anyone browsing.
  val moved by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 8 } }
  val open = browsing || moved
  LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) onTouched() }
  LaunchedEffect(open, maxHeight, bottom) {
    // The fade covers what's visible of it.
    snapshotFlow {
      val top = list.layoutInfo.visibleItemsInfo.sumOf { it.size } + (list.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(0) * list.layoutInfo.mainAxisItemSpacing
      if (open) with(density) { top.toDp() } else latestHeight
    }.collect { onHeight(minOf(it, maxHeight - bottom)) }
  }

  LazyColumn(
    state = list,
    reverseLayout = true,
    userScrollEnabled = !hidden,
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom),
    verticalArrangement = Arrangement.spacedBy(28.dp, Alignment.Bottom),
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier =
      modifier.fillMaxWidth()
        // Some air on top, less than the gap to what's earlier, so a bubble popping in isn't cut off.
        .heightIn(max = if (open) maxHeight else minOf(latestHeight.coerceAtLeast(1.dp) + bottom + 24.dp, maxHeight))
        .graphicsLayer { this.alpha = alpha() }
        // Scrolled back, older things slide out of sight above his head, not behind him.
        .drawWithContent { if (moved) clipRect(bottom = size.height - bottom.toPx() + 6.dp.toPx()) { this@drawWithContent.drawContent() } else drawContent() },
  ) {
    item(key = "latest") {
      Column(
        Modifier.widthIn(max = 460.dp).fillMaxWidth().onSizeChanged { latestHeight = with(density) { it.height.toDp() } },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        // His last word points at him, unless something else has come in between.
        val nub = label == null && state.phase != AssistantPhase.LISTENING
        if (latest != null && !waiting) LatestExchange(latest, state, stage, nub)
        if (latest == null && !waiting) ahead?.text?.let { Quiet(it) }
        remark?.let { SpeechBubble(it, null, upcoming = false, nub = true, stage = stage, key = it) }
        if (label != null && remark == null && !waiting) Quiet(label)
      }
    }
    items(earlier.asReversed(), key = { it.id }) { EarlierExchange(it) }
  }
}

/** Something the app has to say that isn't part of the reply. */
private fun remark(state: OverlayUiState, latest: Exchange?): String? =
  state.unlockPrompt ?: state.notice?.takeIf { latest?.parts.isNullOrEmpty() }

/** What you asked, then what he found, then what he says about it, closest to him. */
@Composable
private fun LatestExchange(exchange: Exchange, state: OverlayUiState, stage: YapStage, nub: Boolean) {
  (exchange.user as? UserEntry.Text)?.text?.takeIf { it.isNotBlank() && (state.realtime == null || exchange.parts.isNotEmpty()) }?.let { Quiet(it) }
  val last = exchange.parts.lastOrNull { it is ExchangePart.Speech && it.text.isNotBlank() }
  val shown = exchange.parts.filter { it !is ExchangePart.Speech }
  val before = exchange.parts.filter { it is ExchangePart.Speech && it !== last }
  for (part in before) Part(part, state, stage, nub = false)
  for (part in shown) Part(part, state, stage, nub = false)
  last?.let { Part(it, state, stage, nub) }
}

@Composable
private fun Part(part: ExchangePart, state: OverlayUiState, stage: YapStage, nub: Boolean) {
  when (part) {
    is ExchangePart.Speech ->
      if (part.text.isNotBlank()) {
        val upcoming = state.highlightSpeech && state.realtime == null && part.revealedChars == null && state.phase == AssistantPhase.THINKING
        SpeechBubble(part.text, part.revealedChars, upcoming, nub, stage, key = part.id)
      }
    is ExchangePart.Card -> Box(Modifier.tossedBy(stage, part).quietTap()) { RenderCardView(part.card) }
    is ExchangePart.Markdown -> Box(Modifier.tossedBy(stage, part).quietTap()) { MarkdownBlock(part.text) }
  }
}

@Composable
private fun EarlierExchange(exchange: Exchange) {
  Column(
    Modifier.widthIn(max = 460.dp).fillMaxWidth().graphicsLayer { alpha = 0.72f },
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    when (val user = exchange.user) {
      is UserEntry.Text -> if (user.text.isNotBlank()) Quiet(user.text)
      UserEntry.Voice -> Quiet("Voice request", mic = true)
      null -> {}
    }
    for (part in exchange.parts.filter { it !is ExchangePart.Speech }) {
      when (part) {
        is ExchangePart.Card -> Box(Modifier.quietTap()) { RenderCardView(part.card) }
        is ExchangePart.Markdown -> Box(Modifier.quietTap()) { MarkdownBlock(part.text) }
        is ExchangePart.Speech -> {}
      }
    }
    val said = exchange.parts.filterIsInstance<ExchangePart.Speech>().joinToString(" ") { it.text.trim() }.trim()
    if (said.isNotEmpty()) SpeechBubble(said, null, upcoming = false, nub = false, stage = null, key = exchange.id)
  }
}

/** What you said, or what he's up to: there to check, not to look at. */
@Composable
private fun Quiet(text: String, mic: Boolean = false) {
  Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    if (mic) Icon(Icons.Filled.Mic, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
      text,
      style = MaterialTheme.typography.bodyLarge,
      fontWeight = FontWeight.Bold,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center,
    )
  }
}

/**
 * What Yap says. It grows out of him, always light so he stays the one orange thing on screen, and
 * lights up in sync with his voice. A long reply scrolls along.
 */
@Composable
private fun SpeechBubble(text: String, revealedChars: Int?, upcoming: Boolean, nub: Boolean, stage: YapStage?, key: Any) {
  val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
  val paper = if (dark) MaterialTheme.colorScheme.inverseSurface else MaterialTheme.colorScheme.surfaceContainerLowest
  val spoken = if (dark) MaterialTheme.colorScheme.inverseOnSurface else MaterialTheme.colorScheme.onSurface
  val unspoken = lerp(paper, spoken, 0.45f)
  val revealed = if (upcoming) 0 else revealedChars
  val rendered =
    remember(text, revealed, spoken, unspoken) {
      buildAnnotatedString {
        append(text)
        if (revealed != null && revealed < text.length) {
          val end = revealed.coerceIn(0, text.length)
          addStyle(SpanStyle(color = unspoken), end, text.length)
          for (i in (end - 2).coerceAtLeast(0) until end) addStyle(SpanStyle(color = lerp(unspoken, spoken, (end - i) / 3f)), i, i + 1)
        }
      }
    }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val follow = remember { BringIntoViewRequester() }
  val line = if (revealedChars == null || stage == null) null else layout?.let { it.getLineForOffset(revealedChars.coerceIn(0, it.layoutInput.text.length)) }
  LaunchedEffect(line) {
    val l = layout ?: return@LaunchedEffect
    if (line != null && line < l.lineCount) follow.bringIntoView(Rect(0f, l.getLineTop(line) - 80f, 1f, l.getLineBottom(minOf(line + 2, l.lineCount - 1))))
  }
  Box(
    Modifier.then(if (stage != null) Modifier.saidBy(stage, key) else Modifier)
      .then(
        if (!nub) Modifier
        else Modifier.drawBehind {
          val d = density
          val x = size.width / 2
          val y = size.height
          drawPath(
            Path().apply {
              moveTo(x - 9 * d, y - 2 * d)
              lineTo(x + 19 * d, y - 2 * d)
              cubicTo(x + 14 * d, y + 8 * d, x + 6 * d, y + 16 * d, x - 5 * d, y + 17 * d)
              cubicTo(x - 9 * d, y + 17 * d, x - 9 * d, y + 14 * d, x - 6 * d, y + 12 * d)
              cubicTo(x - 2 * d, y + 9 * d, x - 4 * d, y + 4 * d, x - 9 * d, y - 2 * d)
              close()
            },
            paper,
          )
        }
      )
      .clip(RoundedCornerShape(28.dp))
      .background(paper)
      .quietTap()
      .padding(horizontal = 22.dp, vertical = 14.dp)
  ) {
    Text(
      rendered,
      // One size however long it gets: it's still being written when it appears.
      style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
      fontWeight = FontWeight.Bold,
      color = spoken,
      onTextLayout = { layout = it },
      modifier = Modifier.bringIntoViewRequester(follow),
    )
  }
}

@Composable
private fun MarkdownBlock(text: String) {
  Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(18.dp)) {
    // Selectable, so a command or recipe can be copied.
    SelectionContainer { RichText { Markdown(text) } }
  }
}

/** Taps on it are for it: they don't close the overlay. */
private fun Modifier.quietTap() = composed { clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {} }

/** A card he throws up from behind himself: it lands with a little bounce. */
private fun Modifier.tossedBy(stage: YapStage, key: Any) = composed {
  val density = LocalDensity.current
  val landed = remember(key) { Animatable(if (stage.calm) 1f else 0f) }
  var center by remember(key) { mutableStateOf<Offset?>(null) }
  LaunchedEffect(key, center != null) { if (center != null) landed.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f)) }
  onGloballyPositioned { if (center == null) center = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f) }
    .graphicsLayer {
      val t = 1 - landed.value
      val c = center
      if (t == 0f) return@graphicsLayer
      if (c == null) {
        alpha = 0f
        return@graphicsLayer
      }
      val hand = with(density) { Offset((stage.body.mouthX + 44f).dp.toPx(), (stage.body.mouthY - 10f).dp.toPx()) }
      translationX = (hand.x - c.x) * t
      translationY = (hand.y - c.y) * t
      scaleX = (1 - 0.92f * t).coerceAtLeast(0f)
      scaleY = scaleX
      rotationZ = -24f * t
    }
}

/** A bubble that grows out of his mouth. */
private fun Modifier.saidBy(stage: YapStage, key: Any) = composed {
  val grown = remember(key) { Animatable(if (stage.calm) 1f else 0f) }
  LaunchedEffect(key) { grown.animateTo(1f, spring(dampingRatio = 0.74f, stiffness = 380f)) }
  graphicsLayer {
    val g = grown.value
    transformOrigin = TransformOrigin(0.5f, 1f)
    scaleX = 0.2f + 0.8f * g
    scaleY = scaleX
    translationY = 46.dp.toPx() * (1 - g)
    alpha = (g * 6f).coerceIn(0f, 1f)
  }
}
