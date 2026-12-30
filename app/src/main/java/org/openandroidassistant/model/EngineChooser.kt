/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A way to run the on-device model. Phones differ too much to know the best one in advance, so [EngineChooser] tries
 * them. [environment] is set before the native library loads. An engine for a new kind of phone is a new entry here;
 * kernels for a new GPU are a new file in src/main/cpp. In order of preference: the GPU leaves the processor to speech
 * recognition and the voice. Later ones depend less on what a phone can do.
 */
internal enum class Engine(val gpu: Boolean, val environment: Map<String, String> = emptyMap()) {
  GPU(gpu = true),
  /** Doesn't touch the GPU's driver at all. */
  CPU(gpu = false, environment = mapOf("GGML_DISABLE_VULKAN" to "1")),
}

/** What came of trying out an engine. */
internal sealed interface CheckOutcome {
  data class Finished(val report: EngineReport) : CheckOutcome

  /** The engine's own fault: an error or a crash. */
  data object Failed : CheckOutcome

  /** No answer in time. Mostly the engine's fault. */
  data object Hung : CheckOutcome

  /** Ended by Android, which says nothing about the engine. */
  data object Interrupted : CheckOutcome
}

/**
 * Finds the first [Engine] that gets [EngineCheck] right on this phone, unless a later one is much faster, and
 * remembers it in [file] for as long as [phone] stays the same.
 */
internal class EngineChooser(private val file: File, private val phone: String, private val check: suspend (Engine) -> CheckOutcome) {
  /** Without a time, the engine failed. [unfinished]: checks that hung, or took the app or the whole phone down with them. */
  @Serializable private data class Result(val engine: Engine, val turnMs: Long? = null, val correct: Boolean = false, val unfinished: Int = 0)

  @Serializable private data class Findings(val phone: String, val results: List<Result> = emptyList())

  private val mutex = Mutex()
  /** Passed the check but failed later. Forgotten with the process: it may have been a passing shortage of memory. */
  private val distrusted = mutableSetOf<Engine>()
  /** Checks to try again another time. */
  private val postponed = mutableSetOf<Engine>()

  /** Checks what hasn't been checked yet, which takes a while the first time. Throws when nothing works. */
  suspend fun choose(): Engine =
    mutex.withLock {
      var findings = read()?.takeIf { it.phone == phone } ?: Findings(phone)
      for (engine in Engine.entries) {
        val before = findings.results.find { it.engine == engine }
        // Android may have ended the app for reasons of its own, so an unfinished check gets a second chance.
        if (engine in postponed || before != null && before.unfinished !in 1..<MAX_UNFINISHED) continue
        val others = findings.results.filter { it.engine != engine }
        val unfinished = Result(engine, unfinished = (before?.unfinished ?: 0) + 1)
        write(findings.copy(results = others + unfinished))
        val outcome = check(engine)
        Log.i(TAG, "$engine: $outcome")
        val result =
          when (outcome) {
            is CheckOutcome.Finished -> Result(engine, outcome.report.turnMs, outcome.report.correct)
            CheckOutcome.Failed -> Result(engine)
            CheckOutcome.Hung -> unfinished.also { postponed += engine }
            CheckOutcome.Interrupted -> before.also { postponed += engine }
          }
        findings = findings.copy(results = others + listOfNotNull(result))
        write(findings)
      }
      val finished = findings.results.filter { it.turnMs != null }
      if (finished.isEmpty()) {
        val again = postponed.isNotEmpty()
        postponed.clear()
        error(if (again) "The on-device model couldn't be tried out on this phone yet" else "The on-device model doesn't work on this phone")
      }
      // If every engine got it wrong, more likely the check is: then the one that depends least on the phone.
      val working = finished.filter { it.correct }.ifEmpty { listOf(finished.maxBy { it.engine }) }
      if (working.all { it.engine in distrusted }) distrusted.clear()
      val usable = working.filter { it.engine !in distrusted }.sortedBy { it.engine }
      usable.first { it.turnMs!! <= usable.minOf { best -> best.turnMs!! } * MUCH_FASTER }.engine
    }

  /** [engine] failed in use. */
  suspend fun distrust(engine: Engine) = mutex.withLock { distrusted += engine }

  private fun read(): Findings? = runCatching { Json.decodeFromString<Findings>(file.readText()) }.getOrNull()

  /** On the disk before anything else happens: the next check may take the phone down. */
  private fun write(findings: Findings) {
    try {
      file.parentFile?.mkdirs()
      val partial = File(file.path + ".part")
      FileOutputStream(partial).use {
        it.write(Json.encodeToString(Findings.serializer(), findings).toByteArray())
        it.fd.sync()
      }
      partial.renameTo(file)
    } catch (e: IOException) {
      Log.w(TAG, "couldn't remember the engine", e) // a full disk; it's found out again next time
    }
  }

  private companion object {
    const val TAG = "EngineChooser"
    const val MAX_UNFINISHED = 2
    /** Less than this can be the phone being warm or busy. */
    const val MUCH_FASTER = 1.25
  }
}
