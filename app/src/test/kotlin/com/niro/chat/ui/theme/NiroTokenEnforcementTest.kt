package com.niro.chat.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design findings D7 (token enforcement) and D8 (icon and control scale), as a gate.
 *
 * D7: a design token that is not measured is a comment. The type scale, the spacing roles and the
 * palette's core slots are asserted here, so an edit that silently drops body text below the
 * legibility floor or leaves a role Unspecified fails the build.
 *
 * D8: the icon scale is derived from the control, and every control is lifted to the 48dp target.
 */
class NiroTokenEnforcementTest {

    private val bodyStyles = listOf(
        "message" to NiroTypography.message,
        "quote" to NiroTypography.quote,
        "code" to NiroTypography.code,
        "inlineCode" to NiroTypography.inlineCode,
        "toolOutput" to NiroTypography.toolOutput,
        "thinking" to NiroTypography.thinking,
        "bodySmall" to NiroTypography.m3.bodySmall,
        "bodyMedium" to NiroTypography.m3.bodyMedium,
        "bodyLarge" to NiroTypography.m3.bodyLarge,
        "labelSmall" to NiroTypography.m3.labelSmall,
        "labelMedium" to NiroTypography.m3.labelMedium,
        "labelLarge" to NiroTypography.m3.labelLarge,
    )

    @Test
    fun everyReadingStyleStaysAboveTheLegibilityFloor() {
        bodyStyles.forEach { (name, style) ->
            val size = style.fontSize.value
            val leading = style.lineHeight.value
            assertTrue("$name is ${size}sp, below the 11sp floor", size >= 11f)
            assertTrue("$name has ${leading}sp leading for ${size}sp text", leading >= size * 1.25f)
        }
    }

    @Test
    fun theAnswerBodyIsTheDocumentedFifteenOverTwentyThree() {
        assertEquals(15f, NiroTypography.message.fontSize.value, 0.01f)
        assertEquals(23f, NiroTypography.message.lineHeight.value, 0.01f)
        assertTrue("a quote is body prose, not a second style", NiroTypography.quote == NiroTypography.message)
    }

