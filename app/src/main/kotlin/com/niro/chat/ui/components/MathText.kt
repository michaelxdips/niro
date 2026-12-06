package com.niro.chat.ui.components

/**
 * LaTeX to Unicode for chat answers.
 *
 * Deliberately not a TeX engine. A typesetting dependency cannot be verified offline, and a WebView
 * is out of scope by policy, so the supported subset is flattened into the plain reading form a
 * person would write on paper: fractions become `a/b`, roots become `√(x)`, super/subscripts become
 * real Unicode, and Greek/operators become their symbols. Everything the subset does not know is kept
 * verbatim, so an unsupported command is *visible* rather than silently swallowed.
 *
 * Pure Kotlin, no Compose: see MathTextTest.
 */
private val greek = mapOf(
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
    "varepsilon" to "ϵ", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ",
    "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ", "phi" to "φ",
    "varphi" to "ϕ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
    "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
)

private val symbols = mapOf(
    "cdot" to "·", "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓",
    "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
    "approx" to "≈", "equiv" to "≡", "sim" to "∼", "propto" to "∝",
    "infty" to "∞", "sum" to "Σ", "prod" to "∏", "int" to "∫", "oint" to "∮",
    "partial" to "∂", "nabla" to "∇", "sqrt" to "√",
    "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "leftrightarrow" to "↔",
    "Rightarrow" to "⇒", "Leftarrow" to "⇐", "mapsto" to "↦",
    "in" to "∈", "notin" to "∉", "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃",
    "cup" to "∪", "cap" to "∩", "emptyset" to "∅",
    "forall" to "∀", "exists" to "∃", "neg" to "¬", "land" to "∧", "lor" to "∨",
    "angle" to "∠", "degree" to "°", "prime" to "′", "ldots" to "…", "dots" to "…",
    "quad" to " ", "qquad" to "  ",
)

private val superscripts = mapOf(
    '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵', '6' to '⁶',
    '7' to '⁷', '8' to '⁸', '9' to '⁹', '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽',
    ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ', 'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ',
    'd' to 'ᵈ', 'e' to 'ᵉ', 'k' to 'ᵏ', 'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ', 't' to 'ᵗ',
)

private val subscripts = mapOf(
    '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅', '6' to '₆',
    '7' to '₇', '8' to '₈', '9' to '₉', '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍',
    ')' to '₎', 'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
    'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ',
    't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
)

private fun toSuperscript(text: String): String {
    val mapped = buildString { text.forEach { append(superscripts[it] ?: return@forEach) } }
    return if (mapped.length == text.length) mapped else "^( $text )"
}

private fun toSubscript(text: String): String {
    val mapped = buildString { text.forEach { append(subscripts[it] ?: return@forEach) } }
    return if (mapped.length == text.length) mapped else "_( $text )"
}

/** Reads a balanced `{...}` group starting at [start]; returns its content and the index after `}`. */
private fun readGroup(tex: String, start: Int): Pair<String, Int>? {
    if (start >= tex.length || tex[start] != '{') return null
    var depth = 0
    var index = start
    while (index < tex.length) {
        when (tex[index]) {
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return tex.substring(start + 1, index) to index + 1
            }
        }
        index++
    }
    return null
}

/** Reads a command name (`\name`) starting at the backslash, or null when not a command. */
private fun readCommand(tex: String, start: Int): String? {
    if (start >= tex.length || tex[start] != '\\') return null
    var end = start + 1
    while (end < tex.length && tex[end].isLetter()) end++
    return if (end == start + 1) null else tex.substring(start + 1, end)
}

/**
 * Flattens a TeX fragment into its Unicode reading form. Never throws and never drops unknown input.
 */
fun texToUnicode(tex: String): String {
    val out = StringBuilder()
    var index = 0
    while (index < tex.length) {
        val char = tex[index]
        when {
            char == '\\' -> {
                val command = readCommand(tex, index)
                if (command == null) {
                    // Escaped punctuation such as `\{` and `\%`, or a lone backslash.
                    val next = tex.getOrNull(index + 1)
                    if (next != null && !next.isLetter()) {
                        out.append(next)
                        index += 2
                    } else {
                        out.append(char)
                        index++
                    }
                    continue
                }
                val afterCommand = index + command.length + 1
                when (command) {
                    "frac" -> {
                        val numerator = readGroup(tex, afterCommand)
                        val denominator = numerator?.let { readGroup(tex, it.second) }
                        if (numerator != null && denominator != null) {
                            out.append(texToUnicode(numerator.first))
                            out.append('/')
                            out.append(texToUnicode(denominator.first))
                            index = denominator.second
                        } else {
                            out.append(command)
                            index = afterCommand
                        }
                        continue
                    }

                    "sqrt" -> {
                        val group = readGroup(tex, afterCommand)
                        if (group != null) {
                            out.append('√').append('(').append(texToUnicode(group.first)).append(')')
                            index = group.second
                        } else {
                            out.append('√')
                            index = afterCommand
                        }
                        continue
                    }

                    "text", "mathrm", "operatorname", "mathit" -> {
                        val group = readGroup(tex, afterCommand)
                        if (group != null) {
                            out.append(group.first)
                            index = group.second
                        } else {
                            index = afterCommand
                        }
                        continue
                    }

                    "left", "right", "big", "Big", "bigl", "bigr" -> {
                        index = afterCommand
                        continue
                    }
                }

                when {
                    greek.containsKey(command) -> out.append(greek.getValue(command))
                    symbols.containsKey(command) -> out.append(symbols.getValue(command))
                    // Unknown command stays visible instead of vanishing.
                    else -> out.append('\\').append(command)
                }
                index = afterCommand
            }

            char == '^' || char == '_' -> {
                val group = readGroup(tex, index + 1)
                val script = if (group != null) group.first else tex.getOrNull(index + 1)?.toString()
                if (script != null) {
                    out.append(if (char == '^') toSuperscript(script) else toSubscript(script))
                    index = if (group != null) group.second else index + 2
                } else {
                    out.append(char)
                    index++
                }
            }

            char == '{' || char == '}' -> index++
            char == '~' -> {
                out.append(' ')
                index++
            }

            char.isWhitespace() -> {
                // TeX ignores line breaks; keep one space between words.
                if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                index++
            }

            else -> {
                out.append(char)
                index++
            }
        }
    }
    return out.toString().trim()
}

/**
 * Inline `$...$` is only treated as math when the delimiters hug their content. That single rule is
 * what keeps prices ("costs $5 and $10") and shell variables out of the math renderer.
 */
internal fun looksLikeInlineMath(content: String): Boolean {
    if (content.isBlank()) return false
    if (content.first().isWhitespace() || content.last().isWhitespace()) return false
    if (content.length > 200) return false
    // A lone currency amount (`$5`) has no closing delimiter at all; the caller already checked that.
    // A digit followed by a space then text still reads as prose, so require at least one maths hint.
    return content.any { it == '\\' || it == '^' || it == '_' || it == '=' || it == '+' || it == '·' || it == '/' } ||
        content.any { it.code in 0x0370..0x03FF } ||
        content.all { it.isLetter() || it.isDigit() }
}
