package com.niro.chat.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import com.niro.chat.R
import com.niro.chat.ui.theme.FlagshipAlpha
import com.niro.chat.ui.theme.FlagshipSpacing
import com.niro.chat.ui.theme.NiroMarkdownColors
import com.niro.chat.ui.theme.NiroMarkdownMetrics
import com.niro.chat.ui.theme.NiroMotion
import com.niro.chat.ui.theme.NiroShapeTokens
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.chat.ui.theme.niroFocusRing
import com.niro.chat.ui.theme.niroHairline
import com.niro.chat.ui.theme.niroLiveRegion
import kotlinx.coroutines.delay

/**
 * Markdown renderer for chat answers. Block structure comes from [parseMarkdownBlocks] and inline
 * emphasis from [inlineSpans] (both pure and unit-tested); this file only maps them to Compose.
 *
 * Typographic contract (design/CHAT_UI_REDESIGN.md §4.3): every block type keeps the answer's body
 * metrics so mixed content reads as one document, headings add weight and air, never size jumps that
 * reflow the column. Containers (code, table, math) are the only blocks allowed to change the tint.
 *
 * Prose is wrapped in [SelectionContainer] per run of non-code blocks, so an answer can be selected
 * and copied like a document. Code keeps its own container because it also scrolls horizontally.
 */
@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = NiroTypography.message,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onCopyCode: ((String) -> Unit)? = null,
    // The chat bubble supplies the primary-container foreground and body-large role.
    backgroundColor: Color = if (style == MaterialTheme.typography.bodyLarge &&
        color == MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.background
    },
) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    CompositionLocalProvider(LocalMarkdownBackground provides backgroundColor) {
        MarkdownBlocks(blocks, modifier, style, color, onCopyCode)
    }
}

// Inherit the surrounding fill for prose, lists and quotes. Tinted blocks supply their own fill.
private val LocalMarkdownBackground = compositionLocalOf { Color.Unspecified }

@Composable
private fun MarkdownBlocks(
    blocks: List<MdBlock>,
    modifier: Modifier,
    style: TextStyle,
    color: Color,
    onCopyCode: ((String) -> Unit)?,
) {
    Column(modifier = modifier) {
        var index = 0
        while (index < blocks.size) {
            val block = blocks[index]
            val gap = blockGap(block, first = index == 0)
            if (gap > NiroSpacing.none) Spacer(Modifier.height(gap))

            if (block is MdBlock.Code) {
                CodeBlock(code = block.code, language = block.language, onCopy = onCopyCode)
                index++
            } else {
                // One selection scope for a continuous run of prose: a quote, its list and the next
                // paragraph are one document, so selecting across them must work.
                var end = index
                while (end < blocks.size && blocks[end] !is MdBlock.Code) end++
                SelectionContainer {
                    Column {
                        for (position in index until end) {
                            val part = blocks[position]
                            if (position > index) {
                                val inner = blockGap(part, first = false)
                                if (inner > NiroSpacing.none) Spacer(Modifier.height(inner))
                            }
                            MarkdownBlock(part, style, color, onCopyCode)
                        }
                    }
                }
                index = end
            }
        }
    }
}

private fun blockGap(block: MdBlock, first: Boolean): Dp = when (block) {
    is MdBlock.Heading -> if (first) NiroSpacing.none else NiroSpacing.headingGap
    is MdBlock.Code, is MdBlock.Table, is MdBlock.Quote, is MdBlock.Math -> if (first) NiroSpacing.none else NiroSpacing.md
    MdBlock.Rule -> if (first) NiroSpacing.none else NiroSpacing.lg
    else -> if (first) NiroSpacing.none else NiroSpacing.sm
}

