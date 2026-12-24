/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openandroidassistant.tools.ParamKind
import org.openandroidassistant.tools.ToolParam
import org.openandroidassistant.tools.ToolSchema

/** A stretch of a conversation: the model's own markup, or words from outside that must never be read as markup. */
internal data class Piece(val text: String, val markup: Boolean) {
  /** The tokenizer leaves control tokens in [text] alone, but these tags are tokens wherever they appear. */
  val safeText: String
    get() = if (markup) text else text.replace(TAG, "< ")

  private companion object {
    val TAG = Regex("<(?=/?(tools|tool_call|tool_response|additional_tools|think|function|parameter)[=>])")
  }
}

/** How LFM3 models read a conversation and write tool calls: the chat template in the model file, with thinking off. */
internal object Lfm3Format {
  const val CALL_START = "<tool_call>"
  private const val END_OF_MESSAGE = "<|im_end|>\n"
  private const val ASSISTANT = "<|im_start|>assistant\n<think></think>"

  /** The start of every conversation: the system prompt and the tools. */
  fun prompt(spec: SessionSpec): List<Piece> = buildList {
    add(Piece("<|startoftext|><|im_start|>system\n", markup = true))
    add(Piece(spec.systemPrompt, markup = false))
    if (spec.tools.isNotEmpty()) {
      add(Piece("\n\n<tools>\n", markup = true))
      add(Piece(spec.tools.joinToString("\n") { declaration(it).spaced() }, markup = false))
      add(Piece("\n</tools>", markup = true))
    }
    add(Piece(END_OF_MESSAGE, markup = true))
  }

  /**
   * Everything between the assistant's last message and its next one, split where the user's speech goes.
   * [afterMessage]: the assistant spoke last, so its message still has to be closed.
   */
  fun turn(input: ModelInput, afterMessage: Boolean): Pair<List<Piece>, List<Piece>> {
    val before = buildList {
      if (afterMessage) add(Piece(END_OF_MESSAGE, markup = true))
      for (result in input.toolResults) {
        add(Piece("<|im_start|>tool\n<tool_response>\n", markup = true))
        add(Piece(result.content, markup = false))
        add(Piece("\n</tool_response>$END_OF_MESSAGE", markup = true))
      }
      if (input.user != null) add(Piece("<|im_start|>user\n", markup = true))
    }
    val after = buildList {
      input.user?.let { user ->
        add(Piece(listOfNotNull(user.text, user.context).filter { it.isNotBlank() }.joinToString("\n\n"), markup = false))
        add(Piece(END_OF_MESSAGE, markup = true))
      }
      add(Piece(ASSISTANT, markup = true))
    }
    return before to after
  }

  /** What's spoken in a message so far: everything outside its tool calls. */
  fun visibleText(message: String): String =
    message.split(CALL_START).mapIndexed { i, part -> if (i == 0) part else part.substringAfter("</tool_call>", "") }
      .joinToString("").trim()

  private val CALL = Regex("""<function=([^>\n]+)>(.*?)(?=</function>|<function=|</tool_call>|$)""", RegexOption.DOT_MATCHES_ALL)
  private val PARAMETER = Regex("""<parameter=([^>\n]+)>\n?(.*?)(?=\n?</parameter>|\n<parameter=|$)""", RegexOption.DOT_MATCHES_ALL)

  /** The tool calls of a finished message. [firstId] numbers them through the conversation. */
  fun toolCalls(message: String, firstId: Int): List<ModelToolCall> =
    message.split(CALL_START).drop(1).flatMap { CALL.findAll(it) }.mapIndexed { i, call ->
      val (name, body) = call.destructured
      ModelToolCall("call_${firstId + i}", name.trim(), PARAMETER.findAll(body).associate { it.groupValues[1].trim() to value(it.groupValues[2]) })
    }

  /** Values are plain text, except lists. The app's validation reads numbers and booleans from text. */
  private fun value(text: String): Any? =
    if (!text.startsWith("[")) text
    else runCatching { (json.parseToJsonElement(text) as JsonArray).map { (it as JsonPrimitive).content } }.getOrDefault(text)

  private fun declaration(tool: ToolSchema) = buildJsonObject {
    put("name", tool.name)
    put("description", tool.description)
    put("parameters", tool.parametersJsonSchema())
  }

