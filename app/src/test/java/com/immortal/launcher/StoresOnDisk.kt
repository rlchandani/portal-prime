/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.Mockito

/** The chores, reminders and household list stores on real files, in a JVM test. */
internal object StoresOnDisk {
  private val stores: List<Any> = listOf(ChoreStore, ReminderStore, HouseholdListStore)

  /** Saves work inside [block], except to files that are [refused]: for those the disk is full. */
  fun <T> use(refused: (File) -> Boolean = { false }, block: () -> T): T =
      Mockito.mockStatic(Log::class.java).use {
        Mockito.mockConstruction(AtomicFile::class.java) { atomic, made ->
          val file = made.arguments()[0] as File
          val half = File(file.path + ".half")
          Mockito.`when`(atomic.baseFile).thenReturn(file)
          Mockito.`when`(atomic.readFully()).thenAnswer { file.readBytes() }
          Mockito.`when`(atomic.startWrite()).thenAnswer {
            if (refused(file)) throw IOException("disk full")
            FileOutputStream(half)
          }
          Mockito.doAnswer { call ->
            call.getArgument<FileOutputStream>(0).close()
            Files.move(half.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            null
          }.`when`(atomic).finishWrite(Mockito.any(FileOutputStream::class.java))
        }.use {
          try { block() } finally { saved() }
        }
      }

  /** Once every save asked for so far has been tried. */
  fun saved() = stores.forEach { (field(it, "writer").get(it) as ExecutorService).submit(Runnable { }).get() }

  /** As in a process just started: nothing read yet, nobody listening. */
  fun restart() {
    saved()
    stores.forEach { field(it, "loaded").setBoolean(it, false) }
    (ChoreStore.state as MutableStateFlow<ChoreState>).value = ChoreState()
    (ReminderStore.state as MutableStateFlow<ReminderState>).value = ReminderState()
    (HouseholdListStore.state as MutableStateFlow<HouseholdListState>).value = HouseholdListState()
    ChoreStore.setListener { _, _, _, _ -> }
    ReminderStore.setListener { _, _, _, _ -> }
    HouseholdListStore.setListener { _, _, _, _ -> }
  }

  private fun field(store: Any, name: String): java.lang.reflect.Field =
      store.javaClass.getDeclaredField(name).apply { isAccessible = true }
}
