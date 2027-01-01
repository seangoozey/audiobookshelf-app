package com.audiobookshelf.app.media

import com.audiobookshelf.app.data.DeviceInfo
import com.audiobookshelf.app.data.MediaTypeMetadata
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.player.PLAYMETHOD_LOCAL
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PlaybackSimulationTest {
  // The player and network are synthetic. Session ownership and acknowledgement
  // matching use the same code as MediaProgressSyncer.
  private class Drive {
    private val state = PlaybackSyncState()
    private val expected = mutableMapOf("A" to 27119.897, "B" to 12.0)
    val server = expected.toMutableMap()
    private val disk = expected.toMutableMap()
    private val queued = mutableMapOf<String, PlaybackSession>()
    private val replies = mutableListOf<PlaybackSession>()
    private var player: PlaybackSession? = null
    private var running = false
    private var clock = 1L
    private var online = true
    private var previous: PlaybackSession? = null

    fun select(item: String) {
      val next = PlaybackSession(
        "session-${++clock}", "user", item, null, "book", MediaTypeMetadata(item, false),
        DeviceInfo("test", "test", "test", 30, "test"), emptyList(), item, null, null,
        32000.0, PLAYMETHOD_LOCAL, clock, clock, 0L, mutableListOf(), disk.getValue(item),
        null, null, null, "config", null, null
      )
      val outgoing = state.session
      var saved = false
      state.beforePrepare(player, next, running) {
        assertTrue(state.owns(outgoing!!, player))
        saved = true
      }
      assertEquals(running, saved)
      assertNull(state.session)
      previous = outgoing
      player = next
      running = false
    }

    fun listen(seconds: Double) {
      val current = player ?: return
      val item = current.libraryItemId!!
      val owner = if (running) state.session!! else state.begin(current)
      assertEquals(item, owner.libraryItemId)
      assertEquals(expected.getValue(item), owner.currentTime, 0.0)
      assertTrue(state.owns(owner, current))
      previous?.let { assertFalse(state.owns(it, current)) }
      running = true
      expected[item] = expected.getValue(item) + seconds
      owner.syncData(MediaProgressSyncData(seconds.toLong(), current.duration, owner.currentTime + seconds))
      owner.updatedAt = ++clock
      disk[owner.libraryItemId!!] = owner.currentTime
      queued[item] = owner.clone()
      send()
    }

    fun pause() {
      previous = state.session
      running = false
    }

    fun restart() {
      pause()
      state.clear()
      player = null
      replies.clear()
    }

    fun network(connected: Boolean) {
      online = connected
      send()
    }

    private fun send() {
      if (!online) return
      queued.forEach { (item, snapshot) ->
        server[item] = snapshot.currentTime
        replies.add(snapshot.clone())
      }
    }

    fun acknowledge(index: Int) {
      if (replies.isEmpty()) return
      val sent = replies.removeAt(index % replies.size)
      val item = sent.libraryItemId!!
      val pending = queued[item] ?: return
      if (pending.matchesSavedProgress(sent)) queued.remove(item)
      if (pending.updatedAt > sent.updatedAt) assertTrue(item in queued)
    }

    fun verify() {
      assertEquals(expected, disk)
      network(true)
      while (replies.isNotEmpty()) acknowledge(replies.lastIndex)
      assertTrue(queued.isEmpty())
      assertEquals(expected, server)
    }
  }

  @Test fun offlineDriveSurvivesDelayedReplyAndServiceRestart() = with(Drive()) {
    select("A")
    listen(0.0)
    pause()
    select("B")
    listen(1.0)
    network(false)
    listen(1354.032)
    pause()
    acknowledge(0)
    acknowledge(0)
    restart()
    select("B")
    listen(0.0)
    verify()
    assertEquals(27119.897, server.getValue("A"), 0.0)
    assertEquals(1367.032, server.getValue("B"), 0.001)
  }

  @Test fun replayableDrives() {
    repeat(100) { seed ->
      val random = Random(seed)
      val drive = Drive()
      drive.select("A")
      repeat(300) { step ->
        try {
          with(drive) {
            when (random.nextInt(10)) {
              0 -> select("A")
              1 -> select("B")
              2 -> pause()
              3 -> restart()
              4 -> network(false)
              5 -> network(true)
              6 -> acknowledge(random.nextInt(100))
              else -> listen(random.nextInt(1, 31).toDouble())
            }
            if (step == 299) verify()
          }
        } catch (failure: Throwable) {
          throw AssertionError("seed=$seed step=$step", failure)
        }
      }
    }
  }
}