@Composable
private fun MarkdownBlock(
    block: MdBlock,
    style: TextStyle,
    color: Color,
    onCopyCode: ((String) -> Unit)?,
) {
    when (block) {
        is MdBlock.Paragraph -> Text(
            text = inlineAnnotatedText(block.text),
            style = style,
            color = color,
        )

        is MdBlock.Heading -> {
            // Headings are hierarchy by weight + tracking, not by a second font, and they are real
            // accessibility headings so TalkBack can jump between them.
            val headingStyle = when (block.level) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.W600)
            }
            Text(
                text = inlineAnnotatedText(block.text),
                style = headingStyle,
                color = color,
                modifier = Modifier.semantics { heading() },
            )
        }

        is MdBlock.Code -> CodeBlock(code = block.code, language = block.language, onCopy = onCopyCode)

        is MdBlock.BulletList -> Column {
            block.items.forEach { item ->
                BulletLine(marker = "•", text = item, style = style, color = color)
            }
        }

        is MdBlock.OrderedList -> Column {
            block.items.forEachIndexed { offset, item ->
                BulletLine(marker = "${block.start + offset}.", text = item, style = style, color = color)
            }
        }

        is MdBlock.TaskList -> Column {
            block.items.forEach { item -> TaskLine(item = item, style = style, color = color) }
        }

        is MdBlock.Quote -> QuoteBlock(text = block.text)

        is MdBlock.Table -> TableBlock(header = block.header, rows = block.rows, color = color)

        is MdBlock.Math -> MathBlock(tex = block.tex, style = style, color = color)

        MdBlock.Rule -> HorizontalDivider(
            modifier = Modifier.padding(vertical = NiroSpacing.sm),
            thickness = NiroSpacing.hairline,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = NiroMarkdownColors.ruleAlpha),
        )
    }
}

@Composable
private fun BulletLine(
    marker: String,
    text: String,
    style: TextStyle,
    color: Color,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = NiroMarkdownMetrics.listItemInset)) {
        Text(
            text = marker,
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(NiroSpacing.bulletGutter),
        )
        Text(
            text = inlineAnnotatedText(text),
            style = style,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * A task item is a *rendered state*, not a control: the checkbox reports what the author wrote and
 * cannot be toggled here, because toggling would have to rewrite the message that produced it.
 */
@Composable
private fun TaskLine(item: MdTaskItem, style: TextStyle, color: Color) {
    val state = stringResource(if (item.checked) R.string.niro_common_done else R.string.niro_common_not_done)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = NiroSpacing.minTouchTarget)
            .semantics(mergeDescendants = true) { stateDescription = state }
            .testTag("chat.task"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = item.checked,
            onCheckedChange = null,
            modifier = Modifier.size(NiroSpacing.supportingGlyph),
        )
        Spacer(Modifier.width(NiroSpacing.sm))
        Text(
            text = inlineAnnotatedText(item.text),
            style = style,
            color = if (item.checked) MaterialTheme.colorScheme.onSurfaceVariant else color,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Display math: TeX flattened to Unicode on its own tinted block so it reads as an exhibit. */
@Composable
private fun MathBlock(tex: String, style: TextStyle, color: Color) {
    val rendered = remember(tex) { texToUnicode(tex) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(NiroShapeTokens.field)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm)
            .testTag("chat.math"),
    ) {
        Text(
            text = rendered,
            style = style.copy(fontStyle = FontStyle.Italic),
            color = MaterialTheme.colorScheme.onSurface,
            softWrap = false,
        )
    }
}

/** Quote: continuous start rule over the full block height, verified by [IntrinsicSize.Min]. */
@Composable
private fun QuoteBlock(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(vertical = NiroSpacing.xs),
    ) {
        Box(
            modifier = Modifier
                .width(NiroMarkdownMetrics.quoteRuleWidth)
                .fillMaxHeight()
                .background(
                    MaterialTheme.colorScheme.primary.copy(alpha = FlagshipAlpha.borderControl),
                    NiroShapeTokens.pill,
                ),
        )
        Spacer(Modifier.width(NiroSpacing.md))
        Text(
            text = inlineAnnotatedText(text),
            style = NiroTypography.quote,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Table: header in label type, hairline rule, bounded column widths so every row aligns, and a
 * horizontal scroll for tables wider than the viewport.
 */
@Composable
private fun TableBlock(header: List<String>, rows: List<List<String>>, color: Color) {
    val columns = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    if (columns == 0) return
    val scroll = rememberScrollState()
    val headerFill = MaterialTheme.colorScheme.surfaceContainerHigh
    val evenRowFill = MaterialTheme.colorScheme.surfaceContainerLow
    val oddRowFill = MaterialTheme.colorScheme.surfaceContainer
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(NiroShapeTokens.field)
            .background(evenRowFill, NiroShapeTokens.field)
            .niroHairline(NiroShapeTokens.field, alpha = FlagshipAlpha.borderSubtle)
            .horizontalScroll(scroll),
    ) {
        Column(
            modifier = Modifier
                .width(IntrinsicSize.Max)
                .testTag("chat.table"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerFill)
                    .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.sm),
            ) {
                repeat(columns) { column ->
                    Text(
                        text = inlineAnnotatedText(header.getOrNull(column).orEmpty(), headerFill),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.W600),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .widthIn(min = FlagshipSpacing.tableMinColWidth, max = FlagshipSpacing.tableMaxColWidth)
                            .padding(horizontal = NiroSpacing.xs),
                    )
                }
            }
            HorizontalDivider(
                thickness = NiroSpacing.hairline,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = NiroMarkdownColors.ruleAlpha),
            )
            rows.forEachIndexed { rowIndex, row ->
                if (rowIndex > 0) {
                    HorizontalDivider(
                        thickness = NiroSpacing.hairline,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.dividerLine),
                    )
                }
                val rowFill = if (rowIndex % 2 == 1) oddRowFill else evenRowFill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(rowFill)
                        .padding(horizontal = NiroSpacing.sm, vertical = NiroSpacing.xs),
                ) {
                    repeat(columns) { column ->
                        Text(
                            text = inlineAnnotatedText(row.getOrNull(column).orEmpty(), rowFill),
                            style = NiroTypography.message,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .widthIn(min = FlagshipSpacing.tableMinColWidth, max = FlagshipSpacing.tableMaxColWidth)
                                .padding(horizontal = NiroSpacing.xs),
                        )
                    }
                }
            }
        }
    }
}

