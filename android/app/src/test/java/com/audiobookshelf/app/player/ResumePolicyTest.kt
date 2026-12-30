package com.audiobookshelf.app.player

import org.junit.Assert.*
import org.junit.Test

class ResumePolicyTest {
  private val phone = Target("A", "download", null, null, 100)
  private val other = Target("B", null, null, null, 200)

  @Test fun newerPhonePlaybackWinsBeforeSync() {
    assertEquals(phone, ResumePolicy.anywhere(phone, other.copy(time = 50), 30.0))
  }

  @Test fun latestFinishedBookDoesNotFallBack() {
    val selected = ResumePolicy.anywhere(phone, other, 30.0)
    assertEquals(other, selected)
    assertFalse(ResumePolicy.eligible("anywhere", selected == other, false))
  }

  @Test fun unavailableIdentityDoesNotSelectOlderBook() {
    assertNull(ResumePolicy.anywhere(phone, other.copy(item = null), 10.0))
    assertNull(ResumePolicy.anywhere(null, null, 0.0))
  }

  @Test fun openingIsDistinctFromListening() {
    assertNull(ResumePolicy.anywhere(null, other, 0.0))
    assertTrue(ResumePolicy.eligible("opened", null, false))
    assertFalse(ResumePolicy.eligible("played", null, false))
  }

  @Test fun hiddenOrFinishedIsNeverRestored() {
    for (mode in listOf("opened", "played", "anywhere")) {
      assertFalse(ResumePolicy.eligible(mode, false, true))
      assertFalse(ResumePolicy.eligible(mode, true, false))
      assertTrue(ResumePolicy.eligible(mode, false, false))
    }
  }
}
