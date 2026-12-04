package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A damaged routine document must not read as "No routines yet". */
class RoutinesHomeReadTest {
  private class Storage(val doc: String?) : RoutineStorage {
    override fun readDoc(): String? = doc
    override fun readRuns(): String? = null
    override fun writeDoc(json: String) = true
    override fun writeRuns(json: String) = true
  }
  private object Clock : RoutineClock {
    override fun nowLocalMs() = 1_800_000_000_000L
    override fun toUtcMs(localMs: Long) = localMs
  }

  @Test fun corruptDocumentIsUnreadableNotEmpty() {
    val read = RoutinesHomeRead.read(RoutineRepository(Storage("{not json"), Clock))
    assertNull(read.doc)
    assertEquals("Couldn't read routines" to "Nothing was deleted", RoutinesHomeRead.emptyCopy(read))
  }

  @Test fun missingDocumentIsEmpty() {
    val read = RoutinesHomeRead.read(RoutineRepository(Storage(null), Clock))
    assertTrue(read.doc!!.routines.isEmpty())
    assertEquals("No routines yet" to "Make one in Portal Toolkit on your phone", RoutinesHomeRead.emptyCopy(read))
  }

  @Test fun routinesPresentNeedNoEmptyCopy() {
    val read = RoutinesHomeRead(RoutineFixtures.doc(RoutineFixtures.morning()), emptyMap(), 0L)
    assertNull(RoutinesHomeRead.emptyCopy(read))
  }
}
