package com.niro.chat.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The accessibility gate for non-text contrast (WCAG 1.4.11) and the focus indicator (WCAG 2.4.11).
 *
 * The audit measured a 10% primary state layer at 1.17:1 as the only focus signal, a field border at
 * 1.29:1 and a composer edge at 1.24:1. [washedOut] reproduces those numbers so the "before" case is
 * pinned down, then every shipped token is measured against every surface it can sit on.
 */
class NiroContrastTest {

    private val lightSurfaces = mapOf(
        "canvas" to NiroLight.background,
        "surfaceContainerLow" to NiroLight.surfaceContainerLow,
        "surfaceContainer" to NiroLight.surfaceContainer,
        "surfaceContainerHigh" to NiroLight.surfaceContainerHigh,
    )

    private val darkSurfaces = mapOf(
        "canvas" to NiroDark.background,
        "surfaceContainerLow" to NiroDark.surfaceContainerLow,
        "surfaceContainer" to NiroDark.surfaceContainer,
        "surfaceContainerHigh" to NiroDark.surfaceContainerHigh,
    )

    private val amoledSurfaces = mapOf(
        "canvas" to NiroAmoledDark.background,
        "surfaceContainerLow" to NiroAmoledDark.surfaceContainerLow,
        "surfaceContainer" to NiroAmoledDark.surfaceContainer,
        "surfaceContainerHigh" to NiroAmoledDark.surfaceContainerHigh,
    )

    /** Reproduces the audited defect: outlineVariant at 50%/40% alpha over the field fill. */
    private fun washedOut(alpha: Float): Color =
        blend(NiroLight.outlineVariant, NiroLight.surfaceContainerLow, alpha)

    @Test
    fun `the washed boundary the audit measured is below the floor`() {
        val field = NiroContrast.ratio(washedOut(0.5f), NiroLight.surfaceContainerLow)
        val composer = NiroContrast.ratio(washedOut(0.4f), NiroLight.surfaceContainerLow)
        assertTrue("field border was $field:1", field < 3f)
        assertTrue("composer edge was $composer:1", composer < 3f)
    }

    @Test
    fun `control edge clears three to one on every surface in every palette`() {
        listOf(NiroControlEdge.light to lightSurfaces, NiroControlEdge.dark to darkSurfaces)
            .forEach { (edge, surfaces) ->
                surfaces.forEach { (name, surface) ->
                    val ratio = NiroContrast.ratio(edge, surface)
                    assertTrue("edge on $name was $ratio:1", ratio >= NiroControlEdge.minRatio)
                }
            }
    }

    @Test
    fun `amoled keeps the dark edge above the floor`() {
        amoledSurfaces.forEach { (name, surface) ->
            val ratio = NiroContrast.ratio(NiroControlEdge.dark, surface)
            assertTrue("edge on AMOLED $name was $ratio:1", ratio >= NiroControlEdge.minRatio)
        }
    }

    @Test
    fun `focus ring is at least two dp and clears three to one in every palette`() {
        assertTrue("ring width was ${NiroFocusRing.width}", NiroFocusRing.width.value >= 2f)
        listOf(NiroFocusRing.light to lightSurfaces, NiroFocusRing.dark to darkSurfaces)
            .forEach { (ring, surfaces) ->
                surfaces.forEach { (name, surface) ->
                    val ratio = NiroContrast.ratio(ring, surface)
                    assertTrue("ring on $name was $ratio:1", ratio >= NiroFocusRing.minRatio)
                }
            }
        amoledSurfaces.forEach { (name, surface) ->
            val ratio = NiroContrast.ratio(NiroFocusRing.dark, surface)
            assertTrue("ring on AMOLED $name was $ratio:1", ratio >= NiroFocusRing.minRatio)
        }
    }

    @Test
    fun `ring and edge are the documented palette colours`() {
        assertTrue(NiroFocusRing.light == NiroLight.primary)
        assertTrue(NiroFocusRing.dark == NiroDark.primary)
        assertTrue(NiroControlEdge.light == NiroLight.outline)
        assertTrue(NiroControlEdge.dark == NiroDark.outline)
    }

    private fun blend(foreground: Color, background: Color, alpha: Float): Color = Color(
        red = foreground.red * alpha + background.red * (1f - alpha),
        green = foreground.green * alpha + background.green * (1f - alpha),
        blue = foreground.blue * alpha + background.blue * (1f - alpha),
        alpha = 1f,
    )
}
