package com.niro.tool.builtin

import com.niro.core.contracts.ToolEffect
import com.niro.core.contracts.ToolProvider
import com.niro.core.contracts.ToolResult
import com.niro.core.tools.clampUtf8

/**
 * Progressive disclosure, as two read-only tools.
 *
 * `skills_list` is the catalogue: one line per skill, no body. `skill_view` returns the body of one
 * skill, once, when the model decides it needs it. Nothing here executes anything: the only file the
 * library will open is `SKILL.md`, and a request for a script is refused with a reason.
 *
 * This class is not registered by [BuiltinTools]; the composition root calls [register], because a
 * skills directory is a user-provided input and the app decides where it lives.
 */
class SkillTools(
    private val library: SkillLibrary,
    private val limits: OutputLimits = OutputLimits(),
) {

    /** `skills_list`: names and descriptions only. */
    inner class ListTool : ToolProvider {

        override val name: String = LIST
        override val effect: ToolEffect = ToolEffect.READ_ONLY
        override val description: String =
            "List the installed skills: a name and one-line description each. Call skill_view for the body."

        override fun parametersSchema(): String = """{"type":"object","properties":{},"required":[]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val skills = library.skills()
            if (skills.isEmpty()) return ToolResult.Success("(no skills installed)")
            val body = skills.joinToString("\n") { skill ->
                if (skill.description.isBlank()) "- ${skill.name}" else "- ${skill.name}: ${skill.description}"
            }
            return ToolResult.Success(clampUtf8(body, limits.maxBytes))
        }
    }

    /** `skill_view`: the body of exactly one skill, on demand. */
    inner class ViewTool : ToolProvider {

        override val name: String = VIEW
        override val effect: ToolEffect = ToolEffect.READ_ONLY
        override val description: String =
            "Read one skill's instructions. Use it only when the skill is relevant to the current task."

        override fun parametersSchema(): String = """
            {"type":"object","properties":{
              "name":{"type":"string","description":"Skill name from skills_list."}
            },"required":["name"]}
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val args = parseObject(argumentsJson)
                ?: return ToolResult.Failure("arguments are not a JSON object")
            val name = args.text("name")?.trim().orEmpty()
            if (name.isEmpty()) return ToolResult.Failure("missing required argument: name")
            return when (val body = library.body(name)) {
                is SkillLibrary.Body.Refused -> ToolResult.Failure(body.reason)
                is SkillLibrary.Body.Text -> ToolResult.Success(clampUtf8(body.markdown, limits.maxBytes))
            }
        }
    }

    companion object {
        const val LIST = "skills_list"
        const val VIEW = "skill_view"

        /** Both are reads; neither can mutate a skill or start a process. */
        val tiers: Map<String, com.niro.core.tools.ToolTier> = mapOf(
            LIST to com.niro.core.tools.ToolTier.READ_ONLY,
            VIEW to com.niro.core.tools.ToolTier.READ_ONLY,
        )

        /**
         * Registers the catalog and the reader over an existing registry. Kept separate from
         * `BuiltinTools.register` so the skills directory stays an explicit input of the app.
         */
        fun register(
            registry: com.niro.core.tools.ToolRegistry,
            library: SkillLibrary,
            limits: OutputLimits = OutputLimits(),
        ): SkillTools {
            val tools = SkillTools(library, limits)
            registry.register(tools.ListTool())
            registry.register(tools.ViewTool())
            return tools
        }
    }
}
