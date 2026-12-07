package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Deterministic daily utility tool (`TOOL-022`): safe recursive-descent arithmetic, unit
 * conversions (temperature, length, weight), and ISO-8601 timezone conversions.
 */
class DailyUtilityTool : ToolProvider {

    override val name: String = "daily_utility"
    override val effect: ToolEffect = ToolEffect.READ_ONLY
    override val description: String =
        "Evaluate arithmetic expressions, convert physical units (C/F/K, km/mi/m, kg/lb), and convert ISO timestamps across timezones."

    override fun parametersSchema(): String =
        """{"type":"object","properties":{"operation":{"type":"string","enum":["math","unit","timezone"]},"expression":{"type":"string"},"value":{"type":"number"},"from":{"type":"string"},"to":{"type":"string"},"iso":{"type":"string"},"target_zone":{"type":"string"}},"required":["operation"]}"""

    override suspend fun execute(argumentsJson: String): ToolResult {
        val obj = runCatching { Json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            ?: return ToolResult.Failure("Invalid JSON arguments.")
        val op = obj["operation"]?.jsonPrimitive?.content?.trim()?.lowercase()
            ?: return ToolResult.Failure("Missing required argument: operation.")

        return when (op) {
            "math" -> {
                val expr = obj["expression"]?.jsonPrimitive?.content?.trim()
                    ?: return ToolResult.Failure("Missing required argument: expression.")
                runCatching { evalMath(expr) }.fold(
                    onSuccess = { ToolResult.Success(it.toString()) },
                    onFailure = { ToolResult.Failure(it.message ?: "Math evaluation error.") },
                )
            }
            "unit" -> {
                val value = obj["value"]?.jsonPrimitive?.doubleOrNull
                    ?: return ToolResult.Failure("Missing numeric argument: value.")
                val from = obj["from"]?.jsonPrimitive?.content?.trim()
                    ?: return ToolResult.Failure("Missing required argument: from.")
                val to = obj["to"]?.jsonPrimitive?.content?.trim()
                    ?: return ToolResult.Failure("Missing required argument: to.")
                runCatching { convertUnit(value, from, to) }.fold(
                    onSuccess = { ToolResult.Success(it.toString()) },
                    onFailure = { ToolResult.Failure(it.message ?: "Unsupported unit conversion.") },
                )
            }
            "timezone" -> {
                val iso = obj["iso"]?.jsonPrimitive?.content?.trim()
                    ?: return ToolResult.Failure("Missing required argument: iso.")
                val zoneStr = obj["target_zone"]?.jsonPrimitive?.content?.trim()
                    ?: return ToolResult.Failure("Missing required argument: target_zone.")
                runCatching {
                    val instant = Instant.parse(iso)
                    val zone = ZoneId.of(zoneStr)
                    DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(zone))
                }.fold(
                    onSuccess = { ToolResult.Success(it) },
                    onFailure = { ToolResult.Failure(it.message ?: "Timezone conversion failed.") },
                )
            }
            else -> ToolResult.Failure("Unsupported operation '$op'.")
        }
    }

    private fun evalMath(expr: String): Double {
        var pos = 0
        fun skipWs() {
            while (pos < expr.length && expr[pos].isWhitespace()) pos++
        }
        lateinit var parseExprRef: () -> Double
        fun parseFactor(): Double {
            skipWs()
            if (pos < expr.length && expr[pos] == '-') {
                pos++
                return -parseFactor()
            }
            if (pos < expr.length && expr[pos] == '+') {
                pos++
                return parseFactor()
            }
            if (pos < expr.length && expr[pos] == '(') {
                pos++
                val inner = parseExprRef()
                skipWs()
                require(pos < expr.length && expr[pos] == ')') { "Missing closing parenthesis." }
                pos++
                return inner
            }
            val start = pos
            while (pos < expr.length && (expr[pos].isDigit() || expr[pos] == '.')) pos++
            require(pos > start) { "Unexpected character in expression at index $pos." }
            return expr.substring(start, pos).toDouble()
        }
        fun parseTerm(): Double {
            var left = parseFactor()
            while (true) {
                skipWs()
                when {
                    pos < expr.length && expr[pos] == '*' -> {
                        pos++
                        left *= parseFactor()
                    }
                    pos < expr.length && expr[pos] == '/' -> {
                        pos++
                        val rhs = parseFactor()
                        require(rhs != 0.0) { "Division by zero." }
                        left /= rhs
                    }
                    else -> return left
                }
            }
        }
        fun parseExpression(): Double {
            var left = parseTerm()
            while (true) {
                skipWs()
                when {
                    pos < expr.length && expr[pos] == '+' -> {
                        pos++
                        left += parseTerm()
                    }
                    pos < expr.length && expr[pos] == '-' -> {
                        pos++
                        left -= parseTerm()
                    }
                    else -> return left
                }
            }
        }
        parseExprRef = ::parseExpression
        val result = parseExpression()
        skipWs()
        require(pos == expr.length) { "Unexpected trailing characters in expression." }
        return result
    }

    private fun convertUnit(value: Double, from: String, to: String): Double {
        val f = from.lowercase()
        val t = to.lowercase()
        if (f == t) return value
        return when {
            f == "c" && t == "f" -> value * 9.0 / 5.0 + 32.0
            f == "f" && t == "c" -> (value - 32.0) * 5.0 / 9.0
            f == "c" && t == "k" -> value + 273.15
            f == "k" && t == "c" -> value - 273.15
            f in LENGTH_TO_METERS && t in LENGTH_TO_METERS ->
                value * LENGTH_TO_METERS.getValue(f) / LENGTH_TO_METERS.getValue(t)
            f in MASS_TO_KG && t in MASS_TO_KG ->
                value * MASS_TO_KG.getValue(f) / MASS_TO_KG.getValue(t)
            else -> throw IllegalArgumentException("Unsupported conversion: $from -> $to")
        }
    }

    companion object {
        private val LENGTH_TO_METERS = mapOf(
            "m" to 1.0,
            "km" to 1000.0,
            "cm" to 0.01,
            "mm" to 0.001,
            "mi" to 1609.344,
            "ft" to 0.3048,
        )
        private val MASS_TO_KG = mapOf(
            "kg" to 1.0,
            "g" to 0.001,
            "lb" to 0.45359237,
        )
    }
}
