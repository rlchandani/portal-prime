/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saved household files load off the main thread; what depends on them starts only afterwards, and always. */
class StartupLoadTest {
  private val ran = mutableListOf<String>()
  private val logged = mutableListOf<String>()
  private var held: (() -> Unit)? = null

  private fun waiting() = StartupLoad({ _, work -> held = work }, nowNs = { 0L }, log = { logged += it })

  @Test fun nothingRunsOnTheCallingThread() {
    waiting().run("Reminders", load = { ran += "load" }, after = { ran += "after" })
    assertEquals(emptyList<String>(), ran)
    checkNotNull(held).invoke()
    assertEquals(listOf("load", "after"), ran)
  }

  @Test fun aFailedLoadStillStartsWhatFollows() {
    waiting().run("Reminders", load = { throw IllegalStateException("private words") }, after = { ran += "after" })
    checkNotNull(held).invoke()
    assertEquals(listOf("after"), ran)
    assertTrue(logged.toString(), logged.any { "IllegalStateException" in it })
    assertTrue("no message text in the log", logged.none { "private words" in it })
  }

  @Test fun withoutAThreadItLoadsAtOnce() {
    StartupLoad({ _, _ -> throw OutOfMemoryError("no thread") }, nowNs = { 0L }, log = { logged += it })
        .run("Reminders", load = { ran += "load" }, after = { ran += "after" })
    assertEquals(listOf("load", "after"), ran)
  }

  @Test fun theRealOneRunsOnAnotherThread() {
    val done = java.util.concurrent.CountDownLatch(1)
    var loader: Thread? = null
    StartupLoad(log = { }).run("Chores", load = { loader = Thread.currentThread() }, after = { done.countDown() })
    assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
    assertTrue(loader != null && loader !== Thread.currentThread())
  }

  // ---- the three features (they need Android, so their order is read from the source) ----

  private fun install(feature: String): String =
      listOf("src/main/java", "app/src/main/java").map { File(it, "com/immortal/launcher/$feature.kt") }.first { it.exists() }
          .readText().substringAfter("fun install(").substringBefore("\n  }\n")

  private fun assertOrder(source: String, vararg parts: String) {
    val at = parts.map { source.indexOf(it) }
    assertTrue("missing in ${parts.toList()}: $at", at.none { it < 0 })
    assertEquals(at.sorted(), at)
  }

  @Test fun theListIsLoadedThenMigratedThenAnnounced() = assertOrder(install("HouseholdListFeature"),
      "setListener", "RemoteFeatureRoutes.register", "HouseholdBus.register", "StartupLoad().run(", "ensureLoaded(app)",
      "migrateTodosOnce(app)", "migrateLateTodosOnce(app)", "after =", "watchNetwork(app)", "HouseholdListSync.signal(app)",
      "startBeat(app)")

  @Test fun choresAreLoadedThenAnnounced() = assertOrder(install("ChoresFeature"),
      "setListener", "RemoteFeatureRoutes.register", "HouseholdBus.register", "StartupLoad().run(", "ensureLoaded(app)", "after =",
      "ChoreSync.signal(app)")

  @Test fun reminderAlertsStartFirstOnceTheRemindersAreLoaded() = assertOrder(install("RemindersFeature"),
      "setListener", "RemoteFeatureRoutes.register", "HouseholdBus.register", "StartupLoad().run(", "ensureLoaded(app)", "after =",
      "ReminderAlerts.start(app)", "ReminderSync.signal(app)")
}
