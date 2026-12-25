/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.ui.yap

import org.openandroidassistant.orchestrator.AssistantPhase
import org.openandroidassistant.orchestrator.NoticeKind
import org.openandroidassistant.orchestrator.OverlayUiState
import org.openandroidassistant.orchestrator.RenderCard
import org.openandroidassistant.orchestrator.ToolCue

/** What Yap is doing, as a rule. Moments (popping up, eating your words) are choreography on top. */
data class YapCue(val mood: YapMood, val prop: YapProp? = null, val shades: Boolean = false)

/**
 * Decides what Yap does from what the app is doing. It's all rules on the app's own state: the
 * model never knows he's there, so nothing here costs it a token or a decision.
 *
 * [speaking]: the assistant's voice is audible right now.
 */
fun yapCue(state: OverlayUiState, speaking: Boolean): YapCue {
  val prop = state.tool?.let(::propFor)
  val shades = state.tool?.let(::sunny) == true
  return when {
    state.approval != null -> YapCue(YapMood.SERIOUS)
    state.unlockPrompt != null -> YapCue(if (speaking) YapMood.TALKING else YapMood.BUSY, YapProp.KEY)
    state.realtime != null ->
      when {
        state.realtime.muted -> YapCue(YapMood.MUTED)
        speaking -> YapCue(YapMood.TALKING, prop, shades)
        state.tool?.status == ToolCue.Status.RUNNING -> YapCue(YapMood.BUSY, prop)
        // Always listening.
        else -> YapCue(YapMood.LISTENING)
      }
    state.phase == AssistantPhase.LISTENING -> YapCue(YapMood.LISTENING)
    state.phase == AssistantPhase.WAKING_UP -> YapCue(YapMood.ASLEEP)
    state.notice != null -> YapCue(YapMood.WORRIED, YapProp.PLUG.takeIf { state.noticeKind == NoticeKind.UNREACHABLE })
    speaking || state.phase == AssistantPhase.SPEAKING -> YapCue(YapMood.TALKING, prop, shades)
    state.phase == AssistantPhase.THINKING -> if (prop != null) YapCue(YapMood.BUSY, prop, shades) else YapCue(YapMood.THINKING, shades = shades)
    // Your turn: he holds out the mic, because tapping him talks.
    else -> YapCue(YapMood.IDLE, YapProp.MIC, shades)
  }
}

/** The thing he pulls out for a tool. Weather waits for the forecast. */
fun propFor(cue: ToolCue): YapProp? =
  when (cue.toolId) {
    "get_weather" -> (cue.card as? RenderCard.Weather)?.let(::propFor) ?: YapProp.CLOUD.takeIf { cue.card == null }
    "find_contact" -> YapProp.CONTACT
    "call" -> YapProp.PHONE
    "read_messages" -> YapProp.ENVELOPE
    // Once it's sent, he hasn't got it any more.
    "send_message" -> YapProp.ENVELOPE.takeIf { cue.status != ToolCue.Status.ACTED }
    "find_events", "create_event", "change_event" -> YapProp.CALENDAR
    "set_timer", "list_timers", "cancel_timer", "change_timer" -> YapProp.STOPWATCH
    "set_alarm", "list_alarms", "cancel_alarm", "change_alarm", "get_time" -> YapProp.ALARM
    "create_reminder", "find_reminders", "cancel_reminder", "read_notifications" -> YapProp.BELL
    "create_note", "find_notes" -> YapProp.NOTE
    "find_places", "get_directions", "get_location" -> YapProp.MAP
    "web_search", "read_page" -> YapProp.LENS
    "media_control", "play_music", "now_playing" -> YapProp.MUSIC
    "find_apps", "open_app" -> YapProp.APPS
    "set_flashlight" -> YapProp.TORCH
    "set_do_not_disturb" -> YapProp.MOON
    "set_volume", "set_brightness", "open_settings" -> YapProp.SWITCH
    else -> null
  }

private val WET = listOf("rain", "drizzle", "shower", "thunder")
private const val LIKELY_PERCENT = 40

/**
 * An umbrella if it's wet now or likely to be, a snowflake for snow, a cloud for gray skies, nothing
 * for clear ones. The day's outlook counts too: it's what the reply goes by.
 */
internal fun propFor(weather: RenderCard.Weather): YapProp? {
  fun probable(chance: String?) = (chance?.removeSuffix("%")?.toIntOrNull() ?: 0) >= LIKELY_PERCENT
  fun likely(vararg kinds: String): Boolean {
    fun matches(summary: String) = kinds.any { it in summary }
    return matches(weather.summary) ||
      matches(weather.outlook) && probable(weather.precipitationChance) ||
      weather.hours.any { matches(it.summary) && probable(it.precipitationChance) }
  }
  return when {
    likely("snow") -> YapProp.SNOWFLAKE
    likely(*WET.toTypedArray()) -> YapProp.UMBRELLA
    isClear(weather) -> null
    else -> YapProp.CLOUD
  }
}

private fun isClear(weather: RenderCard.Weather) = "clear" in weather.summary

/** Sunglasses: clear skies, in daylight, with no rain on the way. */
private fun sunny(cue: ToolCue): Boolean {
  val weather = cue.card as? RenderCard.Weather ?: return false
  return isClear(weather) && weather.daylight && propFor(weather) == null
}
