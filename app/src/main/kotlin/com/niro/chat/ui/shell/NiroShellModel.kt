package com.niro.chat.ui.shell

/**
 * The route strings the workspace shell switches between.
 *
 * These are the strings registered in the navigation graph. A pillar can only be rendered because a
 * screen exists at its route; [NiroShellModelTest] pins that pair so the shell cannot grow a
 * destination with nothing behind it.
 */
object NiroRoutes {
    const val CHAT = "chat"
    const val PROJECTS = "projects"
    const val FILES = "files"
    const val TASKS = "tasks"

    /** The hub the fifth pillar opens. MCP is one row inside it, not the pillar itself. */
    const val AGENT_BRAIN = "agent-brain"
    const val MCP = "settings/mcp"
    const val PROVIDER_DIAGNOSTICS = "settings/provider/{providerId}/diagnostics"
    const val PORTABILITY = "settings/portability"
    const val CANVAS_ROOT = "canvas"
    const val CANVAS = "canvas/{documentId}"
    const val COMPARE = "compare"

    /** Every route this milestone adds or uses, for the wiring test and the integration notes. */
    val registered: Set<String> = linkedSetOf(
        CHAT,
        PROJECTS,
        FILES,
        TASKS,
        AGENT_BRAIN,
        MCP,
        PORTABILITY,
        CANVAS_ROOT,
        CANVAS,
        COMPARE,
    )
}

/**
 * The five workspace pillars.
 *
 * The enum is the only place a pillar is named, so the drawer, the rail and the bottom sheet cannot
 * disagree about what exists. [route] must stay equal to a registered route.
 */
enum class NiroPillar(
    val route: String,
    val label: String,
    val supporting: String,
) {
    CHATS(NiroRoutes.CHAT, "Chats", "Conversations and answers"),
    PROJECTS(NiroRoutes.PROJECTS, "Projects", "Work grouped by project"),
    FILES(NiroRoutes.FILES, "Artifacts and Files", "Sandbox files and generated artifacts"),
    TASKS(NiroRoutes.TASKS, "Tasks", "The plan Niro is working through"),
    AGENT_BRAIN(NiroRoutes.AGENT_BRAIN, "Agent Brain", "Memory, skills, tools and tool servers"),
    ;

    /** The two drawer groups, by order in this enum. */
    val group: NiroPillarGroup
        get() = if (this == AGENT_BRAIN) NiroPillarGroup.AGENT else NiroPillarGroup.WORKSPACE
}

enum class NiroPillarGroup(val label: String) {
    WORKSPACE("Workspace"),
    AGENT("Agent"),
}

/**
 * Window classes with the width breakpoints from the workspace brief.
 *
 * [COMPACT] is a phone, [MEDIUM] a foldable or a split window, [EXPANDED] a tablet. The boundary is
 * inclusive at the bottom: exactly 600dp is medium, exactly 840dp is still medium.
 */
enum class NiroWindowClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
    ;

    val usesDrawer: Boolean get() = this == COMPACT
    val usesRail: Boolean get() = this != COMPACT
    val usesTwoPane: Boolean get() = this == EXPANDED
}

object NiroShellModel {

    const val MEDIUM_MIN_WIDTH_DP = 600f
    const val EXPANDED_MIN_WIDTH_DP = 840f

    /**
     * Width, not device class: a phone in a freeform window and a tablet in portrait must both get
     * the layout their actual space can hold.
     */
    fun windowClass(widthDp: Float): NiroWindowClass = when {
        widthDp < MEDIUM_MIN_WIDTH_DP -> NiroWindowClass.COMPACT
        widthDp <= EXPANDED_MIN_WIDTH_DP -> NiroWindowClass.MEDIUM
        else -> NiroWindowClass.EXPANDED
    }

    /** The install order of the pillars, shared by drawer, rail and sheet. */
    val installed: List<NiroPillar> = NiroPillar.entries.toList()

    fun inGroup(group: NiroPillarGroup): List<NiroPillar> = installed.filter { it.group == group }

    fun pillarForRoute(route: String): NiroPillar? = installed.firstOrNull { it.route == route }
}

/**
 * What the expanded two-pane layout can show on the right.
 *
 * The shell owns the switcher; the host owns the content. A kind is only offered when the host passes
 * [NiroLivePanelKind] support, so the switcher is never a row of dead buttons.
 */
enum class NiroLivePanelKind(val label: String) {
    ARTIFACT("Artifact"),
    CANVAS("Canvas"),
    FILES("Files"),
    SUBAGENT("Subagent"),
    COMPARE("Compare"),
}
