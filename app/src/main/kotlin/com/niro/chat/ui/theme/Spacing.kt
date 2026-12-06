package com.niro.chat.ui.theme

import androidx.compose.ui.unit.dp

/** Spacing scale and layout constants. Values are constants: nothing here ever changes at runtime. */
object NiroSpacing {
    val none = 0.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /**
     * Route margins are scale steps, not new numbers: chat sits on [md], settings on [lg]. The names
     * stay because call sites read the role, but the value lives in one place.
     */
    val screenMarginChat = md
    val screenMarginSettings = lg

    val minTouchTarget = 48.dp
    val iconButtonSize = 44.dp
    val iconGlyph = 24.dp
    val toolbarHeight = 56.dp

    /** Transcript padding: content scrolls *under* the floating chrome. */
    val transcriptTopPad = 72.dp
    val transcriptBottomPad = 24.dp

    /**
     * One reading column. Transcript, floating toolbar and composer are all centred on this width, so
     * a tablet or a landscape window gets one readable grid instead of three stretched ones.
     * 720dp keeps a 15sp answer inside the comfortable 45-75 character band.
     */
    val contentMaxWidth = 720.dp

    /** Cap for the model name inside the composer chip: a long id must not push Send off at 320dp. */
    val composerModelLabelMaxWidth = 132.dp

    /** Gap between messages of the same author vs. a new author run (grouping signal). */
    val messageGapSameAuthor = 8.dp
    val messageGapNewAuthor = 16.dp

    val messagePaddingH = 14.dp
    val messagePaddingV = 12.dp

    // --- message-block internals (design/CHAT_UI_REDESIGN.md §4) -------------------------------
    /** Share of the transcript column a user bubble may occupy; balanced on narrow and wide screens. */
    const val userBubbleMaxWidthFraction = 0.8f

    /** Fallback used by the component in isolation (previews/tests); the list passes the resolved value. */
    val userBubbleMaxWidthFallback = 320.dp

    /** Hanging marker column of a list item, keeps wrapped list text aligned under the text, not the bullet. */
    val bulletGutter = 24.dp

    /** Air above a markdown heading; hierarchy by space, never by a second font. */
    val headingGap = 18.dp

    /** Inline per-message controls (overflow, code copy, version chevrons): 32dp visual, 48dp touch target. */
    val inlineActionSize = 32.dp

    /** Composer expand/collapse affordance. */
    val composerSideActionSize = 36.dp

    /** Cap for the model segment of an identity line, so a long model id cannot push the timestamp off. */
    val modelLabelMaxWidth = 160.dp

    /** Empty-state top offset: clears the floating toolbar and centres the headline optically. */
    val emptyStateTopPad = 140.dp

    // Shared component/layout roles; no screen-coordinate constants.
    val supportingGlyph = 20.dp
    val illustrationGlyph = 32.dp
    val hairline = 1.dp
    val composerCollapsedMaxHeight = 120.dp
    val composerExpandedMaxHeight = 280.dp
    /** Header + controls + a readable transcript slice before granting extra draft height. */
    val composerViewportReserve = 200.dp
    val emptyStateMinHeight = 240.dp
    val tableColumnMinWidth = 144.dp
}
