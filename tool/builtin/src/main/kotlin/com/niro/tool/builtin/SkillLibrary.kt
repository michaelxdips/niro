package com.niro.tool.builtin

import java.io.File

/**
 * Installed skills, on disk, one directory per skill:
 *
 * ```
 * skills/pdf-tools/SKILL.md
 * ```
 *
 * Only `SKILL.md` is ever read. That is the whole progressive-disclosure contract: the catalogue is
 * cheap (name and description), the body is fetched on demand, and no other file in a skill directory
 * is loadable, let alone executable. There is deliberately no code path here that starts a process.
 */
class SkillLibrary(val root: File) {

    data class Skill(
        val name: String,
        val description: String,
        val dir: File,
    )

    sealed interface Body {
        data class Text(val name: String, val markdown: String) : Body
        data class Refused(val reason: String) : Body
    }

    /** Everything installed, sorted by name. Never reads a body. */
    fun skills(): List<Skill> {
        val dirs = root.listFiles { file -> file.isDirectory }?.sortedBy { it.name.lowercase() }.orEmpty()
        return dirs.mapNotNull { dir ->
            val document = File(dir, SKILL_FILE)
            if (!document.isFile) return@mapNotNull null
            val raw = runCatching { document.readText() }.getOrNull() ?: return@mapNotNull null
            val front = Frontmatter.parse(raw)
            val name = front["name"]?.takeIf { isValidName(it) } ?: dir.name.takeIf { isValidName(it) }
            if (name == null) return@mapNotNull null
            Skill(
                name = name,
                description = front["description"] ?: firstBodyLine(Frontmatter.strip(raw)),
                dir = dir,
            )
        }
    }

    fun find(name: String): Skill? = skills().firstOrNull { it.name == name }

    /**
     * The body of one skill, frontmatter removed.
     *
     * A name that looks like a script, or that points outside the root, is refused with a reason the
     * model can read, instead of being resolved to a file. Skills are documents, not programs.
     */
    fun body(name: String): Body {
        if (!isValidName(name)) return Body.Refused("not a valid skill name; use the name from skills_list")
        if (looksExecutable(name)) {
            return Body.Refused("a skill body is a document; running a script from a skill directory is not available")
        }
        val skill = find(name) ?: return Body.Refused("no skill named $name")
        val document = File(skill.dir, SKILL_FILE)
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull()
            ?: return Body.Refused("the skill root is not readable")
        val canonical = runCatching { document.canonicalFile }.getOrNull()
            ?: return Body.Refused("the skill body is not readable")
        if (canonicalRoot.path.isNotEmpty() && !canonical.path.startsWith(canonicalRoot.path)) {
            return Body.Refused("the skill body is outside the skill root")
        }
        val raw = runCatching { document.readText() }.getOrNull()
            ?: return Body.Refused("the skill body is not readable")
        return Body.Text(skill.name, Frontmatter.strip(raw))
    }

    /** Saves one skill from a SKILL.md the user picked. Returns the installed skill or a refusal. */
    fun install(markdown: String): Result<Skill> {
        val front = Frontmatter.parse(markdown)
        val name = front["name"]?.takeIf { isValidName(it) }
            ?: return Result.failure(IllegalArgumentException("the skill needs a name: frontmatter `name:` or a file name"))
        val body = Frontmatter.strip(markdown)
        if (body.isBlank()) return Result.failure(IllegalArgumentException("the skill body is empty"))
        val dir = File(root, name)
        if (!dir.mkdirs() && !dir.isDirectory) return Result.failure(IllegalStateException("could not create $name"))
        return runCatching {
            File(dir, SKILL_FILE).writeText(markdown)
            Skill(name, front["description"] ?: firstBodyLine(body), dir)
        }
    }

    /** Removes a skill directory. Refuses anything that resolves outside the root. */
    fun remove(name: String): Boolean {
        if (!isValidName(name)) return false
        val skill = find(name) ?: return false
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return false
        val canonical = runCatching { skill.dir.canonicalFile }.getOrNull() ?: return false
        if (!canonical.path.startsWith(canonicalRoot.path + File.separator)) return false
        return canonical.deleteRecursively()
    }

    companion object {
        const val SKILL_FILE = "SKILL.md"

        private val NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        private val EXECUTABLE = Regex(".*\\.(sh|bash|zsh|py|js|mjs|ts|exe|bat|cmd|ps1|apk|bin|so|dex)$")

        fun isValidName(name: String): Boolean = NAME.matches(name) && !name.contains("..")

        fun looksExecutable(name: String): Boolean = EXECUTABLE.matches(name.lowercase())

        fun firstBodyLine(body: String): String = body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?.take(160)
            .orEmpty()
    }
}

/** The `---` delimited header a SKILL.md may carry. Flat `key: value` only, which is enough. */
internal object Frontmatter {

    fun parse(raw: String): Map<String, String> {
        val lines = raw.replace("\r\n", "\n").lines()
        if (lines.firstOrNull()?.trim() != "---") return emptyMap()
        val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
        if (end < 0) return emptyMap()
        return lines.subList(1, end + 1)
            .mapNotNull { line ->
                val split = line.indexOf(':')
                if (split <= 0) return@mapNotNull null
                val key = line.substring(0, split).trim().lowercase()
                val value = line.substring(split + 1).trim().trim('"', '\'')
                if (key.isEmpty() || value.isEmpty()) null else key to value
            }
            .toMap()
    }

    fun strip(raw: String): String {
        val normalised = raw.replace("\r\n", "\n")
        val lines = normalised.lines()
        if (lines.firstOrNull()?.trim() != "---") return normalised.trim()
        val end = lines.drop(1).indexOfFirst { it.trim() == "---" }
        if (end < 0) return normalised.trim()
        return lines.drop(end + 2).joinToString("\n").trim()
    }
}
