package com.niro.chat.ui.settings

/**
 * Route strings for the screens this milestone adds. The navigation graph lives in MainActivity, so
 * the only thing shared is the string: one definition, no drift between the navigate call and the
 * composable registration.
 */
object NiroSettingsRoutes {
    const val THEME_STUDIO = "settings/theme"
    const val TOOLS_PERMISSIONS = "settings/tools"
    const val MEMORY = "settings/memory"
    const val SKILLS = "settings/skills"

    /** Scheduled automations: what runs, when, and the controls that change it. */
    const val SCHEDULED_TASKS = "settings/scheduled-tasks"

    /** Layer 2 consent: Termux and pinned SSH targets, off by default. */
    const val EXECUTION = "settings/execution"

    /** Opt-in LAN web surface. Off by default and unusable without a stored password. */
    const val LAN = "settings/lan"

    /** Usage and cost, built from stored rows and the received-usage history. */
    const val ANALYTICS = "settings/analytics"

    /** Scheduled backup into a SAF tree, with retention. */
    const val BACKUP = "settings/backup"

    /** Per-provider proxy and header overrides, with header values stored by reference. */
    const val NETWORK = "settings/network"

    /** Redacted diagnostics bundle export. */
    const val DIAGNOSTICS = "settings/diagnostics"

    /** Scoped app connectors, picked Drive grants, GitHub repos, and Intent draft handoffs. */
    const val CONNECTORS = "settings/connectors"
}
