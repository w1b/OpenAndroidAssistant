/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.openandroidassistant.data.model.ArtifactStore
import org.openandroidassistant.data.model.Artifacts
import org.openandroidassistant.orchestrator.systemProperty
import org.openandroidassistant.runtime.AudioSegment
import org.openandroidassistant.runtime.LoadState

private const val TAG = "OmniChatModel"
private const val PERF_TAG = "OaaPerf"

private const val CONTEXT_TOKENS = 10_240

/**
 * The on-device model, LFM3-Omni, on llama.cpp. It has one conversation at a time; [openSession] waits for the
 * previous one to close.
 *
 * The system prompt and tools take far longer to read than any request, so the model's state after reading them is
 * kept in a file and every conversation starts from it.
 */
@Singleton
class OmniChatModel
@Inject
constructor(
  @ApplicationContext private val context: Context,
  private val artifacts: ArtifactStore,
) : ChatModel {
  override val displayName = "LFM3 Omni"
  override val isLocal = true

  /** Set from settings before each conversation: the user wants the model to hear them, not read a transcript. */
  @Volatile var hearing = false

  override val kind: ModelKind
    get() = if (hearing && artifacts.isInstalled(Artifacts.OMNI_EARS)) ModelKind.AUDIO_IN else ModelKind.TEXT_ONLY

  val isInstalled: Boolean
    get() = artifacts.isInstalled(Artifacts.OMNI)

  private val _loadState = MutableStateFlow<LoadState>(LoadState.Unloaded)
  val loadState: StateFlow<LoadState> = _loadState

  /** The engine belongs to this thread. */
  private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "omni") }.asCoroutineDispatcher()
  private val loading = Mutex()
  private val conversation = Mutex()
  @Volatile private var engine: OmniEngine? = null

  private val engines by lazy {
    val app = context.packageManager.getPackageInfo(context.packageName, 0)
    EngineChooser(
      file = File(context.noBackupFilesDir, "engines.json"),
      // Updates can bring a different driver, engine or model.
      phone = "${Build.FINGERPRINT} ${app.longVersionCode} ${app.lastUpdateTime} ${Artifacts.OMNI.fileName}",
      check = { EngineCheckService.check(context, it, artifacts.installedPath(Artifacts.OMNI)) },
    )
  }

  /** Checks go on when whoever waits for them leaves, such as when the overlay is closed. */
  private val checks = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  /** Finds out how to run the model on this phone, which takes a while after the download and after updates. */
  internal suspend fun chooseEngine(): Engine = checks.async { engines.choose() }.await()

  override suspend fun prepare() {
    loading.withLock {
      val ears = kind == ModelKind.AUDIO_IN
      if (engine?.let { it.hears == ears && !it.broken } == true) return
      _loadState.value = LoadState.Loading
      try {
        load(ears)
        _loadState.value = LoadState.Ready
      } catch (e: CancellationException) {
        // Whoever wanted it left (e.g. the overlay was closed): not a failure. The load itself
        // can't be interrupted, so it may well have finished.
        _loadState.value = if (engine?.let { it.hears == ears } == true) LoadState.Ready else LoadState.Unloaded
        throw e
      } catch (e: Throwable) {
        Log.e(TAG, "load failed", e)
        _loadState.value = LoadState.Failed(e.message ?: "The model couldn't be loaded")
        throw IllegalStateException(e.message, e)
      }
    }
  }

  suspend fun unload() =
    conversation.withLock {
      loading.withLock {
        withContext(dispatcher) {
          engine?.close()
          engine = null
        }
        _loadState.value = LoadState.Unloaded
      }
    }

  override suspend fun openSession(spec: SessionSpec): ChatSession {
    conversation.lock()
    try {
      val engine = start(spec)
      return OmniSession(engine, spec, dispatcher) { conversation.unlock() }
    } catch (e: Throwable) {
      conversation.unlock()
      throw e
    }
  }

  /** Gets the next conversation ready while nothing else is going on. */
  suspend fun warmUp(spec: SessionSpec) {
    if (!conversation.tryLock()) return
    try {
      if (engine != null) start(spec)
    } finally {
      conversation.unlock()
    }
  }

  /** The loaded engine with [spec]'s prompt read. One that fails at that is replaced by the next best. */
  private suspend fun start(spec: SessionSpec): OmniEngine {
    var failures = 0
    while (true) {
      prepare()
      val engine = checkNotNull(engine)
      try {
        withContext(dispatcher) { engine.start(spec) }
        return engine
      } catch (e: CancellationException) {
        throw e
      } catch (e: IllegalStateException) {
        Log.w(TAG, "${engine.engine} couldn't read the prompt", e)
        engine.broken = true
        if (++failures == Engine.entries.size) throw e
      }
    }
  }

  /** Sets [engine] to the best one that loads. */
  private suspend fun load(ears: Boolean) {
    val model = artifacts.installedPath(Artifacts.OMNI)
    val encoder = if (ears) artifacts.installedPath(Artifacts.OMNI_EARS) else null
    check(model.isFile) { "The on-device model isn't downloaded" }
    check(cpuIsSupported) { "This phone's processor can't run the on-device model" }
    engine?.let {
      if (it.broken) engines.distrust(it.engine)
      withContext(dispatcher) {
        engine = null
        it.close()
      }
    }
    val tried = mutableSetOf<Engine>()
    var failure: IllegalStateException? = null
    while (true) {
      val chosen = systemProperty("debug.oaa.engine")?.let(Engine::valueOf) ?: chooseEngine()
      if (!tried.add(chosen)) throw checkNotNull(failure)
      try {
        withContext(dispatcher) {
          val started = SystemClock.elapsedRealtime()
          OmniNative.loadLibrary(context, chosen)
          // Kept even when nobody waits for it anymore.
          engine = OmniEngine(model, encoder, chosen, prompts = File(context.noBackupFilesDir, "omni"))
          Log.i(PERF_TAG, "omni_load engine=$chosen ears=$ears elapsed_ms=${SystemClock.elapsedRealtime() - started}")
        }
        return
      } catch (e: CancellationException) {
        throw e
      } catch (e: IllegalStateException) {
        Log.w(TAG, "$chosen couldn't load the model", e)
        engines.distrust(chosen)
        failure = e
      }
    }
  }

  private companion object {
    /** What libomni.so is compiled for: checked first, because loading it would crash without them. */
    val cpuIsSupported: Boolean by lazy {
      val needed = if (Build.SUPPORTED_ABIS.first() == "x86_64") listOf("avx2", "fma") else listOf("asimddp", "asimdhp")
      val has = File("/proc/cpuinfo").readText().split(Regex("\\s+")).toSet()
      Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() && has.containsAll(needed)
    }
  }
}

