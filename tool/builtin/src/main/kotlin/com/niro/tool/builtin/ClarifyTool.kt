package com.niro.tool.builtin

import com.niro.core.contracts.ClarificationGateway
import com.niro.core.contracts.ClarificationOption
import com.niro.core.contracts.ClarificationOutcome
import com.niro.core.contracts.ClarificationQuestion
import com.niro.core.contracts.ClarificationSelection
import com.niro.core.contracts.PendingClarification
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Asks the user 1 to 5 structured questions and blocks the tool round until they answer.
 *
 * The suspension has no timeout and no default: a missing answer is reported as a cancelled
 * clarification, never as `yes`, never as the first option. That is the whole point of the tool, so a
 * host without a [ClarificationGateway] gets a clear refusal instead of a fabricated reply.
 */
class ClarifyTool(
    private val gateway: ClarificationGateway?,
    private val now: () -> Long = System::currentTimeMillis,
) : ToolProvider {

    override val name: String = "clarify"

    override val description: String =
        "Ask the user 1 to 5 structured questions and wait for the answer. Use it when the request is " +
            "ambiguous and guessing would waste work."

    override fun parametersSchema(): String = """
        {"type":"object","properties":{
          "questions":{"type":"array","minItems":1,"maxItems":5,"items":{
            "type":"object","properties":{
              "id":{"type":"string","description":"Answer key, unique within the call."},
              "question":{"type":"string","description":"The question text."},
              "selection":{"type":"string","enum":["single","multi"],"description":"Default single."},
              "allow_text":{"type":"boolean","description":"Allow a free text answer."},
              "options":{"type":"array","items":{"type":"object","properties":{
                "id":{"type":"string"},
                "label":{"type":"string"},
                "detail":{"type":"string"}
              },"required":["id","label"]}}
            },"required":["id","question"]}
          },
          "tool_call_id":{"type":"string","description":"Optional id of this call, echoed to the UI."}
        },"required":["questions"]}
    """.trimIndent()

    override suspend fun execute(argumentsJson: String): ToolResult {
        val args = parseObject(argumentsJson) ?: return ToolResult.Failure("arguments are not a JSON object")
        val questions = parseQuestions(args) ?: return ToolResult.Failure(
            "questions must be a JSON array of 1 to 5 valid question objects",
        )
        val channel = gateway
            ?: return ToolResult.Failure(
                "clarification is not available: this build has no clarification channel",
            )

        val request = PendingClarification(
            id = "clarify-${args.text("tool_call_id") ?: now().toString()}",
            toolCallId = args.text("tool_call_id"),
            questions = questions,
            createdAtEpochMs = now(),
        )
        return when (val outcome = channel.awaitClarification(request)) {
            is ClarificationOutcome.Cancelled -> ToolResult.Failure(
                "clarification cancelled by the user; no answer was assumed",
            )
            is ClarificationOutcome.Answered -> ToolResult.Success(render(request, outcome))
        }
    }

    private fun render(
        request: PendingClarification,
        outcome: ClarificationOutcome.Answered,
    ): String = buildString {
        append("answered ${request.questions.size} question(s):")
        request.questions.forEach { question ->
            append('\n').append(question.id).append(": ")
            val labels = outcome.answer.selectedFor(question.id).map { id ->
                question.options.firstOrNull { it.id == id }?.label ?: id
            }
            val freeText = outcome.answer.textFor(question.id)
            append(
                when {
                    labels.isNotEmpty() && freeText != null -> "${labels.joinToString(", ")} ($freeText)"
                    labels.isNotEmpty() -> labels.joinToString(", ")
                    freeText != null -> freeText
                    else -> "(no answer)"
                },
            )
        }
    }

    private fun parseQuestions(args: JsonObject): List<ClarificationQuestion>? {
        val array = args["questions"] as? JsonArray ?: return null
        if (array.isEmpty() || array.size > MAX_QUESTIONS) return null
        val parsed = ArrayList<ClarificationQuestion>(array.size)
        for (element in array) {
            val objectElement = element as? JsonObject ?: return null
            val id = objectElement.text("id")?.trim().orEmpty()
            val prompt = objectElement.text("question")?.trim().orEmpty()
            if (id.isEmpty() || prompt.isEmpty()) return null
            if (parsed.any { it.id == id }) return null
            val selection = when (objectElement.text("selection")?.lowercase() ?: "single") {
                "single" -> ClarificationSelection.SINGLE
                "multi" -> ClarificationSelection.MULTI
                else -> return null
            }
            val allowText = objectElement.flag("allow_text") ?: false
            val options = (objectElement["options"] as? JsonArray).orEmpty().mapNotNull { option ->
                val optionObject = option as? JsonObject ?: return@mapNotNull null
                val optionId = optionObject.text("id")?.trim().orEmpty()
                val label = optionObject.text("label")?.trim().orEmpty()
                if (optionId.isEmpty() || label.isEmpty()) return@mapNotNull null
                ClarificationOption(optionId, label, optionObject.text("detail"))
            }
            if (options.size != (objectElement["options"] as? JsonArray)?.size.orZero()) return null
            if (options.size > MAX_OPTIONS) return null
            if (options.map { it.id }.distinct().size != options.size) return null
            if (options.isEmpty() && !allowText) return null
            parsed += ClarificationQuestion(id, prompt, options, selection, allowText)
        }
        return parsed
    }

    private fun Int?.orZero(): Int = this ?: 0

    private companion object {
        const val MAX_QUESTIONS: Int = 5
        const val MAX_OPTIONS: Int = 10
    }
}