    @Test
    fun spacingRolesAreScaleStepsNotNewNumbers() {
        assertEquals(NiroSpacing.md, NiroSpacing.screenMarginChat)
        assertEquals(NiroSpacing.lg, NiroSpacing.screenMarginSettings)
        assertEquals(4f, NiroSpacing.xs.value, 0.01f)
        assertEquals(8f, NiroSpacing.sm.value, 0.01f)
        assertEquals(12f, NiroSpacing.md.value, 0.01f)
        assertEquals(16f, NiroSpacing.lg.value, 0.01f)
        assertEquals(24f, NiroSpacing.xl.value, 0.01f)
        assertEquals(32f, NiroSpacing.xxl.value, 0.01f)
        val steps = listOf(
            NiroSpacing.xs,
            NiroSpacing.sm,
            NiroSpacing.md,
            NiroSpacing.lg,
            NiroSpacing.xl,
            NiroSpacing.xxl,
        ).map { it.value }
        assertTrue(steps.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun theTouchFloorIsFortyEightDpEverywhere() {
        assertTrue(NiroSpacing.minTouchTarget.value >= 48f)
        assertTrue(NiroControlScale.minimumTarget.value >= 48f)
        assertEquals(NiroSpacing.minTouchTarget.value, NiroControlScale.minimumTarget.value, 0.01f)
    }

    @Test
    fun aVisualControlIsNeverDrawnSmallerThanTheControlScale() {
        assertEquals(NiroSpacing.iconButtonSize, NiroControlScale.minimumVisual)
        assertEquals(NiroSpacing.iconButtonSize.value, NiroControlScale.visual(32.dp).value, 0.01f)
        assertEquals(52f, NiroControlScale.visual(52.dp).value, 0.01f)
    }

    @Test
    fun aTouchTargetIsLiftedButNeverLowered() {
        assertEquals(48f, NiroControlScale.target(36.dp).value, 0.01f)
        assertEquals(48f, NiroControlScale.target(48.dp).value, 0.01f)
        assertEquals(52f, NiroControlScale.target(52.dp).value, 0.01f)
    }

    @Test
    fun theIconScaleIsOrderedAndDerivedFromTheControl() {
        assertTrue(NiroIconScale.compact.value < NiroIconScale.standard.value)
        assertTrue(NiroIconScale.standard.value < NiroIconScale.large.value)
        assertEquals(NiroIconScale.compact, NiroIconScale.glyphFor(32.dp))
        assertEquals(NiroIconScale.compact, NiroIconScale.glyphFor(43.dp))
        assertEquals(NiroIconScale.standard, NiroIconScale.glyphFor(44.dp))
        assertEquals(NiroIconScale.standard, NiroIconScale.glyphFor(NiroSpacing.minTouchTarget))
        assertEquals(NiroIconScale.large, NiroIconScale.glyphFor(64.dp))
        assertEquals(NiroIconScale.large, NiroIconScale.glyphFor(120.dp))
    }

    @Test
    fun aGlyphIsAlwaysSmallerThanTheControlThatHostsIt() {
        listOf(32, 40, 44, 48, 56, 64, 96).forEach { size ->
            val glyph = NiroIconScale.glyphFor(size.dp)
            assertTrue("${size}dp control got a ${glyph.value}dp glyph", glyph.value < size)
        }
    }

    @Test
    fun everyCoreColourRoleIsOpaqueAndDefined() {
        listOf("light" to NiroLight, "dark" to NiroDark, "amoled" to NiroAmoledDark).forEach { (name, scheme) ->
            coreRoles(scheme).forEach { (role, color) ->
                assertFalse("$name/$role is Unspecified", color == Color.Unspecified)
                assertEquals("$name/$role is not opaque", 1f, color.alpha, 0.01f)
            }
        }
    }

    @Test
    fun bodyTextClearsFourPointFiveToOneInEveryPalette() {
        val surfaces = listOf("light" to NiroLight, "dark" to NiroDark, "amoled" to NiroAmoledDark)
        surfaces.forEach { (name, scheme) ->
            assertTrue(
                "$name onSurface on background was ${NiroContrast.ratio(scheme.onSurface, scheme.background)}:1",
                NiroContrast.ratio(scheme.onSurface, scheme.background) >= 4.5f,
            )
            assertTrue(
                "$name onSurfaceVariant on surfaceContainerLow was " +
                    "${NiroContrast.ratio(scheme.onSurfaceVariant, scheme.surfaceContainerLow)}:1",
                NiroContrast.ratio(scheme.onSurfaceVariant, scheme.surfaceContainerLow) >= 4.5f,
            )
            assertTrue(
                "$name primary on background was ${NiroContrast.ratio(scheme.primary, scheme.background)}:1",
                NiroContrast.ratio(scheme.primary, scheme.background) >= 4.5f,
            )
            assertTrue(
                "$name error on background was ${NiroContrast.ratio(scheme.error, scheme.background)}:1",
                NiroContrast.ratio(scheme.error, scheme.background) >= 4.5f,
            )
        }
    }

    @Test
    fun iconScaleKeepsItsGlyphSizesAndBandBoundaries() {
        assertEquals(44f, NiroControlScale.minimumVisual.value, 0f)
        assertEquals(20f, NiroIconScale.compact.value, 0f)
        assertEquals(24f, NiroIconScale.standard.value, 0f)
        assertEquals(32f, NiroIconScale.large.value, 0f)

        listOf(
            32f to 20f,
            43.99f to 20f,
            44f to 24f,
            63.99f to 24f,
            64f to 32f,
        ).forEach { (container, expected) ->
            assertEquals("${container}dp container", expected, NiroIconScale.glyphFor(container.dp).value, 0f)
        }
    }

    @Test
    fun sharedComponentsMarkdownComposerAndThemeStudioUseVisualTokens() {
        val uiRoot = kotlinSourceRoot().resolve("com/niro/chat/ui")
        val components = checkNotNull(uiRoot.resolve("components").listFiles())
        val files = components.filter {
            it.extension == "kt" && (it.name.startsWith("Niro") || it.name in setOf("Markdown.kt", "Composer.kt"))
        } + uiRoot.resolve("settings/ThemeStudioScreen.kt")
        assertTrue(files.any { it.name == "Markdown.kt" })
        assertTrue(files.any { it.name == "Composer.kt" })

        val violations = files.flatMap { file ->
            val allowed = legacyVisualLines[file.name].orEmpty().toMutableList()
            visualLiteralLocations(file.readText()).mapNotNull { (number, line) ->
                if (allowed.remove(line)) null else "${file.relativeTo(uiRoot).invariantSeparatorsPath}:$number: $line"
            }
        }
        assertTrue("Use theme tokens for visual values:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun nativeUiDoesNotDeclareDimensionsOrColorsOutsideTheme() {
        val appRoot = kotlinSourceRoot().resolve("com/niro/chat")
        val uiRoot = appRoot.resolve("ui")
        val files = (uiRoot.walkTopDown().onEnter { it != uiRoot.resolve("theme") } +
            appRoot.resolve("voice").walkTopDown() + sequenceOf(appRoot.resolve("MainActivity.kt")))
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        assertTrue("No native UI source files found", files.isNotEmpty())
        val violations = files.flatMap { file ->
            visualLiteralLocations(file.readText(), nativeDimensionOrColor).map { (number, line) ->
                "${file.relativeTo(appRoot).invariantSeparatorsPath}:$number: $line"
            }
        }
        assertTrue("Declare native UI dimensions and colors in ui/theme:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun visualLiteralGuardCatchesNewSizesColorsAndOpacities() {
        val code = """
            width = NiroSpacing.md
            width = 3.dp
            fontSize = 11.sp
            color = Color(
                0xFF767676,
            )
            color.copy(alpha = .45f)
            // Example: 12.dp
        """.trimIndent()
        assertEquals(listOf(2, 3, 4, 7), visualLiteralLocations(code).map { it.first })
    }

    // Wave 8A gates shared Niro primitives, Composer, Markdown and Theme Studio. Other feature
    // screens are outside this scan. These exact existing lines may disappear but cannot multiply.
    private val legacyVisualLines = mapOf(
        // Zero-length layout sentinels in the Composer's constraints, not visual sizing roles.
        "Composer.kt" to listOf(
            "reservedTop: Dp = 0.dp,",
            "availableHeight = (maxHeight - top - bottom - reservedTop).coerceAtLeast(0.dp),",
            ".padding(horizontal = NiroSpacing.xs, vertical = if (compact) 0.dp else NiroSpacing.sm)",
        ),
        // Existing error, divider, menu and disabled-state tints pending shared state-color tokens.
        "NiroFields.kt" to listOf("errorContainerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),"),
        "NiroOverlays.kt" to listOf(
            "modifier = modifier.niroHairline(NiroShapeTokens.menu, alpha = 0.3f),",
            "!enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)",
        ),
        "NiroSurfaces.kt" to listOf(
            ".background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),",
            "tint = if (enabled) leadingIconTint else leadingIconTint.copy(alpha = 0.4f),",
            "MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)",
        ),
    )

    private val nativeDimensionOrColor = Regex(
        """\b[0-9]+(?:\.[0-9]+)?\.(?:dp|sp)\b|\b(?:Color|Dp|TextUnit)\s*\(\s*[0-9]|\bColor\.(?:Black|White|Red|Blue|Green|Gray|LightGray|DarkGray|Yellow|Cyan|Magenta)\b""",
    )

    private fun visualLiteralLocations(
        text: String,
        literals: Regex = Regex(nativeDimensionOrColor.pattern + """|\balpha\s*=\s*(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)[fF]?\b"""),
    ): List<Pair<Int, String>> {
        val lines = text.lines()
        val code = lines.joinToString("\n") { line ->
            if (line.trimStart().startsWith("//") || line.trimStart().startsWith("*")) "" else line
        }
        return literals.findAll(code).map { match ->
            val lineIndex = code.take(match.range.first).count { it == '\n' }
            lineIndex + 1 to lines[lineIndex].trim()
        }.toList()
    }

    private fun kotlinSourceRoot(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        return checkNotNull(
            generateSequence(start) { it.parentFile }
                .map { File(it, "app/src/main/kotlin") }
                .firstOrNull { it.isDirectory },
        ) { "Cannot find app/src/main/kotlin from ${start.path}" }
    }

    @Test
    fun kotlinSourcesContainNoEmDashes() {
        val sourceRoot = kotlinSourceRoot()
        val sourceFiles = sourceRoot.walkTopDown()
            .onFail { file, error -> throw IllegalStateException("Cannot scan ${file.path}", error) }
            .filter { it.isFile }
            .toList()
        assertTrue("No source files found in ${sourceRoot.path}", sourceFiles.isNotEmpty())

        val violations = sourceFiles.flatMap { file ->
            emDashLocations(file.relativeTo(sourceRoot).invariantSeparatorsPath, file.readText())
        }
        assertTrue("Em dash found in source:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun emDashGuardReportsEveryAffectedLine() {
        val source = "val clean = \"-\"\r\n// comment \u2014 example\nval text = \"left\u2014right\""
        assertEquals(
            listOf("nested/Sample.kt:2", "nested/Sample.kt:3"),
            emDashLocations("nested/Sample.kt", source),
        )
        assertTrue(emDashLocations("Clean.kt", "val clean = \"-\"").isEmpty())
    }

    private fun emDashLocations(path: String, text: String): List<String> =
        text.lineSequence()
            .mapIndexedNotNull { index, line ->
                if ('\u2014' in line) "$path:${index + 1}" else null
            }
            .toList()

    private fun coreRoles(scheme: ColorScheme): List<Pair<String, Color>> = listOf(
        "primary" to scheme.primary,
        "onPrimary" to scheme.onPrimary,
        "primaryContainer" to scheme.primaryContainer,
        "onPrimaryContainer" to scheme.onPrimaryContainer,
        "secondaryContainer" to scheme.secondaryContainer,
        "onSecondaryContainer" to scheme.onSecondaryContainer,
        "background" to scheme.background,
        "onBackground" to scheme.onBackground,
        "surface" to scheme.surface,
        "onSurface" to scheme.onSurface,
        "surfaceContainerLow" to scheme.surfaceContainerLow,
        "onSurfaceVariant" to scheme.onSurfaceVariant,
        "outline" to scheme.outline,
        "error" to scheme.error,
        "onError" to scheme.onError,
    )
}
