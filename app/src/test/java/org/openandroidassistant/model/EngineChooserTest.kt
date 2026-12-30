/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineChooserTest {
  @get:Rule val folder = TemporaryFolder()
  private val file by lazy { File(folder.root, "engines.json") }
  private val checked = mutableListOf<Engine>()

  private fun chooser(phone: String = "phone", reports: Map<Engine, CheckOutcome?>) =
    EngineChooser(file, phone) { checked += it; reports[it] ?: CheckOutcome.Failed }

  private fun good(ms: Long) = CheckOutcome.Finished(EngineReport(correct = true, turnMs = ms))

  private fun wrong(ms: Long) = CheckOutcome.Finished(EngineReport(correct = false, turnMs = ms))

  @Test
  fun aMuchFasterEngineWins() = runTest {
    assertEquals(Engine.CPU, chooser(reports = mapOf(Engine.GPU to good(1100), Engine.CPU to good(700))).choose())
  }

  @Test
  fun aCloseRaceIsAlwaysDecidedTheSameWay() = runTest {
    assertEquals(Engine.GPU, chooser("cool", mapOf(Engine.GPU to good(820), Engine.CPU to good(790))).choose())
    assertEquals(Engine.GPU, chooser("warm", mapOf(Engine.GPU to good(860), Engine.CPU to good(1060))).choose())
  }

  @Test
  fun nonsenseLosesHoweverFastItIs() = runTest {
    assertEquals(Engine.CPU, chooser(reports = mapOf(Engine.GPU to wrong(1), Engine.CPU to good(5000))).choose())
  }

  @Test
  fun aCrashIsAFailureAndIsRemembered() = runTest {
    val reports = mapOf(Engine.GPU to null, Engine.CPU to good(700))
    assertEquals(Engine.CPU, chooser(reports = reports).choose())
    checked.clear()
    assertEquals(Engine.CPU, chooser(reports = reports).choose())
    assertEquals(emptyList<Engine>(), checked)
  }

  private suspend fun restartDuringTheFirstCheck() {
    runCatching { EngineChooser(file, "phone") { throw InterruptedException("restart") }.choose() }
  }

  @Test
  fun anInterruptedCheckGetsASecondChance() = runTest {
    restartDuringTheFirstCheck()
    assertEquals(Engine.GPU, chooser(reports = mapOf(Engine.GPU to good(300), Engine.CPU to good(700))).choose())
  }

  @Test
  fun anEngineThatKeepsTakingThePhoneDownIsNotTriedAgain() = runTest {
    repeat(2) { restartDuringTheFirstCheck() }
    assertEquals(Engine.CPU, chooser(reports = mapOf(Engine.GPU to good(1), Engine.CPU to good(700))).choose())
    assertEquals(listOf(Engine.CPU), checked)
  }

  @Test
  fun anUpdateChecksAgain() = runTest {
    chooser("old", mapOf(Engine.GPU to null, Engine.CPU to good(700))).choose()
    assertEquals(Engine.GPU, chooser("new", mapOf(Engine.GPU to good(300), Engine.CPU to good(700))).choose())
  }

  @Test
  fun anEngineThatFailsInUseIsReplacedUntilNothingIsLeft() = runTest {
    val chooser = chooser(reports = mapOf(Engine.GPU to good(300), Engine.CPU to good(700)))
    assertEquals(Engine.GPU, chooser.choose())
    chooser.distrust(Engine.GPU)
    assertEquals(Engine.CPU, chooser.choose())
    chooser.distrust(Engine.CPU)
    assertEquals(Engine.GPU, chooser.choose())
  }

  @Test
  fun whenEveryAnswerIsWrongTheSafestEngineIsUsed() = runTest {
    assertEquals(Engine.CPU, chooser(reports = mapOf(Engine.GPU to wrong(100), Engine.CPU to wrong(200))).choose())
  }

  @Test
  fun aCheckEndedByAndroidIsRepeatedLaterHoweverOften() = runTest {
    val interrupted = mapOf(Engine.GPU to CheckOutcome.Interrupted, Engine.CPU to good(700))
    repeat(3) { assertEquals(Engine.CPU, chooser(reports = interrupted).choose()) }
    assertEquals(Engine.GPU, chooser(reports = mapOf(Engine.GPU to good(300))).choose())
  }

  @Test
  fun aCheckEndedByAndroidIsNotRepeatedRightAway() = runTest {
    val chooser = chooser(reports = mapOf(Engine.GPU to CheckOutcome.Interrupted, Engine.CPU to good(700)))
    repeat(2) { chooser.choose() }
    assertEquals(listOf(Engine.GPU, Engine.CPU), checked)
  }

  @Test
  fun anEngineThatHangsTwiceIsNotTriedAgain() = runTest {
    val reports = mapOf(Engine.GPU to CheckOutcome.Hung, Engine.CPU to good(700))
    repeat(3) { chooser(reports = reports).choose() }
    assertEquals(2, checked.count { it == Engine.GPU })
  }

  @Test
  fun interruptedChecksDoNotRuleOutTheModel() = runTest {
    val reports = mutableMapOf<Engine, CheckOutcome?>(Engine.GPU to CheckOutcome.Interrupted, Engine.CPU to CheckOutcome.Interrupted)
    val chooser = chooser(reports = reports)
    assertEquals(true, runCatching { chooser.choose() }.isFailure)
    reports[Engine.GPU] = good(300)
    assertEquals(Engine.GPU, chooser.choose())
  }

  @Test
  fun nothingWorks() {
    assertThrows(IllegalStateException::class.java) { runTest { chooser(reports = emptyMap()).choose() } }
  }
}
