package com.niro.chat.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp

/**
 * The corner radius multiplier every shape token is derived from.
 *
 * Snapshot state for the same reason [NiroMotion.reduceMotion] is: the profile is chosen in Theme
 * Studio while the app is running, and a plain `var` would leave every screen that already read a
 * token with the old radius until something unrelated recomposed it.
 *
 * NiroTheme writes it before content composes.
 */
object NiroRadius {
    var scale by mutableStateOf(1f)
}

/** Three shape profiles. The multiplier is the whole difference: geometry stays one family. */
enum class ShapeProfile(val id: String, val label: String, val scale: Float, val description: String) {
    BALANCED("balanced", "Balanced Atelier", 1f, "The shipped radii: soft enough to read, tight enough to hold a grid"),
    SOFT("soft", "Soft Expressive", 1.6f, "Rounder blocks and sheets, softer grouping"),
    CRISP("crisp", "Crisp Editorial", 0.5f, "Tighter corners, more document and less bubble"),
    ;

    companion object {
        val default: ShapeProfile = BALANCED

        fun fromId(id: String?): ShapeProfile = entries.firstOrNull { it.id == id } ?: default
    }
}

private fun radius(base: Float): RoundedCornerShape = RoundedCornerShape((base * NiroRadius.scale).dp)

/** The Material shape scale for one profile. */
internal fun shapesFor(profile: ShapeProfile): Shapes = Shapes(
    extraSmall = RoundedCornerShape((4f * profile.scale).dp),
    small = RoundedCornerShape((8f * profile.scale).dp),
    medium = RoundedCornerShape((16f * profile.scale).dp),
    large = RoundedCornerShape((24f * profile.scale).dp),
    extraLarge = RoundedCornerShape((28f * profile.scale).dp),
)

/** Material 3 shape scale at the default profile, kept for previews and isolated components. */
internal val NiroShapes = shapesFor(ShapeProfile.BALANCED)

/**
 * Named shape tokens. Shape is Niro's primary grouping signal: message authors, chrome and transient
 * surfaces are separated by corner radius and tint, never by shadow.
 *
 * Every value is read through [NiroRadius], so switching the profile changes them without touching a
 * call site.
 */
object NiroShapeTokens {

    /** Fully rounded: toolbar circles, pills, chips, send/stop. A percentage, so no multiplier. */
    val pill = RoundedCornerShape(percent = 50)

    val composer: RoundedCornerShape get() = radius(28f)
    val card: RoundedCornerShape get() = radius(24f)
    val field: RoundedCornerShape get() = radius(16f)
    val menu: RoundedCornerShape get() = radius(16f)

    /** Fully rounded. Same geometry as [pill]; kept because chips are named at their call sites. */
    val chip: RoundedCornerShape get() = pill

    val sheet: RoundedCornerShape
        get() = RoundedCornerShape(topStart = (28f * NiroRadius.scale).dp, topEnd = (28f * NiroRadius.scale).dp)

    val image: RoundedCornerShape get() = radius(16f)

    /**
     * Message blocks cut the corner that faces their author, so alignment reads at a glance.
     *
     * 16dp was chosen over a fully rounded end: at 20dp+ a one-line bubble renders as a pill, and a
     * pill with a sentence inside reads as a floating badge rather than as speech.
     */
    fun message(isUser: Boolean): RoundedCornerShape = if (isUser) {
        RoundedCornerShape(
            topStart = (16f * NiroRadius.scale).dp,
            topEnd = (16f * NiroRadius.scale).dp,
            bottomStart = (16f * NiroRadius.scale).dp,
            bottomEnd = (6f * NiroRadius.scale).dp,
        )
    } else {
        RoundedCornerShape(
            topStart = (16f * NiroRadius.scale).dp,
            topEnd = (16f * NiroRadius.scale).dp,
            bottomStart = (6f * NiroRadius.scale).dp,
            bottomEnd = (16f * NiroRadius.scale).dp,
        )
    }

    /**
     * Grouped-run variant: inside a run of one author only the *last* block cuts its corner. The cut
     * is the "this bubble's author" signal, so repeating it on every bubble would say nothing.
     */
    fun message(isUser: Boolean, cutCorner: Boolean): RoundedCornerShape {
        if (cutCorner) return message(isUser)
        val r = (16f * NiroRadius.scale).dp
        return RoundedCornerShape(r, r, r, r)
    }
}
