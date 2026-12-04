/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsPaneRetentionTest {
    @Test fun allSixLocalPanesStayInMostRecentlyUsedOrder() {
        var panes = emptyList<String>()
        listOf("alarm", "timers", "reminders", "countdowns", "converter").forEach {
            panes = ToolsPaneRetention.afterSelection(panes, it)
        }
        panes = ToolsPaneRetention.afterSelection(panes, "alarm")
        panes = ToolsPaneRetention.afterSelection(panes, "lamp")
        assertEquals(listOf("timers", "reminders", "countdowns", "converter", "alarm", "lamp"), panes)
    }

    @Test fun remindersSurvivesARailSwitchToAnotherLocalTool() {
        // Regression (2026-12-03): Reminders was composed ahead but dropped by the first rail switch.
        val panes = ToolsPaneRetention.afterSelection(listOf("reminders"), "alarm")
        assertEquals(listOf("reminders", "alarm"), panes)
    }

    @Test fun audioAndNetworkPanesNeverSurviveAnotherSelection() {
        val locals = listOf("alarm", "timers", "countdowns", "lamp")
        listOf("notes", "intercom", "stories", "iss", "aurora", "speed", "camera").forEach { transient ->
            val opened = ToolsPaneRetention.afterSelection(locals, transient)
            assertEquals(locals + transient, opened)
            val returned = ToolsPaneRetention.afterSelection(opened, "lamp")
            assertEquals(locals, returned)
            assertFalse(transient in returned)
        }
    }

    @Test fun repeatedSelectionDoesNotDuplicatePanesOrGrowTheCache() {
        var panes = listOf("alarm", "converter", "countdowns", "lamp")
        repeat(100) {
            listOf("alarm", "converter", "countdowns", "lamp").forEach { id ->
                panes = ToolsPaneRetention.afterSelection(panes, id)
            }
        }
        assertEquals(listOf("alarm", "converter", "countdowns", "lamp"), panes)
    }

    @Test fun localToolsAndRemindersKeepTheirWorkspaceUnderTheLibrary() {
        listOf("alarm", "timers", "countdowns", "converter", "lamp", "reminders").forEach {
            assertTrue(it, ToolsPaneRetention.keepsWorkspace(it))
        }
    }

    @Test fun audioCameraAndNetworkToolsLeaveTheirWorkspaceOnBack() {
        listOf("notes", "guests", "intercom", "stories", "iss", "aurora", "speed", "camera").forEach {
            assertFalse(it, ToolsPaneRetention.keepsWorkspace(it))
        }
    }

    @Test fun everyPrebuiltWorkspaceStaysComposedExistsAndFitsTheCache() {
        ToolsPaneRetention.PREBUILT_WORKSPACES.forEach {
            assertTrue(it, ToolsPaneRetention.keepsWorkspace(it))
            assertTrue(it, ApprovedToolsCatalog.resolve(it, advanced = false) != null)
        }
        var panes = emptyList<String>()
        ToolsPaneRetention.PREBUILT_WORKSPACES.forEach { panes = ToolsPaneRetention.afterSelection(panes, it) }
        assertEquals("all prebuilt panes stay retained", ToolsPaneRetention.PREBUILT_WORKSPACES, panes)
    }
}