/** Inline emphasis: bold, italic, inline code, strikethrough, links, citation markers, math. */
@Composable
fun InlineText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(text = inlineAnnotatedText(text), style = style, color = color, modifier = modifier)
}

@Composable
private fun inlineAnnotatedText(
    text: String,
    backgroundColor: Color = LocalMarkdownBackground.current.takeUnless { it == Color.Unspecified }
        ?: MaterialTheme.colorScheme.background,
): AnnotatedString {
    val scheme = MaterialTheme.colorScheme
    val linkColor = remember(scheme.primary, backgroundColor) { NiroMarkdownColors.link(scheme, backgroundColor) }
    val codeBackground = scheme.surfaceContainerHighest
    val citationColor = remember(scheme.tertiary, backgroundColor) {
        NiroMarkdownColors.readableAccent(scheme.tertiary, backgroundColor)
    }
    val citationSize = MaterialTheme.typography.labelSmall.fontSize
    return remember(text, linkColor, codeBackground, citationColor, citationSize) {
        buildAnnotatedString {
            inlineSpans(text).forEach { span ->
                when (span.kind) {
                    InlineKind.PLAIN -> append(span.text)
                    InlineKind.BOLD -> withStyle(SpanStyle(fontWeight = FontWeight.W600)) { append(span.text) }
                    InlineKind.ITALIC -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(span.text)
                    }
                    InlineKind.STRIKE -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(span.text) }
                    InlineKind.CODE -> withStyle(
                        SpanStyle(
                            fontFamily = NiroTypography.inlineCode.fontFamily,
                            fontSize = NiroTypography.inlineCode.fontSize,
                            background = codeBackground,
                        ),
                    ) { append(span.text) }
                    InlineKind.LINK -> {
                        val href = span.href.orEmpty()
                        if (isSafeWebLink(href)) {
                            withLink(LinkAnnotation.Url(href, TextLinkStyles(
                                style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            ))) { append(span.text.ifBlank { href }) }
                        } else {
                            append(span.text.ifBlank { href })
                        }
                    }
                    InlineKind.CITATION -> withStyle(
                        SpanStyle(color = citationColor, fontSize = citationSize, fontWeight = FontWeight.W600),
                    ) { append("[${span.text}]") }
                    InlineKind.MATH -> withStyle(
                        SpanStyle(fontStyle = FontStyle.Italic, letterSpacing = NiroMarkdownMetrics.mathTracking),
                    ) { append(texToUnicode(span.text)) }
                }
            }
        }
    }
}

