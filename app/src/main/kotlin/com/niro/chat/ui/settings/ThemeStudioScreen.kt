package com.niro.chat.ui.settings

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.niro.chat.R
import com.niro.chat.data.AppSettings
import com.niro.chat.ui.components.NiroBadge
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroHapticKind
import com.niro.chat.ui.components.NiroPrimaryButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroSegmentedSelector
import com.niro.chat.ui.components.NiroTactileSlider
import com.niro.chat.ui.components.NiroTextButton
import com.niro.chat.ui.components.NiroTextField
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.components.niroPressScale
import com.niro.chat.ui.components.rememberNiroHaptics
import com.niro.chat.ui.preview.Wave8Preview
import com.niro.chat.ui.preview.Wave8PreviewTheme
import com.niro.chat.ui.theme.CustomFont
import com.niro.chat.ui.theme.DynamicColorState
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipPaletteSwatches
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroControlColors
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroPalettes
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroThemeStudioMetrics
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.PaletteStyle
import com.niro.chat.ui.theme.SeedExtractor
import com.niro.chat.ui.theme.ShapeProfile
import com.niro.chat.ui.theme.ThemePreset
import com.niro.chat.ui.theme.niroControlBorder
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Live Theme Studio: interactive mini-chat preview, visual preset cards, curated accent swatches,
 * palette style & shape segmented controls, tactile contrast slider, AMOLED, and custom fonts.
 *
 * Every control writes straight to the live settings flow while keeping all visual literals inside
 * `ui/theme/`.
 */
