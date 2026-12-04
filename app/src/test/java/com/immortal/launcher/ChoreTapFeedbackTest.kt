package com.immortal.launcher

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A chore tap that didn't save says so instead of silently doing nothing. */
class ChoreTapFeedbackTest {
  @Test fun savedTapNeedsNoMessage() {
    assertNull(ChoreTapFeedback.message(Result.success(ChoreResult.Ok(ChoreState()))))
  }

  @Test fun choreAlreadyDoneElsewhereSaysSo() {
    assertEquals("That one's already done", ChoreTapFeedback.message(Result.success(ChoreResult.Refused("already_done"))))
  }

  @Test fun otherRefusalsAndErrorsAskToTryAgain() {
    assertEquals(ChoreTapFeedback.TRY_AGAIN, ChoreTapFeedback.message(Result.success(ChoreResult.Refused("unknown_chore"))))
    assertEquals(ChoreTapFeedback.TRY_AGAIN,
        ChoreTapFeedback.message(Result.success(ChoreResult.Refused("companion_storage_unavailable"))))
    assertEquals(ChoreTapFeedback.TRY_AGAIN, ChoreTapFeedback.message(Result.failure(IOException("disk"))))
  }
}
