/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import android.os.SystemClock
import android.util.Log

/** How an engine that got through [EngineCheck] did. [turnMs]: reading a short request and answering it. */
internal data class EngineReport(val correct: Boolean, val turnMs: Long)

/**
 * A short conversation with only one right answer. GPU drivers can compile a shader wrongly without any error, and
 * then the model writes nonsense, so an engine is trusted only after it got this right on the phone it runs on.
 *
 * It goes through everything a real conversation does: a full batch and a partial one, attention over more than one
 * batch, single steps, guesses and going back. That also compiles the shaders, so the first real one doesn't wait.
 */
internal object EngineCheck {
  private const val TAG = "EngineCheck"

  private const val SENTENCE = "On the first night the whole village stood on the beach and waited, and the old fisherman took off his hat."
  private const val COUNT = "1, 2, 3, 4, 5, 6, 7, 8, 9, 10"
  private const val DAYS = "Monday, Tuesday, Wednesday, Thursday, Friday, Saturday, Sunday"

  private const val STORY =
    "The lighthouse at Grey Point was built in 1874 by a carpenter named Tobias Wren. He had never built anything taller " +
      "than a barn, but the village had lost three boats in one winter and nobody else would try. He carried the stones up " +
      "the cliff with two mules and a cart, and he worked from the first light until the tide came in. In the evenings he " +
      "drew plans on the back of old sails, because paper was expensive and sails were not. His daughter Ada kept the " +
      "accounts. She wrote down every nail, every rope and every sack of lime, and she could tell you on any day how much " +
      "was left. When the walls were as high as a house, a storm took the scaffolding and threw it into the sea. Tobias " +
      "said nothing for a whole day. Then he went to the forest, cut new poles, and started again. The lamp came by ship " +
      "from the mainland, packed in straw, and it took eleven people to carry it up the stairs. On the first night the " +
      "whole village stood on the beach and waited. When the light went on, the dogs barked and the children cheered, and " +
      "an old fisherman took off his hat. Since then no boat has been lost at Grey Point. Ada became the keeper after her " +
      "father, and her son after her. Today the lamp is electric and nobody has to climb the stairs, but once a year, on " +
      "the longest night, the people of the village still walk up the cliff with lanterns. They bring bread, soup and " +
      "music, and they stay until the morning. The book with the nails and the ropes is still there, in a glass case by " +
      "the door, open at the first page. Visitors often ask why the first page is torn. Ada tore it herself, the guide " +
      "says, when she was nine years old and needed something to light the stove. Her father was not angry. He told her " +
      "that a house can be built twice, but a cold morning only happens once. Nobody knows if the story is true, but the " +
      "stove is still there too, and in winter the guide keeps it burning so that the visitors can warm their hands. " +
      "Before they leave, most of them climb to the top. There are one hundred and twelve steps, and somewhere near the " +
      "middle a small window looks out over the harbour. On a clear day you can see the mainland from there, and the white " +
      "ferry that crosses twice a day, and sometimes, far out, the dark backs of the whales that pass the point in spring."

  fun run(engine: OmniEngine): EngineReport {
    val first = ask(engine, "Here is a story.\n\n$STORY\n\nRepeat this sentence exactly, and write nothing else: \"$SENTENCE\"", start = true) { null }
    val question = "Count from 1 to 10 in digits, separated by commas. Then write the days of the week, starting with Monday, separated by commas. Write nothing else."
    engine.mark()
    val plain = ask(engine, question, start = false) { null }
    // Undone and done again, as after an interruption, with the answer guessed. Twice, because the phone may be busy.
    val guessed = mutableListOf<String>()
    val turnMs =
      (1..2).minOf {
        engine.rewind()
        val started = SystemClock.elapsedRealtime()
        guessed += ask(engine, question, start = false) { text -> if (plain.startsWith(text)) plain.substring(text.length) else "" }
        SystemClock.elapsedRealtime() - started
      }
    val correct = first.words == SENTENCE.words && plain.words == "$COUNT $DAYS".words && guessed.all { it.words == plain.words }
    if (!correct) Log.w(TAG, "wrong answers: ${(listOf(first, plain) + guessed).map { it.words.take(120) }}")
    return EngineReport(correct, turnMs)
  }

  /** Where the model breaks a line is up to it. */
  private val String.words: String
    get() = trim().replace(Regex("\\s+"), " ")

  private fun ask(engine: OmniEngine, question: String, start: Boolean, guess: (String) -> String?): String {
    val (before, after) = Lfm3Format.turn(ModelInput(user = UserContent(text = question)), afterMessage = !start)
    engine.read((if (start) listOf(Piece("<|startoftext|>", markup = true)) else emptyList()) + before, null, after)
    return checkNotNull(engine.write(MAX_TOKENS, guess))
  }

  /** The answers take under 50. Nonsense doesn't end by itself. */
  private const val MAX_TOKENS = 80
}
