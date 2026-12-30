/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/** One page of the welcome tour ([HelpActivity]). */
internal data class HelpPage(
    val title: String,
    val body: String,
    /** Ids of the Settings pages [body] sends people to; HelpTourPagesTest checks each one. */
    val settingsPages: List<String> = emptyList(),
    val linkLabel: String? = null,
    val linkUrl: String? = null,
)

/**
 * The names the tour uses, read from the screens that show them. A renamed page, tool or button
 * then renames itself here too; a removed one fails HelpTourPagesTest.
 */
private object HelpNames {
    fun settings(id: String): String = requireNotNull(SettingsTree.page(id)) { "No settings page $id" }.title

    fun tool(id: String): String = ApprovedToolsCatalog.all.first { it.id == id }.title

    fun app(id: String): String = ApprovedAppsBuiltins.tiles(emptySet()).first { it.first == id }.second

    fun photoSource(id: String): String = SettingsBlock.SOURCES.rows.first { it.id == id }.title
}

internal val helpPages: List<HelpPage> =
    listOf(
        HelpPage(
            title = "Welcome to ${Brand.NAME}",
            body =
                "Your Portal has a second life. Hearthpane is a free, community-made home " +
                    "screen, photo frame, and app store that keeps it useful now that it's no " +
                    "longer supported. Here's a quick tour — it only takes a minute.",
        ),
        HelpPage(
            title = "Finding your way around",
            body =
                "Use Home, Apps and Tools in the bottom dock. The gear at the top right opens " +
                    "Settings: pick a page from the list, or search for a setting by name. On a " +
                    "small Portal held upright, the list and the page take turns on the screen. " +
                    "The Portal's home button returns you to Hearthpane.",
        ),
        HelpPage(
            title = "Make Home yours",
            body =
                "Choose Customize at the top of Home (a pencil on a small Portal held upright), " +
                    "then tap an empty place with a +, or Add widget, to add a widget such as " +
                    "${HomeWidgetPicker.label(HomeWidgetStore.KIND_WEATHER)} or the " +
                    "${HomeWidgetPicker.label(HomeWidgetStore.KIND_TODO)}. Move, resize or remove " +
                    "widgets there too, then choose Done. ${HelpNames.tool("timers")} and " +
                    "${HelpNames.tool("reminders")} are in Tools.",
        ),
        HelpPage(
            title = "Making video calls",
            body =
                "Open Apps and choose ${HelpNames.app("calls")} to call the other Portals in your " +
                    "home, once each is paired with Portal Toolkit on your phone. To call someone " +
                    "elsewhere, tap ${CallsHeaderLayout.HANDOFF_LABEL} there: it opens the Portal's " +
                    "original home screen. The Portal's home button brings you back to Hearthpane.",
        ),
        HelpPage(
            title = "Your personal photo frame",
            body =
                "Open Settings and choose ${HelpNames.settings(SettingsPageIds.SOURCES)} to pick your " +
                    "pictures: ${HelpNames.photoSource("sources.folder")} for a folder on your Portal, " +
                    "${HelpNames.photoSource("sources.album")} for an online album, or " +
                    "${HelpNames.photoSource("sources.phone")} to send some over. " +
                    "${HelpNames.settings(SettingsPageIds.FRAME)} sets how they look. The picture button " +
                    "near the top left of Home starts the photo frame.",
            settingsPages = listOf(SettingsPageIds.SOURCES, SettingsPageIds.FRAME),
        ),
        HelpPage(
            title = "Adding more apps",
            body =
                "Open Apps and choose ${HelpNames.app("store")} to browse apps for your Portal, " +
                    "such as media players and calendars. Return to Apps to open them. Press and " +
                    "hold an app you installed to add it to favorites, move it to a folder or " +
                    "uninstall it.",
        ),
        HelpPage(
            title = "Checking your device",
            body =
                "If something stops working, open Settings and choose " +
                    "${HelpNames.settings(SettingsPageIds.ABOUT)}. Use Reconnect controls when offered, " +
                    "then Check again. If a system permission is missing, rerun Hearthpane setup from " +
                    "a connected computer. A restart alone doesn't always require setup again. You " +
                    "can also take this tour again from that page.",
            settingsPages = listOf(SettingsPageIds.ABOUT),
        ),
        HelpPage(
            title = "Built by fans, for fans",
            body =
                "Hearthpane is made by volunteers who didn't want these lovely devices to end up " +
                    "in a drawer. It can't do everything: some apps that depend on Google's " +
                    "services may not fully work, and we can't change the Portal's built-in " +
                    "software. Want to help, suggest an app, or just say hello? Find us on GitHub.",
            linkLabel = "Open our GitHub page",
            linkUrl = "https://github.com/starbrightlab/immortal",
        ),
    )
