/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openandroidassistant.orchestrator.AssistantPhase
import org.openandroidassistant.orchestrator.ApprovalUi
import org.openandroidassistant.orchestrator.NoticeKind
import org.openandroidassistant.orchestrator.OverlayUiState
import org.openandroidassistant.orchestrator.RealtimeUi
import org.openandroidassistant.orchestrator.RenderCard
import org.openandroidassistant.orchestrator.ToolCue
import org.openandroidassistant.tools.ApprovalCard
import org.openandroidassistant.tools.ApprovalLevel

class YapCueTest {
  private fun weather(summary: String, daylight: Boolean = true, vararg hours: Pair<String, String?>) =
    RenderCard.Weather("Here", summary, "12°", "14°", "9°", null, hours.map { (s, p) -> RenderCard.HourForecast("3 PM", "12°", s, p) }, daylight)

  private fun forecast(card: RenderCard.Weather) = ToolCue(1, "get_weather", ToolCue.Status.DONE, card)

  @Test
  fun umbrellaOnlyWhenRainIsLikely() {
    assertEquals(YapProp.UMBRELLA, propFor(forecast(weather("rain"))))
    assertEquals(YapProp.UMBRELLA, propFor(forecast(weather("cloudy", true, "cloudy" to "10%", "rain showers" to "80%"))))
    assertEquals(YapProp.CLOUD, propFor(forecast(weather("cloudy", true, "drizzle" to "15%"))))
    assertEquals(YapProp.SNOWFLAKE, propFor(forecast(weather("cloudy", true, "heavy snow" to "70%"))))
    // Late in the day the hours left can be dry, but the reply still says it's a rainy day.
    val wetDay = weather("partly cloudy", true, "cloudy" to "5%").copy(outlook = "rain", precipitationChance = "100%")
    assertEquals(YapProp.UMBRELLA, propFor(forecast(wetDay)))
    // Drizzle with no chance given isn't a reason to carry one.
    assertEquals(YapProp.CLOUD, propFor(forecast(weather("cloudy", true, "drizzle" to null))))
  }

  @Test
  fun sunglassesNeedSunInDaylight() {
    fun cue(card: RenderCard.Weather) = yapCue(OverlayUiState(phase = AssistantPhase.SPEAKING, tool = forecast(card)), speaking = true)
    assertTrue(cue(weather("mostly clear")).shades)
    assertTrue(!cue(weather("clear", daylight = false)).shades)
    assertTrue(!cue(weather("clear", true, "rain" to "90%")).shades)
    assertTrue(!cue(weather("cloudy")).shades)
  }

  @Test
  fun weatherIsJustACloudUntilTheForecastArrives() {
    assertEquals(YapProp.CLOUD, propFor(ToolCue(1, "get_weather", ToolCue.Status.RUNNING)))
  }

  @Test
  fun aSentMessageLeavesHisHands() {
    assertEquals(YapProp.ENVELOPE, propFor(ToolCue(1, "send_message", ToolCue.Status.RUNNING)))
    assertNull(propFor(ToolCue(1, "send_message", ToolCue.Status.ACTED)))
  }

  /** A tool added later should get a prop too (or be listed here on purpose). */
  @Test
  fun everyToolHasAProp() {
    val sources = File("src/main/java/org/openandroidassistant/tools/impl")
    val names = sources.listFiles()!!.flatMap { f -> Regex("ToolSchema\\(\\s*name = \"([a-z_]+)\"").findAll(f.readText()).map { it.groupValues[1] } }
    assertTrue("found only $names", names.size > 25)
    assertEquals(emptyList<String>(), names.filter { propFor(ToolCue(1, it, ToolCue.Status.RUNNING)) == null })
  }

  @Test
  fun approvalsAreSeriousWhateverElseIsGoingOn() {
    val asking =
      OverlayUiState(
        phase = AssistantPhase.APPROVAL,
        approval = ApprovalUi(ApprovalCard("Send message", "Priya", "Late"), ApprovalLevel.LOW, listening = true),
        tool = ToolCue(1, "find_contact", ToolCue.Status.DONE),
      )
    assertEquals(YapCue(YapMood.SERIOUS), yapCue(asking, speaking = true))
    assertEquals(YapCue(YapMood.SERIOUS), yapCue(asking.copy(realtime = RealtimeUi()), speaking = false))
  }

  @Test
  fun followsTheTurn() {
    fun cue(state: OverlayUiState, speaking: Boolean = false) = yapCue(state, speaking)
    assertEquals(YapMood.LISTENING, cue(OverlayUiState(phase = AssistantPhase.LISTENING)).mood)
    assertEquals(YapMood.THINKING, cue(OverlayUiState(phase = AssistantPhase.THINKING)).mood)
    assertEquals(YapMood.ASLEEP, cue(OverlayUiState(phase = AssistantPhase.WAKING_UP)).mood)
    assertEquals(YapCue(YapMood.BUSY, YapProp.LENS), cue(OverlayUiState(phase = AssistantPhase.THINKING, tool = ToolCue(1, "web_search", ToolCue.Status.RUNNING))))
    // The highlighting setting can be off: then only the sound says he's talking.
    assertEquals(YapMood.TALKING, cue(OverlayUiState(phase = AssistantPhase.THINKING), speaking = true).mood)
    // A microphone here looked like he was still listening.
    assertEquals(YapCue(YapMood.IDLE), cue(OverlayUiState(phase = AssistantPhase.IDLE)))
  }

  @Test
  fun onlyAnUnreachableModelUnplugsHim() {
    val failed = OverlayUiState(notice = "Something went wrong.")
    assertNull(yapCue(failed, false).prop)
    assertEquals(YapProp.PLUG, yapCue(failed.copy(noticeKind = NoticeKind.UNREACHABLE), false).prop)
  }

  @Test
  fun realtimeAlwaysListensUntilMuted() {
    val live = OverlayUiState(realtime = RealtimeUi())
    assertEquals(YapMood.LISTENING, yapCue(live, false).mood)
    assertEquals(YapMood.TALKING, yapCue(live, true).mood)
    assertEquals(YapMood.MUTED, yapCue(live.copy(realtime = RealtimeUi(muted = true)), true).mood)
    assertNotNull(yapCue(live.copy(tool = ToolCue(1, "find_events", ToolCue.Status.RUNNING)), false).prop)
  }
}
