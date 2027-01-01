package com.audiobookshelf.app.media

import com.audiobookshelf.app.data.DeviceInfo
import com.audiobookshelf.app.data.MediaTypeMetadata
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.player.PLAYMETHOD_LOCAL
import org.junit.Assert.*
import org.junit.Test

class PlaybackSyncStateTest {
  private val state = PlaybackSyncState()
  private val first = book("session-A", "book-A", 27119.897)
  private val second = book("session-B", "book-B", 12.0)

  private fun book(id: String, item: String, position: Double) = PlaybackSession(
    id, "user", item, null, "book", MediaTypeMetadata(item, false),
    DeviceInfo("test", "test", "test", 34, "test"), emptyList(), item, null, null,
    32000.0, PLAYMETHOD_LOCAL, 1L, 1L, 0L, mutableListOf(), position,
    null, null, null, "config", null, null
  )

  @Test fun switchingAfterPauseNeverWritesSecondPositionToFirstBook() {
    val previous = state.begin(first)
    state.beforePrepare(first, second, running = false) { fail("Paused progress was already saved") }
    assertNull(state.session)
    val active = state.begin(second)
    active.syncData(MediaProgressSyncData(1347, second.duration, 1367.032))
    assertEquals("book-B", active.libraryItemId)
    assertEquals(1367.032, active.currentTime, 0.0)
    assertEquals(27119.897, previous.currentTime, 0.0)
    assertFalse(state.owns(previous, second))
  }

  @Test fun continuousSwitchFinalizesBeforeReplacingThePlayer() {
    val previous = state.begin(first)
    var saves = 0
    state.beforePrepare(first, second, running = true) {
      assertTrue(state.owns(previous, first))
      previous.syncData(MediaProgressSyncData(3, first.duration, 27122.897))
      saves++
    }
    assertEquals(1, saves)
    assertNull(state.session)
    assertEquals(12.0, state.begin(second).currentTime, 0.0)
    assertEquals(27122.897, previous.currentTime, 0.0)
  }

  @Test fun alreadyMismatchedTimerMustNotReadTheNewPosition() {
    val previous = state.begin(first)
    assertFalse(state.owns(previous, second))
    state.beforePrepare(second, second, running = true) { fail("Unsafe position read") }
    assertSame(second, state.forPlayer(second))
  }

  @Test fun sameSessionResumesAtLatestPositionAndRejectsLatePauseCallback() {
    val beforePause = state.begin(first)
    beforePause.currentTime = 27130.0
    state.beforePrepare(first, first, running = false) { fail("Same session") }
    val resumed = state.begin(first)
    assertEquals(27130.0, resumed.currentTime, 0.0)
    assertFalse(state.owns(beforePause, first))
    assertTrue(state.owns(resumed, first))
  }

  @Test fun sameBookNewSessionUsesNewSelection() {
    state.begin(first)
    val replacement = book("another-session", "book-A", 60.0)
    assertEquals(60.0, state.begin(replacement).currentTime, 0.0)
  }

  @Test fun delayedAcknowledgementCannotRemoveNewerOfflineProgress() {
    val sent = first.clone()
    assertTrue(first.matchesSavedProgress(sent))
    assertFalse(second.matchesSavedProgress(sent))
    first.syncData(MediaProgressSyncData(15, first.duration, 27134.897))
    assertFalse(first.matchesSavedProgress(sent))
    assertEquals(27119.897, sent.currentTime, 0.0)
  }

  @Test fun delayedTimerCannotResumeAfterCloseOrRapidSwitchBack() {
    val old = state.begin(first)
    state.clear()
    assertFalse(state.owns(old, null))
    state.begin(second)
    state.begin(first)
    assertFalse(state.owns(old, first))
  }
}
