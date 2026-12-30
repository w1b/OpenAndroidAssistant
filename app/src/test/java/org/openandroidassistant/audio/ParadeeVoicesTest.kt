/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openandroidassistant.data.settings.SettingsDefaults

class ParadeeVoicesTest {

  /** The order of `voices` in the model's config.json, which the weights file keeps. */
  @Test
  fun voicesHaveTheModelsNumbers() {
    assertEquals(mapOf("Heart" to 0, "Isabella" to 1, "Puck" to 2, "Fable" to 3), PARADEE_VOICES.mapValues { it.value.index })
    assertEquals(setOf("Isabella", "Fable"), PARADEE_VOICES.filterValues { it.british }.keys)
    assertTrue(SettingsDefaults.PARADEE_VOICE in PARADEE_VOICES)
  }
}
