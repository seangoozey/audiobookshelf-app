package com.audiobookshelf.app.data

import org.junit.Assert.*
import org.junit.Test

class CompletionRuleTest {
  @Test fun longDownloadDoesNotFinishAtNinetyNinePercent() {
    val rule = CompletionRule()
    assertFalse(rule.finished(72000.0, 71280.0))
    assertFalse(rule.finished(72000.0, 71830.0))
    assertFalse(rule.finished(72000.0, 71990.0))
    assertTrue(rule.finished(72000.0, 71990.1))
  }

  @Test fun customSecondsUseStrictComparison() {
    val rule = CompletionRule(secondsRemaining = 30.0)
    assertFalse(rule.finished(300.0, 270.0))
    assertTrue(rule.finished(300.0, 270.01))
  }

  @Test fun shortThresholdPreservesLastFourSeconds() {
    assertFalse(CompletionRule(2.0).finished(100.0, 96.0))
    assertFalse(CompletionRule(0.0).finished(100.0, 100.0))
  }

  @Test fun percentTakesPrecedenceEvenInsideTimeWindow() {
    val rule = CompletionRule(30.0, 99.5)
    assertFalse(rule.finished(1000.0, 995.0))
    assertTrue(rule.finished(1000.0, 995.1))
    assertTrue(CompletionRule(1.0, 98.0).finished(1000.0, 981.0))
    assertFalse(CompletionRule(1.0, 100.0).finished(1000.0, 1001.0))
  }

  @Test fun zeroPercentUsesTimeRule() {
    assertTrue(CompletionRule(20.0, 0.0).finished(300.0, 281.0))
    assertFalse(CompletionRule(20.0, 0.0).finished(300.0, 280.0))
  }

  @Test fun missingDurationCannotFinish() {
    assertFalse(CompletionRule().finished(0.0, 0.0))
    assertFalse(CompletionRule().finished(Double.NaN, 1.0))
    assertFalse(CompletionRule().finished(600.0, Double.NaN))
  }

  @Test fun syncedPositionRestartsOnlyWhenServerMarksItFinished() {
    val local = LocalMediaProgress("local", "local", null, 3600.0, 0.0, 0.0, false,
      null, null, 1, 1, null, "config", "server", "user", "book", null)
    val remote = MediaProgress("progress", "book", null, 3600.0, 3596.0 / 3600.0, 3596.0,
      false, null, null, 2, 1, null)
    local.updateFromServerMediaProgress(remote)
    assertEquals(3596.0, local.startPosition(), 0.0)
    remote.isFinished = true
    remote.finishedAt = 3L
    local.updateFromServerMediaProgress(remote)
    assertEquals(0.0, local.startPosition(), 0.0)
    assertEquals(3L, local.finishedAt)
  }
}
