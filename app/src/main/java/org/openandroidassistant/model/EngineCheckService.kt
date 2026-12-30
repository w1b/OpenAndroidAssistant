/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [EngineCheck] in a process of its own (see the manifest). A GPU driver that can't cope takes its process down
 * or never returns; here that costs nothing but the check.
 */
class EngineCheckService : Service() {
  private val messenger by lazy {
    val thread = HandlerThread("check").apply { start() }
    Messenger(Handler(thread.looper) { answer(it); true })
  }

  override fun onBind(intent: Intent): IBinder = messenger.binder

  /** Whatever the driver holds on to goes with the process. */
  override fun onDestroy() = Process.killProcess(Process.myPid())

  private fun answer(message: Message) {
    val reply = message.replyTo
    val request = message.data
    reply.send(Message.obtain(null, STARTED, Process.myPid(), 0))
    val report =
      try {
        val engine = Engine.valueOf(request.getString(ENGINE)!!)
        OmniNative.loadLibrary(applicationContext, engine)
        OmniEngine(File(request.getString(MODEL)!!), null, engine, prompts = File(cacheDir, "enginecheck")).use(EngineCheck::run)
      } catch (e: Exception) {
        Log.w(TAG, "check failed", e)
        null
      }
    reply.send(Message.obtain(null, DONE, report?.let { Bundle().apply { putBoolean(CORRECT, it.correct); putLong(TURN_MS, it.turnMs) } }))
  }

  internal companion object {
    private const val TAG = "EngineCheck"
    private const val STARTED = 1
    private const val DONE = 2
    private const val ENGINE = "engine"
    private const val MODEL = "model"
    private const val CORRECT = "correct"
    private const val TURN_MS = "turn_ms"

    /** Compiling every shader the first time is most of it. */
    private const val TIMEOUT_S = 120
    private const val START_ATTEMPTS = 3
    private const val END_TIMEOUT_MS = 5_000L

    suspend fun check(context: Context, engine: Engine, model: File): CheckOutcome {
      // Android may end the process before it has begun.
      repeat(START_ATTEMPTS) {
        val attempt = Attempt(context)
        val outcome = attempt.run(engine, model)
        if (attempt.pid != 0) return outcome
      }
      return CheckOutcome.Interrupted
    }
  }

  /** One process for one check. [pid] is 0 until it has begun. */
  private class Attempt(private val context: Context) : ServiceConnection {
    var pid = 0
    private val replied = CompletableDeferred<CheckOutcome?>()
    private val died = CompletableDeferred<Unit>()
    private val request = Message.obtain()
    private var process: IBinder? = null

    suspend fun run(engine: Engine, model: File): CheckOutcome {
      request.data = Bundle().apply { putString(ENGINE, engine.name); putString(MODEL, model.path) }
      request.replyTo =
        Messenger(
          Handler(Looper.getMainLooper()) { message ->
            if (message.what == STARTED) pid = message.arg1
            else replied.complete((message.obj as Bundle?)?.let { CheckOutcome.Finished(EngineReport(it.getBoolean(CORRECT), it.getLong(TURN_MS))) } ?: CheckOutcome.Failed)
            true
          }
        )
      var hung = false
      try {
        // Important: on the same processor cores as the app itself, or the time it takes would say little.
        val flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
        if (!context.bindService(Intent(context, EngineCheckService::class.java), this, flags)) return CheckOutcome.Interrupted
        // Second by second, because Android can freeze the app and its check for any length of time.
        for (second in 1..TIMEOUT_S) if (withTimeoutOrNull(1000) { replied.join() } != null) break
        hung = !replied.isCompleted
      } finally {
        context.unbindService(this)
        withContext(NonCancellable) { end() }
      }
      return if (hung) CheckOutcome.Hung else replied.await() ?: if (crashed()) CheckOutcome.Failed else CheckOutcome.Interrupted
    }

    /**
     * A process stuck in the driver doesn't end by itself, and any takes a moment to give back a gigabyte. A check that
     * began meanwhile would be put in the same process, and Android waits up to 20 s to start that one again.
     */
    private suspend fun end() {
      if (pid == 0) return
      Process.killProcess(pid)
      withTimeoutOrNull(END_TIMEOUT_MS) { died.await() }
      delay(200) // for Android to notice
    }

    /** Whether the process ended by itself. */
    private fun crashed(): Boolean {
      val exit = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, pid, 1).firstOrNull()
      Log.w(TAG, "the check's process ended: $exit")
      return exit?.reason in setOf(ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_EXIT_SELF)
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
      process = service // or its death wouldn't be reported
      runCatching {
          service.linkToDeath({ died.complete(Unit) }, 0)
          Messenger(service).send(request)
        }
        .onFailure { replied.complete(null) }
    }

    override fun onServiceDisconnected(name: ComponentName) {
      replied.complete(null)
    }
  }
}
