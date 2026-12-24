/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.system.Os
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
import kotlinx.coroutines.asCoroutineDispatcher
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
private const val THREADS = 4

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

  override suspend fun prepare() {
    loading.withLock {
      val ears = kind == ModelKind.AUDIO_IN
      if (engine?.let { it.hears == ears } == true) return
      _loadState.value = LoadState.Loading
      try {
        withContext(dispatcher) {
          engine?.close()
          engine = null
          engine = load(ears)
        }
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
      prepare()
      val engine = checkNotNull(engine)
      withContext(dispatcher) { engine.start(spec) }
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
      engine?.let { withContext(dispatcher) { it.start(spec) } }
    } finally {
      conversation.unlock()
    }
  }

  private fun load(ears: Boolean): OmniEngine {
    val model = artifacts.installedPath(Artifacts.OMNI)
    val encoder = if (ears) artifacts.installedPath(Artifacts.OMNI_EARS) else null
    check(model.isFile) { "The on-device model isn't downloaded" }
    check(cpuIsSupported) { "This phone's processor can't run the on-device model" }
    // Compiled shaders are kept where Android clears them with every app update.
    val shaders = File(context.codeCacheDir, "omni").apply { mkdirs() }
    val rehearse = shaders.list().isNullOrEmpty()
    Os.setenv("GGML_VK_CACHE_DIR", shaders.path, true)
    System.loadLibrary("omni")
    val prompts = File(context.noBackupFilesDir, "omni")
    val started = SystemClock.elapsedRealtime()
    val gpu = systemProperty("debug.oaa.backend") != "cpu" && OmniNative.hasGpu()
    val engine =
      try {
        OmniEngine(model, encoder, gpu, prompts, rehearse)
      } catch (e: IllegalStateException) {
        if (!gpu) throw e
        Log.w(TAG, "The GPU can't run the model; using the CPU", e)
        OmniEngine(model, encoder, gpu = false, prompts, rehearse = false)
      }
    Log.i(PERF_TAG, "omni_load gpu=${engine.gpu} ears=$ears elapsed_ms=${SystemClock.elapsedRealtime() - started}")
    return engine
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

/**
 * One loaded model. Blocking; used from one thread, except [cancel]. [prompts] is where states are kept. [rehearse]:
 * answer something before the first conversation, so that it doesn't have to wait for shaders to compile.
 */
internal class OmniEngine(private val model: File, ears: File?, val gpu: Boolean, private val prompts: File, private var rehearse: Boolean) :
  AutoCloseable {
  val hears = ears != null
  private val handle = OmniNative.load(model.path, gpu, CONTEXT_TOKENS, THREADS)
  private var prompt: String? = null
  private var promptEnd = 0
  @Volatile private var cancelled = false

  init {
    try {
      ears?.let { OmniNative.loadEars(handle, it.path, gpu, THREADS) }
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
    if (rehearse) {
      rehearse = false
      mark()
      val (before, after) = Lfm3Format.turn(ModelInput(user = UserContent(text = "Set a timer for ten minutes.")), afterMessage = false)
      val guesser = ToolCallGuesser(spec.tools)
      reply(before, null, after) { guesser.guess(it) }
      rewind()
    }
    Log.i(PERF_TAG, "omni_prompt restored=$restored tokens=$promptEnd elapsed_ms=${SystemClock.elapsedRealtime() - started}")
  }

  fun mark() = OmniNative.mark(handle)

  fun rewind() = OmniNative.rewind(handle)

  /** Stops what's running, from any thread, or clears that before something new. */
  fun cancel(cancelled: Boolean) {
    this.cancelled = cancelled
    OmniNative.setCancelled(handle, cancelled)
  }

  /**
   * Reads a turn and writes the model's message. [onText] gets the message so far and returns what probably comes
   * next, or null when that can't be guessed. Null when cancelled.
   */
  fun reply(before: List<Piece>, speech: FloatArray?, after: List<Piece>, onText: (String) -> String?): String? {
    val started = SystemClock.elapsedRealtime()
    val from = OmniNative.position(handle)
    if (speech == null) {
      if (!OmniNative.read(handle, tokens(before + after), true)) return null
    } else {
      if (!OmniNative.read(handle, tokens(before), false)) return null
      if (!OmniNative.hear(handle, speech)) return null
      if (!OmniNative.read(handle, tokens(after), true)) return null
    }
    val read = OmniNative.position(handle) - from
    val readAt = SystemClock.elapsedRealtime()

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
      if (end >= 0 || written >= MAX_MESSAGE_TOKENS) {
        Log.i(PERF_TAG, "omni_reply read=$read read_ms=${readAt - started} wrote=$written steps=$steps write_ms=${SystemClock.elapsedRealtime() - readAt}")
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
    val text = "${model.name} ${model.length()} $gpu $CONTEXT_TOKENS " + pieces.joinToString("") { it.text }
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

  override suspend fun run(input: ModelInput, onText: (String) -> Unit): RunResult =
    withContext(dispatcher) {
      suspendCancellableCoroutine { continuation ->
        engine.cancel(false)
        continuation.invokeOnCancellation { engine.cancel(true) }
        var shown = ""
        val result =
          try {
            engine.mark()
            val (before, after) = Lfm3Format.turn(input, afterMessage)
            val message =
              engine.reply(before, input.user?.audio?.toFloats(), after) { text ->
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
            runCatching { engine.rewind() }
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
