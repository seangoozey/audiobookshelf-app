package com.audiobookshelf.app.player

import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ServiceTestRule
import com.audiobookshelf.app.data.DeviceInfo
import com.audiobookshelf.app.data.MediaTypeMetadata
import com.audiobookshelf.app.data.PlaybackSession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AutoSessionTest {
  @get:Rule val rule = ServiceTestRule()

  private fun book(id: String, position: Double) = PlaybackSession(
    id, "user", "item-$id", null, "book", MediaTypeMetadata(id, false),
    DeviceInfo("test", "test", "test", 30, "test"), emptyList(), id, null, null,
    32000.0, PLAYMETHOD_LOCAL, 1L, 1L, 0L, mutableListOf(), position,
    null, null, null, "config", null, null
  )

  @Test fun pausedBookCannotOwnNextAutoSession() {
    check(Build.HARDWARE in listOf("ranchu", "goldfish"))
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val intent = Intent(instrumentation.targetContext, PlayerNotificationService::class.java)
    val service = (rule.bindService(intent) as PlayerNotificationService.LocalBinder).getService()
    var failure: Throwable? = null
    instrumentation.runOnMainSync {
      // Propagate assertions back to JUnit without crashing the main looper.
      failure = runCatching {
        assertNotNull(service.onGetRoot(ANDROID_AUTO_PKG_NAME, Process.myUid(), null))
        assertNull(service.currentPlaybackSession)
        assertFalse(service.currentPlayer.playWhenReady)
        val listener = PlayerListener(service)
        service.currentPlaybackSession = book("first", 27119.897)
        listener.onIsPlayingChanged(true)
        listener.onIsPlayingChanged(false)
        assertEquals("first", service.mediaProgressSyncer.currentSessionId)

        // Deliver the new player's callback while the paused owner is still retained.
        service.currentPlaybackSession = book("second", 12.0)
        PlayerListener.lastPauseTime = 0
        listener.onIsPlayingChanged(true)
        assertEquals("WRONG_BOOK_REGRESSION", "second", service.mediaProgressSyncer.currentSessionId)
      }.exceptionOrNull()
      service.mediaProgressSyncer.stop(false) {}
    }
    failure?.let { throw it }
  }
}
