package com.audiobookshelf.app.data

/** Matches the strict comparisons in the server's MediaProgress model. */
data class CompletionRule(val secondsRemaining: Double = 10.0, val percentComplete: Double? = null) {
  fun finished(duration: Double, position: Double): Boolean {
    if (!duration.isFinite() || duration <= 0 || !position.isFinite() || position < 0) return false
    val percent = percentComplete
    if (percent != null && percent > 0 && percent <= 100) {
      return (position / duration).coerceAtMost(1.0) > percent / 100
    }
    val seconds = secondsRemaining.takeIf { it.isFinite() && it >= 0 } ?: 10.0
    return duration - position < seconds
  }
}