  /** JSON the way the model saw it in training: Python's, with a space after every comma and colon. */
  private fun JsonElement.spaced(): String =
    when (this) {
      is JsonObject -> entries.joinToString(", ", "{", "}") { (k, v) -> "${JsonPrimitive(k)}: ${v.spaced()}" }
      is JsonArray -> joinToString(", ", "[", "]") { it.spaced() }
      is JsonPrimitive -> toString()
    }
}

/**
 * Guesses what the model writes next inside a tool call. Most of a call is fixed by its format and the tool's
 * parameters, and the model checks a whole guess in about the time it takes to write one word.
 */
internal class ToolCallGuesser(tools: List<ToolSchema>) {
  private val tools = tools.associateBy { it.name }
  private val openings = tools.map { "${Lfm3Format.CALL_START}\n${opening(it)}" }

  private fun opening(tool: ToolSchema) = "<function=${tool.name}>\n" + next(tool, emptySet())

  /** What follows a finished parameter: the next one the tool requires, or the end of the call. */
  private fun next(tool: ToolSchema, written: Set<String>): String =
    tool.params.firstOrNull { it.required && it.name !in written }?.let { "<parameter=${it.name}>\n" } ?: "</function>\n</tool_call>"

  /** The likely rest of the tool call [message] ends in, if any; null outside of a call. [heard]: the user's words. */
  fun guess(message: String, heard: String = ""): String? {
    val start = message.lastIndexOf(Lfm3Format.CALL_START)
    if (start < 0 || message.indexOf("</tool_call>", start) >= 0) return null
    val call = message.substring(start)
    val tool = call.substringAfter("<function=", "").takeIf { '>' in it }?.let { tools[it.substringBefore('>')] ?: return "" }
      ?: return commonRest(openings, call)

    val last = call.lastIndexOf('<')
    val tag = call.substring(last)
    val written = Regex("<parameter=([^>\n]+)>").findAll(call).map { it.groupValues[1] }.toSet()
    val rest = next(tool, written)
    return when {
      tag.startsWith("<parameter=") -> {
        val param = tool.params.firstOrNull { it.name == tag.substringAfter('=').substringBefore('>') && '>' in tag }
          ?: return commonRest(tool.params.map { "<parameter=${it.name}>\n" }, tag)
        val value = tag.substringAfter('>').removePrefix("\n")
        when {
          !tag.contains(">\n") -> "\n"
          value.isEmpty() -> ""
          value.endsWith("\n") -> "</parameter>\n$rest"
          else -> {
            val copied = if (param.type == ParamKind.STRING) copy(value, heard) else ""
            copied.ifEmpty { ending(param, value, heard)?.let { "$it\n</parameter>\n$rest" }.orEmpty() }
          }
        }
      }
      tag.startsWith("<function=") -> commonRest(listOf(opening(tool)), tag)
      tag.startsWith("</parameter>") -> commonRest(listOf("</parameter>\n$rest"), tag)
      else -> commonRest(listOf("</function>\n</tool_call>"), tag)
    }
  }

  /** How [value] probably ends, for parameters where that can be told. */
  private fun ending(param: ToolParam, value: String, heard: String): String? =
    when (param.type) {
      ParamKind.ENUM -> commonRest(param.enumValues, value).takeIf { r -> param.enumValues.any { it == value + r } }
      ParamKind.BOOLEAN -> commonRest(listOf("true", "false"), value)
      ParamKind.INTEGER,
      ParamKind.NUMBER,
      ParamKind.HANDLE -> "".takeIf { value.last().isDigit() }
      ParamKind.HANDLE_LIST -> "".takeIf { value.endsWith("]") }
      ParamKind.STRING -> "".takeIf { heard.trimEnd().endsWith(value.takeLast(8), ignoreCase = true) }
    }

  /** What follows the end of [value] in [heard]: names, messages and places are mostly the user's own words. */
  private fun copy(value: String, heard: String): String {
    val words = value.indices.filter { (it == 0 || value[it - 1] == ' ') && value.length - it in 2..40 }
    for (start in words) {
      val at = heard.lastIndexOf(value.substring(start), ignoreCase = true)
      if (at >= 0) return heard.substring(at + value.length - start).trimEnd().take(40)
    }
    return ""
  }

  /** What all [candidates] that start with [text] continue with. */
  private fun commonRest(candidates: List<String>, text: String): String =
    candidates.filter { it.length > text.length && it.startsWith(text) }.reduceOrNull { a, b -> a.commonPrefixWith(b) }?.substring(text.length).orEmpty()
}