/** Fenced code block: two-tone studio header with line count, animated copy pill, highlighted monospace, horizontal scroll. */
@Composable
fun CodeBlock(
    code: String,
    language: String?,
    modifier: Modifier = Modifier,
    onCopy: ((String) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val haptic = rememberNiroHaptics()
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(NiroMotion.copyFeedbackMs)
            copied = false
        }
    }
    val container = MaterialTheme.colorScheme.surfaceContainerLow
    val headerContainer = MaterialTheme.colorScheme.surfaceContainerHigh
    val fallbackLabel = stringResource(R.string.niro_common_code)
    val label = remember(language, fallbackLabel) { language?.trim()?.takeIf { it.isNotEmpty() }?.uppercase() ?: fallbackLabel }
    val lineCount = remember(code) { code.lineSequence().count() }
    val highlighted = highlightedCode(code, language, container)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(NiroShapeTokens.field)
            .background(container, NiroShapeTokens.field)
            .niroHairline(NiroShapeTokens.field, alpha = FlagshipAlpha.borderSubtle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = FlagshipSpacing.codeHeaderMinHeight)
                .background(headerContainer)
                .padding(start = NiroSpacing.md, end = NiroSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.W600),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (lineCount > 1) {
                    Text(
                        text = "· ${stringResource(R.string.niro_code_lines_count, lineCount)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val copyDesc = stringResource(if (copied) R.string.niro_chat_copied_inline else R.string.niro_common_copy_code)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .defaultMinSize(minWidth = NiroSpacing.minTouchTarget, minHeight = NiroSpacing.minTouchTarget)
                    .niroPressScale()
                    .clip(NiroShapeTokens.pill)
                    .niroFocusRing(NiroShapeTokens.pill)
                    .clickable(role = Role.Button) {
                        clipboard.setText(AnnotatedString(code))
                        haptic(NiroHapticKind.CONFIRM)
                        copied = true
                        onCopy?.invoke(code)
                    }
                    .then(if (copied) Modifier.niroLiveRegion() else Modifier)
                    .padding(horizontal = FlagshipSpacing.codeCopyPillHorizontalPad, vertical = FlagshipSpacing.codeCopyPillVerticalPad)
                    .semantics { contentDescription = copyDesc },
            ) {
                AnimatedContent(
                    targetState = copied,
                    transitionSpec = {
                        (fadeIn(NiroMotion.effectsQuick()) + scaleIn(animationSpec = NiroMotion.spatialFast())) togetherWith
                            (fadeOut(NiroMotion.effectsQuick()) + scaleOut(animationSpec = NiroMotion.spatialFast()))
                    },
                    label = "codeCopyIcon",
                ) { isCopied ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NiroSpacing.xs),
                    ) {
                        Icon(
                            imageVector = if (isCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = if (isCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(FlagshipSpacing.actionRowGlyphSize),
                        )
                        if (isCopied) {
                            Text(
                                text = stringResource(R.string.niro_chat_copied_inline),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(
            thickness = NiroSpacing.hairline,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = FlagshipAlpha.codeDividerAlpha),
        )
        SelectionContainer {
            Text(
                text = highlighted,
                style = NiroTypography.code,
                color = MaterialTheme.colorScheme.onSurface,
                softWrap = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = NiroSpacing.md, vertical = NiroSpacing.sm),
            )
        }
    }
}

/** A fence with no language is still code; the label says so instead of showing a blank row. */
internal fun languageLabel(language: String?): String =
    language?.trim()?.takeIf { it.isNotEmpty() }?.uppercase() ?: "CODE"

/** Token colours on the code container. Saturation is low so the code, not the paint, is the signal. */
@Composable
private fun highlightedCode(code: String, language: String?, container: Color): AnnotatedString {
    val syntax = MaterialTheme.colorScheme
    val keyword = remember(syntax.primary, container) { NiroMarkdownColors.readableAccent(syntax.primary, container) }
    val string = remember(syntax.tertiary, container) { NiroMarkdownColors.readableAccent(syntax.tertiary, container) }
    val number = remember(syntax.secondary, container) { NiroMarkdownColors.readableAccent(syntax.secondary, container) }
    val comment = syntax.onSurfaceVariant
    val function = syntax.onSurface
    return remember(code, language, keyword, string, number, comment, function) {
        buildAnnotatedString {
            highlightCode(code, language).forEach { token ->
                val span = when (token.kind) {
                    CodeTokenKind.PLAIN -> null
                    CodeTokenKind.KEYWORD -> SpanStyle(color = keyword, fontWeight = FontWeight.W500)
                    CodeTokenKind.STRING -> SpanStyle(color = string)
                    CodeTokenKind.NUMBER -> SpanStyle(color = number)
                    CodeTokenKind.COMMENT -> SpanStyle(color = comment, fontStyle = FontStyle.Italic)
                    CodeTokenKind.FUNCTION -> SpanStyle(color = function, fontWeight = FontWeight.W600)
                }
                if (span == null) append(token.text) else withStyle(span) { append(token.text) }
            }
        }
    }
}
