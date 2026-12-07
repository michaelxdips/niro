package com.niro.core.tools

import com.niro.core.contracts.StructuredOutputSchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

sealed interface StructuredValidationResult {
    data class Valid(val parsed: JsonElement) : StructuredValidationResult
    data class Invalid(val errors: List<String>) : StructuredValidationResult
}

/**
 * Validates model output against a JSON Schema subset (`type`, `required`, `properties`) before
 * downstream state or UI consumes it, and supplies a single bounded repair prompt (`GAP-029`).
 */
object StructuredOutputValidator {

    fun validate(rawOutput: String, schemaJson: String): StructuredValidationResult {
        val cleaned = stripCodeFence(rawOutput.trim())
        val parsed = runCatching { Json.parseToJsonElement(cleaned) }.getOrElse { err ->
            return StructuredValidationResult.Invalid(listOf("Output is not valid JSON: ${err.message ?: "parse error"}"))
        }
        val schema = runCatching { Json.parseToJsonElement(schemaJson).jsonObject }.getOrElse { err ->
            return StructuredValidationResult.Invalid(listOf("Invalid schema JSON: ${err.message ?: "parse error"}"))
        }

        val errors = mutableListOf<String>()
        validateNode(path = "$", element = parsed, schema = schema, errors = errors)
        return if (errors.isEmpty()) {
            StructuredValidationResult.Valid(parsed)
        } else {
            StructuredValidationResult.Invalid(errors)
        }
    }

    fun buildBoundedRetryPrompt(
        schema: StructuredOutputSchema,
        errors: List<String>,
        attempt: Int,
        maxRetries: Int = 1,
    ): String? {
        if (attempt >= maxRetries) return null
        val details = errors.take(5).joinToString("; ")
        return "The previous response did not match JSON Schema '${schema.name}': $details. " +
            "Return only valid JSON matching the schema without markdown prose."
    }

    private fun validateNode(
        path: String,
        element: JsonElement,
        schema: JsonObject,
        errors: MutableList<String>,
    ) {
        val expectedType = schema["type"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
        if (expectedType != null && !matchesType(element, expectedType)) {
            errors += "Field '$path' expected type '$expectedType'"
            return
        }

        if (element is JsonObject) {
            val required = schema["required"]
                ?.let { runCatching { it.jsonArray }.getOrNull() }
                ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                .orEmpty()
            for (reqKey in required) {
                if (!element.containsKey(reqKey) || element[reqKey] is JsonNull) {
                    errors += "Missing required field '$reqKey' at '$path'"
                }
            }
            val props = schema["properties"]?.let { runCatching { it.jsonObject }.getOrNull() }
            if (props != null) {
                for ((key, propSchemaEl) in props) {
                    val propValue = element[key] ?: continue
                    val propSchema = runCatching { propSchemaEl.jsonObject }.getOrNull() ?: continue
                    validateNode("$path.$key", propValue, propSchema, errors)
                }
            }
        } else if (element is JsonArray) {
            val itemSchema = schema["items"]?.let { runCatching { it.jsonObject }.getOrNull() }
            if (itemSchema != null) {
                element.forEachIndexed { idx, item ->
                    validateNode("$path[$idx]", item, itemSchema, errors)
                }
            }
        }
    }

    private fun matchesType(element: JsonElement, expectedType: String): Boolean = when (expectedType) {
        "object" -> element is JsonObject
        "array" -> element is JsonArray
        "string" -> element is JsonPrimitive && element.isString
        "boolean" -> element is JsonPrimitive && !element.isString && element.booleanOrNull != null
        "integer" -> element is JsonPrimitive && !element.isString && element.longOrNull != null
        "number" -> element is JsonPrimitive && !element.isString && element.doubleOrNull != null
        "null" -> element is JsonNull
        else -> true
    }

    private fun stripCodeFence(text: String): String {
        if (!text.startsWith("```")) return text
        val lines = text.lines()
        if (lines.size < 2) return text
        val endIdx = lines.indexOfLast { it.trim() == "```" }
        return if (endIdx > 0) lines.subList(1, endIdx).joinToString("\n").trim() else text
    }
}
