package com.audiobookshelf.app.data

internal const val DEFAULT_FINISH_SECONDS = 10.0

/**
 * Mirror the server's MediaProgress rules for downloaded audio. A positive percentage
 * takes precedence over time remaining. Equality at either threshold leaves the item
 * unfinished. Without library settings, use the server default of ten seconds.
 */
data class CompletionRule(val secondsRemaining: Double = DEFAULT_FINISH_SECONDS, val percentComplete: Double? = null) {
  fun finished(duration: Double, position: Double): Boolean {
    if (!duration.isFinite() || duration <= 0 || !position.isFinite() || position < 0) return false
    val percent = percentComplete
    if (percent != null && percent > 0 && percent <= 100) {
      return (position / duration).coerceAtMost(1.0) > percent / 100
    }
    val seconds = secondsRemaining.takeIf { it.isFinite() && it >= 0 } ?: DEFAULT_FINISH_SECONDS
    return duration - position < seconds
  }
}
