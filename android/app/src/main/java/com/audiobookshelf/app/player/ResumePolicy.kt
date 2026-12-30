package com.audiobookshelf.app.player

internal data class Target(
  val item: String?, val local: String?, val episode: String?, val localEpisode: String?, val time: Long
)

internal object ResumePolicy {
  // Select one identity before checking eligibility. Never search backward for an unfinished item.
  fun anywhere(local: Target?, server: Target?, listened: Double): Target? = when {
    server == null || local != null && local.time > server.time -> local
    server.item.isNullOrBlank() || listened <= 0 -> null
    else -> server
  }

  fun eligible(mode: String, finished: Boolean?, hidden: Boolean): Boolean =
    !hidden && (finished == false || finished == null && mode == "opened")
}