/** One loaded model. Blocking; used from one thread, except [cancel]. [prompts] is where states are kept. */
internal class OmniEngine(private val model: File, ears: File?, val engine: Engine, private val prompts: File) : AutoCloseable {
  val hears = ears != null
  /** Something failed that shouldn't: the state can't be relied on anymore. */
  @Volatile var broken = false
  private val handle = OmniNative.load(model.path, engine.gpu, CONTEXT_TOKENS)
  private var prompt: String? = null
  private var promptEnd = 0
  @Volatile private var cancelled = false

  init {
    try {
      ears?.let { OmniNative.loadEars(handle, it.path, engine.gpu) }
    } catch (e: Throwable) {
      close()
      throw e
    }
  }

  /** Starts a new conversation with [spec]'s prompt already read. */
  fun start(spec: SessionSpec) {
    val pieces = Lfm3Format.prompt(spec)
    val id = fingerprint(pieces)
    if (prompt == id && OmniNative.position(handle) == promptEnd) return
    val started = SystemClock.elapsedRealtime()
    cancel(false)
    val file = File(prompts, id)
    val restored = file.isFile && OmniNative.restore(handle, file.path)
    if (!restored) {
      prompt = null
      OmniNative.clear(handle)
      check(OmniNative.read(handle, tokens(pieces), false)) { "Reading the prompt was cancelled" }
      // Settings changes make a new prompt, so only the latest is worth keeping.
      prompts.deleteRecursively()
      prompts.mkdirs()
      if (!OmniNative.save(handle, file.path)) file.delete()
    }
    prompt = id
    promptEnd = OmniNative.position(handle)
    Log.i(PERF_TAG, "omni_prompt restored=$restored tokens=$promptEnd elapsed_ms=${SystemClock.elapsedRealtime() - started}")
  }

  fun mark() = OmniNative.mark(handle)

  fun rewind() = OmniNative.rewind(handle)

  /** Stops what's running, from any thread, or clears that before something new. */
  fun cancel(cancelled: Boolean) {
    this.cancelled = cancelled
    OmniNative.setCancelled(handle, cancelled)
  }

  /** Reads a turn, up to where the model's message begins. False when cancelled on the way. */
  fun read(before: List<Piece>, speech: FloatArray?, after: List<Piece>): Boolean {
    val started = SystemClock.elapsedRealtime()
    val from = OmniNative.position(handle)
    if (speech == null) {
      if (!OmniNative.read(handle, tokens(before + after), true)) return false
    } else {
      if (!OmniNative.read(handle, tokens(before), false)) return false
      if (!OmniNative.hear(handle, speech)) return false
      if (!OmniNative.read(handle, tokens(after), true)) return false
    }
    Log.i(PERF_TAG, "omni_read tokens=${OmniNative.position(handle) - from} ms=${SystemClock.elapsedRealtime() - started}")
    return true
  }

  /**
   * Writes the model's message after what was [read]. [onText] gets the message so far and returns what probably comes
   * next, or null when that can't be guessed. Null when cancelled.
   */
  fun write(maxTokens: Int = MAX_MESSAGE_TOKENS, onText: (String) -> String?): String? {
    val started = SystemClock.elapsedRealtime()
    val bytes = ByteArrayOutputStream()
    var picked = intArrayOf(OmniNative.next(handle))
    var written = 0
    var steps = 0
    while (true) {
      val end = picked.indexOfFirst { OmniNative.isEnd(handle, it) }
      for (token in if (end < 0) picked.asList() else picked.take(end)) bytes.write(OmniNative.piece(handle, token))
      written += picked.size
      val message = bytes.toString(Charsets.UTF_8.name())
      val guess = onText(message)
      if (end >= 0 || written >= maxTokens) {
        Log.i(PERF_TAG, "omni_write tokens=$written steps=$steps ms=${SystemClock.elapsedRealtime() - started}")
        return message
      }
      if (cancelled) return null
      picked = OmniNative.step(handle, if (guess.isNullOrEmpty()) NOTHING else OmniNative.tokenize(handle, guess.toByteArray(), true), wide = guess != null)
      steps++
    }
  }

