package com.audiobookshelf.app.player

import com.audiobookshelf.app.data.ResumeMode
import org.junit.Assert.*
import org.junit.Test

class ResumePolicyTest {
  private val phone = ResumeTarget("A", "download", null, null, 100)
  private val other = ResumeTarget("B", null, null, null, 200)

  @Test fun newerPhonePlaybackWinsBeforeSync() {
    assertEquals(phone, ResumePolicy.latestPlayback(phone, other.copy(updatedAt = 50), 30.0))
  }

  @Test fun latestFinishedBookDoesNotFallBack() {
    val selected = ResumePolicy.latestPlayback(phone, other, 30.0)
    assertEquals(other, selected)
    assertFalse(ResumePolicy.isEligible(ResumeMode.PLAYED_ANYWHERE, selected == other, false))
  }

  @Test fun unavailableIdentityDoesNotSelectOlderBook() {
    assertNull(ResumePolicy.latestPlayback(phone, other.copy(libraryItemId = null), 10.0))
    assertNull(ResumePolicy.latestPlayback(null, null, 0.0))
  }

  @Test fun openingIsDistinctFromListening() {
    assertNull(ResumePolicy.latestPlayback(null, other, 0.0))
    assertTrue(ResumePolicy.isEligible(ResumeMode.OPENED_HERE, null, false))
    assertFalse(ResumePolicy.isEligible(ResumeMode.PLAYED_HERE, null, false))
  }

  @Test fun hiddenOrFinishedIsNeverRestored() {
    for (mode in listOf(ResumeMode.OPENED_HERE, ResumeMode.PLAYED_HERE, ResumeMode.PLAYED_ANYWHERE)) {
      assertFalse(ResumePolicy.isEligible(mode, false, true))
      assertFalse(ResumePolicy.isEligible(mode, true, false))
      assertTrue(ResumePolicy.isEligible(mode, false, false))
    }
  }
}
