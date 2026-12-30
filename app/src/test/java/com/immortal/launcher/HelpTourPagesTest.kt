/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The welcome tour only sends people to places that exist, by the names those places show. */
class HelpTourPagesTest {
    private val everySettingsPage = helpPages.flatMap { it.settingsPages }

    @Test fun everyNamedSettingsPageIsInTheListWithoutAdvanced() {
        assertTrue("the tour names Settings pages", everySettingsPage.isNotEmpty())
        everySettingsPage.forEach { id ->
            assertNotNull("$id is not a Settings page", SettingsTree.page(id))
            assertNotNull("$id is not in the Settings list", SettingsTree.page(id)?.group)
            assertFalse("$id needs Advanced settings", SettingsTree.needsAdvanced(id))
        }
    }

    @Test fun namedSettingsPagesAreWrittenAsTheirTitles() {
        helpPages.forEach { page ->
            page.settingsPages.forEach { id ->
                val title = SettingsTree.page(id)!!.title
                assertTrue("\"${page.title}\" does not say \"$title\"", title in page.body)
            }
        }
    }

    /** A hand-typed or old name after "open Settings and choose" is not a declared page, and fails here. */
    @Test fun everyDirectionIntoSettingsLeadsToADeclaredPage() {
        val direction = Regex("open Settings\\b[^.]*?\\bchoose ", RegexOption.IGNORE_CASE)
        val found = helpPages.flatMap { page ->
            direction.findAll(page.body).map { page to page.body.substring(it.range.last + 1) }.toList()
        }
        assertEquals("directions into Settings", 2, found.size)
        found.forEach { (page, rest) ->
            assertTrue("\"${page.title}\" sends people to \"${rest.take(30)}\"",
                page.settingsPages.any { rest.startsWith(SettingsTree.page(it)!!.title) })
        }
    }

    @Test fun theTourCanBeTakenAgainWhereItSays() {
        val again = helpPages.single { "take this tour again" in it.body }
        assertTrue(again.settingsPages.any { id ->
            SettingsPageSections.of(id).filterNot { it.advanced }.flatMap { it.items }
                .any { (it as? SettingsExternalItem)?.target == SettingsExternal.HELP_TOUR }
        })
    }

    @Test fun suggestedCardsAreOnTheFirstPageOfTheAddPicker() {
        val home = helpPages.single { "Customize" in it.body }
        listOf(HomeWidgetStore.KIND_WEATHER, HomeWidgetStore.KIND_TODO).forEach { kind ->
            assertTrue("$kind is behind More", kind in HomeWidgetPicker.everyday)
            assertTrue("$kind is not named", HomeWidgetPicker.label(kind) in home.body)
        }
    }

    @Test fun suggestedToolsShowWithoutAdvanced() {
        val home = helpPages.single { "Customize" in it.body }
        listOf("timers", "reminders").forEach { id ->
            val tool = ApprovedToolsCatalog.resolve(id, advanced = false)
            assertNotNull("$id is not in Tools", tool)
            assertTrue("$id is not named", tool!!.title in home.body)
        }
    }

    /** The tour stays as short as it was: eight pages, none longer than the longest old one. */
    @Test fun theTourStaysShort() {
        assertEquals(8, helpPages.size)
        assertEquals(helpPages.size, helpPages.map { it.title }.toSet().size)
        helpPages.forEach { assertTrue("${it.title}: ${it.body.length}", it.body.length <= MAX_BODY) }
    }

    private companion object {
        const val MAX_BODY = 367
    }
}