  private fun tokens(pieces: List<Piece>): IntArray =
    pieces.fold(NOTHING) { all, piece -> all + OmniNative.tokenize(handle, piece.safeText.toByteArray(), piece.markup) }

  /** Everything the state after the prompt depends on. */
  private fun fingerprint(pieces: List<Piece>): String {
    val text = "${model.name} ${model.length()} $engine $CONTEXT_TOKENS " + pieces.joinToString("") { it.text }
    return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
  }

  override fun close() = OmniNative.free(handle)

  private companion object {
    val NOTHING = IntArray(0)
    /** A message this long has gone wrong, such as repeating itself. */
    const val MAX_MESSAGE_TOKENS = 800
  }
}

/** A conversation on [engine], which belongs to [dispatcher]. */
internal class OmniSession(
  private val engine: OmniEngine,
  spec: SessionSpec,
  private val dispatcher: CoroutineDispatcher,
  private val onClosed: () -> Unit,
) : ChatSession {
  private val guesser = ToolCallGuesser(spec.tools)
  private val closed = AtomicBoolean(false)
  /** The assistant's last message isn't closed until the next turn. */
  private var afterMessage = false
  private var calls = 0
  /** Read in advance: after the engine's mark, and not part of the conversation until [run] gets the same input. */
  private var ahead: ModelInput? = null

  override suspend fun anticipate(input: ModelInput?) =
    withContext(dispatcher) {
      if (closed.get() || (if (input == null) ahead != null || !engine.engine.gpu else input == ahead)) return@withContext
      engine.cancel(false)
      try {
        if (read(input ?: WARM_UP) && input != null) ahead = input else engine.rewind()
      } catch (e: IllegalStateException) {
        Log.w(TAG, "couldn't read ahead", e)
        recover()
      }
    }

  /** Reads [input] from the end of the conversation. */
  private fun read(input: ModelInput): Boolean {
    if (ahead != null) {
      ahead = null
      engine.rewind()
    }
    engine.mark()
    val (before, after) = Lfm3Format.turn(input, afterMessage)
    return engine.read(before, input.user?.audio?.toFloats(), after)
  }

  private companion object {
    /**
     * After a few seconds without work the GPU has slowed down, and Android may have compressed some of the model's
     * memory. Undoing that takes longer than reading a question, so something of the same length is read before one is
     * expected. The processor would only take time from speech recognition this way, and gains less.
     */
    val WARM_UP = ModelInput(user = UserContent(text = "What is the weather going to be like tomorrow morning, and do I need to take a warm jacket with me?"))
  }

  /** Back to the last mark after a failure, if the engine still can. */
  private fun recover() {
    ahead = null
    if (runCatching { engine.rewind() }.isFailure) engine.broken = true
  }

  override suspend fun run(input: ModelInput, onText: (String) -> Unit): RunResult =
    withContext(dispatcher) {
      suspendCancellableCoroutine { continuation ->
        engine.cancel(false)
        continuation.invokeOnCancellation { engine.cancel(true) }
        var shown = ""
        val result =
          try {
            val isRead = input == ahead || read(input)
            ahead = null
            val message =
              if (!isRead) null
              else engine.write { text ->
                val visible = Lfm3Format.visibleText(text)
                if (visible.length > shown.length && !visible.endsWith('\uFFFD')) {
                  shown = visible
                  onText(visible)
                }
                guesser.guess(text, input.user?.text.orEmpty())
              }
            if (message == null) {
              engine.rewind()
              RunResult.Cancelled(shown)
            } else {
              val toolCalls = Lfm3Format.toolCalls(message, calls)
              calls += toolCalls.size
              afterMessage = true
              RunResult.Complete(ModelMessage(Lfm3Format.visibleText(message), toolCalls))
            }
          } catch (e: IllegalStateException) {
            Log.e(TAG, "run failed", e)
            recover()
            RunResult.Error(ModelError.Failed(e.message ?: "The on-device model failed"))
          } catch (e: Throwable) {
            continuation.resumeWithException(e)
            return@suspendCancellableCoroutine
          }
        continuation.resume(result)
      }
    }

  override fun cancel() {
    if (!closed.get()) engine.cancel(true)
  }

  override fun close() {
    if (closed.compareAndSet(false, true)) {
      engine.cancel(true)
      onClosed()
    }
  }
}

private fun AudioSegment.toFloats(): FloatArray =
  FloatArray(pcm.size / 2) { ((pcm[2 * it].toInt() and 0xFF) or (pcm[2 * it + 1].toInt() shl 8)) / 32768f }