@Composable
fun ThemeStudioScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    val dynamic = DynamicColorState.resolve(settings.dynamicColor)
    val systemDark = isSystemInDarkTheme()
    val previewDark = when (settings.themeMode) {
        AppSettings.ThemeMode.LIGHT -> false
        AppSettings.ThemeMode.DARK -> true
        else -> systemDark
    }
    val scope = rememberCoroutineScope()
    val haptics = rememberNiroHaptics()
    val snackbar = remember { SnackbarHostState() }
    var seedText by remember(settings.customSeedArgb) {
        mutableStateOf(settings.customSeedArgb?.let { NiroPalettes.formatSeedHex(it) }.orEmpty())
    }
    var seedError by remember { mutableStateOf<String?>(null) }

    fun applySeed(argb: Long, message: String) {
        seedText = NiroPalettes.formatSeedHex(argb)
        seedError = null
        haptics(NiroHapticKind.CONFIRM)
        onUpdate { it.copy(customSeedArgb = argb) }
        scope.launch { snackbar.showSnackbar(message) }
    }

    val photoPicker = if (inspection) null else rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val seed = withContext(Dispatchers.IO) { photoSeed(context, uri) }
            if (seed == null) {
                snackbar.showSnackbar(context.getString(R.string.niro_theme_photo_empty))
            } else {
                applySeed(seed.toLong() and 0xFFFFFFFFL, context.getString(R.string.niro_theme_photo_applied))
            }
        }
    }

    var fontImporting by remember { mutableStateOf(false) }
    var fontError by remember { mutableStateOf<CustomFont.Error?>(null) }
    val fontPicker = if (inspection) null else rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || fontImporting) return@rememberLauncherForActivityResult
        fontImporting = true
        fontError = null
        scope.launch {
            val message = try {
                when (val result = withContext(Dispatchers.IO) { CustomFont.install(context, uri) }) {
                    is CustomFont.Import.Loaded -> {
                        onUpdate { it.copy(customFontPath = result.path, customFontName = result.label) }
                        val label = result.label ?: context.getString(R.string.niro_theme_font_imported)
                        context.getString(R.string.niro_theme_font_applied, label)
                    }
                    is CustomFont.Import.Rejected -> {
                        fontError = result.reason
                        null
                    }
                }
            } finally {
                fontImporting = false
            }
            if (message != null) snackbar.showSnackbar(message)
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_theme_title),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.theme_studio",
    ) {
        SettingsGroup(stringResource(R.string.niro_theme_live_preview_header)) {
            val activeShapeProfile = ShapeProfile.fromId(settings.shapeProfile)
            LiveMiniChatPreview(
                presetLabel = presetDisplayName(ThemePreset.fromId(settings.themePreset)),
                shapeProfile = activeShapeProfile,
                shapeLabel = shapeShortLabel(activeShapeProfile),
            )
        }

        SettingsGroup(stringResource(R.string.niro_theme_palette_header)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NiroSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                val activePreset = ThemePreset.fromId(settings.themePreset)
                ThemePreset.entries.forEach { preset ->
                    VisualPresetCard(
                        preset = preset,
                        title = presetShortName(preset),
                        dark = previewDark,
                        selected = activePreset == preset && settings.customSeedArgb == null,
                        onClick = {
                            haptics(NiroHapticKind.MODE_SWITCH)
                            seedText = ""
                            seedError = null
                            onUpdate { it.copy(themePreset = preset.id, customSeedArgb = null) }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        SettingsGroup(stringResource(R.string.niro_theme_custom_accent)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.niro_theme_curated_swatches),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
                ) {
                    FlagshipPaletteSwatches.entries.chunked(4).forEach { rowSwatches ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                        ) {
                            rowSwatches.forEach { swatch ->
                                val active = settings.customSeedArgb == swatch.argb
                                val swatchColor = Color(swatch.argb.toInt())
                                val swatchLabel = if (swatch.labelRes != 0) {
                                    stringResource(swatch.labelRes)
                                } else {
                                    swatch.labelKey
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(FlagshipSpacing.curatedSwatchTargetSize)
                                            .clip(NiroShapeTokens.pill)
                                            .niroFocusRing(NiroShapeTokens.pill)
                                            .clickable(role = Role.Button) {
                                                applySeed(swatch.argb, context.getString(R.string.niro_theme_seed_applied))
                                            }
                                            .semantics {
                                                contentDescription = swatchLabel
                                                selected = active
                                            }
                                            .testTag("theme.swatch.${swatch.id}"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(FlagshipSpacing.curatedSwatchGridSize)
                                                .niroPressScale()
                                                .clip(NiroShapeTokens.pill)
                                                .background(swatchColor, NiroShapeTokens.pill)
                                                .then(
                                                    if (active) {
                                                        Modifier.border(
                                                            FlagshipSpacing.curatedSwatchBorder,
                                                            MaterialTheme.colorScheme.onSurface,
                                                            NiroShapeTokens.pill,
                                                        )
                                                    } else {
                                                        Modifier.niroControlBorder(
                                                            shape = NiroShapeTokens.pill,
                                                            fill = swatchColor,
                                                            adjacentFill = MaterialTheme.colorScheme.surfaceContainerLow,
                                                        )
                                                    },
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (active) {
                                                Icon(
                                                    imageVector = Icons.Filled.Check,
                                                    contentDescription = null,
                                                    tint = NiroControlColors.onFill(swatchColor),
                                                    modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = swatchLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (active) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                            repeat(4 - rowSwatches.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            val customSeed = settings.customSeedArgb
            if (customSeed != null) {
                NiroDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val seedColor = Color(customSeed.toInt())
                    Box(
                        modifier = Modifier
                            .size(NiroThemeStudioMetrics.seedSwatch)
                            .clip(NiroShapeTokens.field)
                            .background(seedColor, NiroShapeTokens.field)
                            .niroControlBorder(
                                shape = NiroShapeTokens.field,
                                fill = seedColor,
                                adjacentFill = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                    )
                    Spacer(Modifier.width(NiroSpacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.niro_theme_seed_in_use),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = NiroPalettes.formatSeedHex(customSeed),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    NiroTextButton(
                        text = stringResource(R.string.niro_theme_reset_preset),
                        onClick = {
                            seedText = ""
                            seedError = null
                            onUpdate { it.copy(customSeedArgb = null) }
                        },
                    )
                }
            }
            NiroDivider()
            var showCustomHex by rememberSaveable { mutableStateOf(false) }
            val hexExpanded = showCustomHex || seedError != null
            NiroRow(
                title = stringResource(R.string.niro_theme_custom_hex_title),
                supporting = stringResource(R.string.niro_theme_custom_hex_desc),
                leadingIcon = Icons.Filled.Palette,
                tonalIconBadge = true,
                trailingChevron = if (hexExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                onClick = { showCustomHex = !hexExpanded },
                modifier = Modifier.testTag("theme.customHex.toggle"),
            )
            AnimatedVisibility(
                visible = hexExpanded,
                enter = expandVertically(NiroMotion.spatialFast()) + fadeIn(NiroMotion.effectsQuick()),
                exit = shrinkVertically(NiroMotion.spatialFast()) + fadeOut(NiroMotion.effectsQuick()),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    NiroTextField(
                        value = seedText,
                        onValueChange = { seedText = it; seedError = null },
                        label = stringResource(R.string.niro_theme_seed_label),
                        placeholder = NiroThemeStudioMetrics.seedExample,
                        supportingText = seedError ?: stringResource(R.string.niro_theme_seed_hint),
                        isError = seedError != null,
                        modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
                    ) {
                        NiroPrimaryButton(
                            text = stringResource(R.string.niro_theme_seed_apply),
                            onClick = {
                                val parsed = NiroPalettes.parseSeedHex(seedText)
                                if (parsed == null) {
                                    seedError = context.getString(R.string.niro_theme_seed_invalid)
                                } else {
                                    showCustomHex = false
                                    applySeed(parsed, context.getString(R.string.niro_theme_seed_applied))
                                }
                            },
                        )
                    }
                }
            }
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_theme_seed_photo),
                supporting = stringResource(R.string.niro_theme_seed_photo_desc),
                leadingIcon = Icons.Filled.Image,
                tonalIconBadge = true,
                enabled = photoPicker != null,
                onClick = { photoPicker?.launch("image/*") },
            )
        }

        SettingsGroup(stringResource(R.string.niro_theme_style_header)) {
            val activeStyle = PaletteStyle.fromId(settings.paletteStyle)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroSegmentedSelector(
                    options = PaletteStyle.entries,
                    selected = activeStyle,
                    label = { style ->
                        stringResource(
                            when (style) {
                                PaletteStyle.TONAL -> R.string.niro_theme_style_tonal
                                PaletteStyle.VIBRANT -> R.string.niro_theme_style_vibrant
                                PaletteStyle.MUTED -> R.string.niro_theme_style_muted
                            },
                        )
                    },
                    onSelect = { style -> onUpdate { it.copy(paletteStyle = style.id) } },
                    itemTestTag = { style -> "theme.style.${style.id}" },
                )
                Text(
                    text = stringResource(
                        when (activeStyle) {
                            PaletteStyle.TONAL -> R.string.niro_theme_style_tonal_desc
                            PaletteStyle.VIBRANT -> R.string.niro_theme_style_vibrant_desc
                            PaletteStyle.MUTED -> R.string.niro_theme_style_muted_desc
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsGroup(stringResource(R.string.niro_theme_contrast_header)) {
            val pct = (settings.contrast.coerceIn(0f, 1f) * 100f).roundToInt()
            Column(modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.md)) {
                NiroTactileSlider(
                    title = stringResource(R.string.niro_theme_text_contrast, pct),
                    supporting = stringResource(R.string.niro_theme_text_contrast_desc),
                    valueLabel = stringResource(R.string.niro_theme_contrast_badge, pct),
                    value = settings.contrast.coerceIn(0f, 1f),
                    onValueChange = { value ->
                        val snapped = (value * 20f).roundToInt() / 20f
                        onUpdate { it.copy(contrast = snapped.coerceIn(0f, 1f)) }
                    },
                    valueRange = 0f..1f,
                    steps = 19,
                    sliderTestTag = "theme.contrast.slider",
                )
                Spacer(Modifier.height(NiroSpacing.xs))
                val liveScheme = MaterialTheme.colorScheme
                val wcagPass = remember(liveScheme) { NiroPalettes.isSchemeWcagAa(liveScheme) }
                NiroBadge(
                    text = stringResource(
                        if (wcagPass) R.string.niro_theme_wcag_ok else R.string.niro_theme_wcag_warn,
                    ),
                    containerColor = if (wcagPass) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    },
                    contentColor = if (wcagPass) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                    announceChanges = true,
                )
            }
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_theme_amoled),
                supporting = stringResource(R.string.niro_theme_amoled_desc),
                toggleState = settings.amoled,
                trailing = { Switch(checked = settings.amoled, onCheckedChange = null) },
                onClick = { onUpdate { it.copy(amoled = !it.amoled) } },
            )
            NiroDivider()
            NiroRow(
                title = stringResource(R.string.niro_theme_dynamic_color),
                supporting = stringResource(
                    when {
                        !dynamic.supported -> R.string.niro_theme_dynamic_unavailable
                        dynamic.effective -> R.string.niro_theme_dynamic_active
                        else -> R.string.niro_theme_dynamic_inactive
                    },
                ),
                enabled = dynamic.supported,
                toggleState = dynamic.effective,
                trailing = { Switch(checked = dynamic.effective, onCheckedChange = null, enabled = dynamic.supported) },
                onClick = { onUpdate { it.copy(dynamicColor = !it.dynamicColor) } },
                announceChanges = true,
            )
        }

        SettingsGroup(stringResource(R.string.niro_theme_shape_header)) {
            val activeProfile = ShapeProfile.fromId(settings.shapeProfile)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(NiroSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
            ) {
                NiroSegmentedSelector(
                    options = ShapeProfile.entries,
                    selected = activeProfile,
                    label = { profile -> shapeShortLabel(profile) },
                    onSelect = { profile -> onUpdate { it.copy(shapeProfile = profile.id) } },
                    itemTestTag = { profile -> "theme.shape.${profile.id}" },
                )
                Text(
                    text = stringResource(
                        when (activeProfile) {
                            ShapeProfile.BALANCED -> R.string.niro_theme_shape_balanced_desc
                            ShapeProfile.SOFT -> R.string.niro_theme_shape_soft_desc
                            ShapeProfile.CRISP -> R.string.niro_theme_shape_crisp_desc
                        },
                        activeProfile.scale.toString(),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsGroup(stringResource(R.string.niro_theme_typeface_header)) {
            NiroRow(
                title = if (settings.customFontPath == null) {
                    stringResource(R.string.niro_theme_font_default)
                } else {
                    settings.customFontName ?: stringResource(R.string.niro_theme_font_imported)
                },
                supporting = stringResource(
                    if (settings.customFontPath == null) {
                        R.string.niro_theme_font_hint_none
                    } else {
                        R.string.niro_theme_font_hint_custom
                    },
                ),
                leadingIcon = Icons.Filled.TextFields,
                tonalIconBadge = true,
                badge = if (settings.customFontPath == null) null else stringResource(R.string.niro_theme_font_custom_badge),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                NiroTonalButton(
                    text = stringResource(R.string.niro_theme_font_import),
                    enabled = !fontImporting && fontPicker != null,
                    onClick = { fontPicker?.launch(arrayOf("*/*")) },
                )
                NiroTextButton(
                    text = stringResource(R.string.niro_theme_font_reset),
                    enabled = !fontImporting && settings.customFontPath != null,
                    onClick = {
                        fontError = null
                        onUpdate { it.copy(customFontPath = null, customFontName = null) }
                    },
                )
            }
            val error = fontError
            val fontStatus = when {
                fontImporting -> stringResource(R.string.niro_theme_font_importing)
                error != null -> fontErrorText(error)
                else -> null
            }
            if (fontStatus != null) {
                Text(
                    text = fontStatus,
                    modifier = Modifier.padding(horizontal = NiroSpacing.lg, vertical = NiroSpacing.sm).niroLiveRegion(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (fontImporting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun presetDisplayName(preset: ThemePreset): String = stringResource(
    when (preset) {
        ThemePreset.EVERGREEN -> R.string.niro_theme_preset_evergreen
        ThemePreset.WARM_PAPER -> R.string.niro_theme_preset_warm_paper
        ThemePreset.OBSIDIAN -> R.string.niro_theme_preset_obsidian
    },
)

@Composable
private fun presetShortName(preset: ThemePreset): String = stringResource(
    when (preset) {
        ThemePreset.EVERGREEN -> R.string.niro_theme_preset_evergreen_short
        ThemePreset.WARM_PAPER -> R.string.niro_theme_preset_warm_paper_short
        ThemePreset.OBSIDIAN -> R.string.niro_theme_preset_obsidian_short
    },
)

@Composable
private fun shapeShortLabel(profile: ShapeProfile): String = stringResource(
    when (profile) {
        ShapeProfile.BALANCED -> R.string.niro_theme_shape_balanced_short
        ShapeProfile.SOFT -> R.string.niro_theme_shape_soft_short
        ShapeProfile.CRISP -> R.string.niro_theme_shape_crisp_short
    },
)

/**
 * Interactive visual mini-chat preview reacting instantaneously to active color scheme, contrast,
 * corner radius profile, AMOLED background, and imported typography.
 */
@Composable
private fun LiveMiniChatPreview(
    presetLabel: String,
    shapeProfile: ShapeProfile = ShapeProfile.default,
    shapeLabel: String = shapeShortLabel(shapeProfile),
    modifier: Modifier = Modifier,
) {
    val bubbleRadius by animateDpAsState(
        targetValue = FlagshipSpacing.livePreviewUserBubbleBase * shapeProfile.scale,
        animationSpec = NiroMotion.spatialFast(),
        label = "previewBubbleCorner",
    )
    val cutRadius by animateDpAsState(
        targetValue = FlagshipSpacing.livePreviewUserBubbleCutBase * shapeProfile.scale,
        animationSpec = NiroMotion.spatialFast(),
        label = "previewCutCorner",
    )
    val composerRadius by animateDpAsState(
        targetValue = FlagshipSpacing.livePreviewComposerBase * shapeProfile.scale,
        animationSpec = NiroMotion.spatialFast(),
        label = "previewComposerCorner",
    )
    val userBubbleShape = RoundedCornerShape(
        topStart = bubbleRadius,
        topEnd = bubbleRadius,
        bottomStart = bubbleRadius,
        bottomEnd = cutRadius,
    )
    val miniComposerShape = RoundedCornerShape(composerRadius)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(NiroSpacing.lg)
            .testTag("theme.livePreview"),
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            NiroBadge(text = presetLabel)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                modifier = Modifier
                    .clip(NiroShapeTokens.pill)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lightbulb,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(FlagshipSpacing.miniPreviewIconSize),
                )
                Text(
                    text = stringResource(R.string.niro_theme_preview_thinking),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                modifier = Modifier
                    .widthIn(max = FlagshipSpacing.miniPreviewUserMaxWidth)
                    .clip(userBubbleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.niro_theme_preview_user_msg),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        Text(
            text = stringResource(R.string.niro_theme_preview_assistant_msg, presetLabel, shapeLabel),
            style = NiroTypography.message,
            color = MaterialTheme.colorScheme.onSurface,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(NiroShapeTokens.field)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, NiroShapeTokens.field)
                .niroHairline(NiroShapeTokens.field, alpha = FlagshipAlpha.borderSubtle)
                .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.niro_theme_preview_code_sample, presetLabel.lowercase()),
                style = NiroTypography.inlineCode,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val composerSurface = MaterialTheme.colorScheme.surfaceContainerHigh
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(miniComposerShape)
                .background(composerSurface)
                .niroControlBorder(
                    shape = miniComposerShape,
                    fill = composerSurface,
                    adjacentFill = MaterialTheme.colorScheme.background,
                )
                .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.niro_composer_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(FlagshipSpacing.miniPreviewButtonSize)
                    .clip(NiroShapeTokens.pill)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.ArrowUpward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(FlagshipSpacing.miniPreviewIconSize),
                )
            }
        }
    }
}

@Composable
private fun VisualPresetCard(
    preset: ThemePreset,
    title: String,
    dark: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewScheme = remember(preset, dark) { NiroPalettes.scheme(preset, dark = dark) }
    val cardShape = RoundedCornerShape(FlagshipSpacing.presetCardCorner)
    val cardColor = MaterialTheme.colorScheme.surfaceContainer
    val unselectedBorder = NiroControlColors.edge(
        scheme = MaterialTheme.colorScheme,
        fill = cardColor,
        adjacentFill = MaterialTheme.colorScheme.surfaceContainerLow,
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            unselectedBorder
        },
        animationSpec = NiroMotion.effectsQuick(),
        label = "presetCardBorder",
    )
    Column(
        modifier = modifier
            .defaultMinSize(minWidth = FlagshipSpacing.presetCardMinWidth, minHeight = NiroSpacing.minTouchTarget)
            .niroPressScale()
            .clip(cardShape)
            .niroFocusRing(cardShape)
            .border(
                width = if (selected) FlagshipSpacing.presetCardBorderWidth else FlagshipSpacing.hairlineBorder,
                color = borderColor,
                shape = cardShape,
            )
            .background(cardColor, cardShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(NiroSpacing.sm)
            .semantics { this.selected = selected }
            .testTag("theme.preset.${preset.id}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(FlagshipSpacing.presetCardSwatchHeight)
                .clip(NiroShapeTokens.field),
        ) {
            Row(modifier = Modifier.fillMaxWidth().height(FlagshipSpacing.presetCardSwatchHeight)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(FlagshipSpacing.presetCardSwatchHeight)
                        .background(previewScheme.background),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(FlagshipSpacing.presetCardSwatchHeight)
                        .background(previewScheme.primary),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(FlagshipSpacing.presetCardSwatchHeight)
                        .background(previewScheme.primaryContainer),
                )
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(FlagshipSpacing.presetBadgeOverlayPad)
                        .size(FlagshipSpacing.presetBadgeContainerSize)
                        .clip(NiroShapeTokens.pill)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = FlagshipAlpha.presetBadgeBgAlpha)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(FlagshipSpacing.presetCheckmarkSize),
                    )
                }
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Wave8Preview
@Composable
private fun ThemeStudioPreview() {
    Wave8PreviewTheme {
        ThemeStudioScreen(settings = AppSettings(), onUpdate = {}, onBack = {})
    }
}

@Composable
private fun fontErrorText(error: CustomFont.Error): String = when (error) {
    CustomFont.Error.UNREADABLE -> stringResource(R.string.niro_theme_font_cannot_read)
    CustomFont.Error.EMPTY -> stringResource(R.string.niro_theme_font_empty)
    CustomFont.Error.TOO_LARGE -> stringResource(R.string.niro_theme_font_too_large, CustomFont.MAX_MEGABYTES)
    CustomFont.Error.UNSUPPORTED -> stringResource(R.string.niro_theme_font_unsupported)
    CustomFont.Error.INVALID -> stringResource(R.string.niro_theme_font_invalid)
    CustomFont.Error.INSTALL_FAILED -> stringResource(R.string.niro_theme_font_install_failed)
}

/** Decodes a bounded copy of the picture and asks [SeedExtractor] for one accent. */
private fun photoSeed(context: Context, uri: Uri): Int? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 160 || bounds.outHeight / sample > 160) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = runCatching {
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }.getOrNull() ?: return null
    return try {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        SeedExtractor.fromPixels(pixels)
    } finally {
        bitmap.recycle()
    }
}
