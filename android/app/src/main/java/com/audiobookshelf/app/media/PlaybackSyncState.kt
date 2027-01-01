package com.audiobookshelf.app.media

import com.audiobookshelf.app.data.PlaybackSession

/** A paused session retains its latest position, but only its own player may use it. */
internal class PlaybackSyncState {
  var session: PlaybackSession? = null
    private set

  fun forPlayer(player: PlaybackSession): PlaybackSession =
    session?.takeIf { it.id == player.id } ?: player

  // A fresh copy also invalidates work queued before a pause/resume of the same session.
  fun begin(player: PlaybackSession): PlaybackSession =
    forPlayer(player).clone().also { session = it }

  fun owns(owner: PlaybackSession, player: PlaybackSession?): Boolean =
    session === owner && player?.id == owner.id

  /** The outgoing player's position must be sampled before replacing its media source. */
  fun beforePrepare(player: PlaybackSession?, next: PlaybackSession, running: Boolean, save: () -> Unit) {
    val previous = session ?: return
    if (previous.id == next.id && previous.id == player?.id) return
    if (running && previous.id == player?.id) save()
    clear()
  }

  fun clear() {
    session = null
  }
}

/** An acknowledgement may arrive after a newer position has already been queued offline. */
internal fun PlaybackSession.matchesSavedProgress(sent: PlaybackSession): Boolean =
  id == sent.id && updatedAt == sent.updatedAt && currentTime == sent.currentTime && timeListening == sent.timeListening
