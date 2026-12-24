/*
 * Copyright 2026 OpenAndroidAssistant contributors
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package org.openandroidassistant.tools

import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.openandroidassistant.model.parametersJsonSchema

class ToolSchemaTest {
  @Test
  fun emitsRequiredListAndNumericBounds() {
    val schema =
      ToolSchema(
        name = "set_alarm",
        description = "Create an alarm.",
        params =
          listOf(
            ToolParam(
              name = "hour",
              type = ParamKind.INTEGER,
              description = "Local hour.",
              minimum = 0.0,
              maximum = 23.0,
            ),
            ToolParam(
              name = "label",
              type = ParamKind.STRING,
              description = "Optional label.",
              required = false,
            ),
          ),
      )

    val parameters = schema.parametersJsonSchema()
    val hour = parameters.getValue("properties").jsonObject.getValue("hour").jsonObject
    assertEquals(0.0, hour.getValue("minimum").jsonPrimitive.double, 0.0)
    assertEquals(23.0, hour.getValue("maximum").jsonPrimitive.double, 0.0)
    assertEquals(listOf("hour"), parameters.getValue("required").jsonArray.map { it.jsonPrimitive.content })
  }

  @Test
  fun rejectsInvalidToolAndParameterDeclarations() {
    assertThrows(IllegalArgumentException::class.java) {
      ToolSchema("Bad Name", "Description.", emptyList())
    }
    assertThrows(IllegalArgumentException::class.java) {
      ToolParam("choice", ParamKind.ENUM, "Choose.")
    }
    assertThrows(IllegalArgumentException::class.java) {
      ToolParam(
        "recipient",
        ParamKind.STRING,
        "Recipient.",
        handleType = HandleType.CONTACT,
      )
    }
    assertThrows(IllegalArgumentException::class.java) {
      ToolParam("query", ParamKind.STRING, "Search text.", minimum = 1.0)
    }
    assertThrows(IllegalArgumentException::class.java) {
      ToolParam(
        "window",
        ParamKind.ENUM,
        "Time window.",
        enumValues = listOf("today", "today"),
      )
    }
  }

  @Test
  fun handleTypeIsHostPolicyAndNotLeakedIntoModelSchema() {
    val param =
      ToolParam(
        "recipient",
        ParamKind.HANDLE,
        "A contact id.",
        handleType = HandleType.CONTACT,
      )
    val json = ToolSchema("call", "Calls someone.", listOf(param)).parametersJsonSchema().getValue("properties").jsonObject.getValue("recipient").jsonObject
    assertEquals(setOf("type", "description"), json.keys)
    assertEquals("string", json.getValue("type").jsonPrimitive.content)
  }
}
