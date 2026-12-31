package com.audiobookshelf.app.player

import com.audiobookshelf.app.data.ResumeMode

/** Identity and activity time only. Resolve the position separately from the newest progress. */
internal data class ResumeTarget(
  val libraryItemId: String?,
  val localLibraryItemId: String?,
  val episodeId: String?,
  val localEpisodeId: String?,
  val updatedAt: Long
)

internal object ResumePolicy {
  /**
   * Unsynced device playback can be newer than the server's latest session.
   * Select one item before checking completion so finishing it never reopens an older book.
   */
  fun latestPlayback(local: ResumeTarget?, server: ResumeTarget?, timeListening: Double): ResumeTarget? = when {
    server == null || local != null && local.updatedAt > server.updatedAt -> local
    server.libraryItemId.isNullOrBlank() || timeListening <= 0 -> null
    else -> server
  }

  // A deliberately opened download may have no progress yet. Hidden and finished items stay closed.
  fun isEligible(mode: String, finished: Boolean?, hidden: Boolean): Boolean =
    !hidden && (finished == false || finished == null && mode == ResumeMode.OPENED_HERE)
}
