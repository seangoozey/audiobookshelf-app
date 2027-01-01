package com.audiobookshelf.app.media

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.audiobookshelf.app.data.CompletionCache
import com.audiobookshelf.app.data.LocalMediaProgress
import com.audiobookshelf.app.data.MediaProgress
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.device.DeviceManager
import com.audiobookshelf.app.player.PlayerNotificationService
import com.audiobookshelf.app.plugins.AbsLogger
import com.audiobookshelf.app.server.ApiHandler
import java.util.*
import kotlin.concurrent.schedule

data class MediaProgressSyncData(
        var timeListened: Long, // seconds
        var duration: Double, // seconds
        var currentTime: Double // seconds
)

data class SyncResult(
        var serverSyncAttempted: Boolean,
        var serverSyncSuccess: Boolean?,
        var serverSyncMessage: String?
)

class MediaProgressSyncer(
        val playerNotificationService: PlayerNotificationService,
        private val apiHandler: ApiHandler
) {
  private val completionCache by lazy { CompletionCache(playerNotificationService) }
  private val tag = "MediaProgressSync"
  private val METERED_CONNECTION_SYNC_INTERVAL = 60000

  private val main = Handler(Looper.getMainLooper())
  private val state = PlaybackSyncState()
  private var timer: Timer? = null
  val listeningTimerRunning get() = timer != null
  private var lastSyncTime = 0L
  private var failedSyncs = 0

  val currentPlaybackSession get() = state.session
  var currentLocalMediaProgress: LocalMediaProgress? = null
  val currentIsLocal get() = currentPlaybackSession?.isLocal == true
  val currentSessionId get() = currentPlaybackSession?.id ?: ""

  private fun cancelTimer() {
    timer?.cancel()
    timer = null
  }

  fun beforePrepare(next: PlaybackSession) {
    val previous = currentPlaybackSession ?: return
    state.beforePrepare(playerNotificationService.currentPlaybackSession, next, listeningTimerRunning) {
      // Save locally before the swap. Never wait for a network round trip to load the next book.
      val position = playerNotificationService.getCurrentTimeSeconds()
      if (position > 0) sync(true, position, finalSave = true) { result ->
        MediaEventManager.stopEvent(previous, result)
      }
    }
    if (state.session == null) reset()
  }

  fun play(playbackSession: PlaybackSession) {
    if (playerNotificationService.currentPlaybackSession?.id != playbackSession.id) return
    if (listeningTimerRunning && playbackSession.id == currentSessionId) return
    cancelTimer()
    if (playbackSession.id != currentSessionId) {
      currentLocalMediaProgress = null
      failedSyncs = 0
    }
    val owner = state.begin(playbackSession)
    MediaEventManager.playEvent(owner)
    lastSyncTime = System.currentTimeMillis()
    val activeTimer = Timer("ListeningTimer", false)
    timer = activeTimer
    activeTimer.schedule(15000L, 15000L) {
      main.post {
        // Canceling a timer cannot retract a tick already posted to the main thread.
        if (timer !== activeTimer || !state.owns(owner, playerNotificationService.currentPlaybackSession)) return@post
        if (!playerNotificationService.currentPlayer.isPlaying) return@post
        playerNotificationService.sleepTimerManager.checkAutoSleepTimer()
        val shouldSyncServer = PlayerNotificationService.isUnmeteredNetwork ||
          System.currentTimeMillis() - lastSyncTime >= METERED_CONNECTION_SYNC_INTERVAL
        val position = playerNotificationService.getCurrentTimeSeconds()
        if (position > 0) sync(shouldSyncServer, position) { result ->
          MediaEventManager.saveEvent(owner, result)
        }
      }
    }
  }

  fun stop(shouldSync: Boolean? = true, cb: () -> Unit) {
    val owner = currentPlaybackSession
    if (!listeningTimerRunning || owner == null) {
      reset()
      return cb()
    }
    cancelTimer()
    val position = if (shouldSync == true) playerNotificationService.getCurrentTimeSeconds() else 0.0
    fun complete(result: SyncResult?) {
      MediaEventManager.stopEvent(owner, result)
      if (currentPlaybackSession === owner) reset()
      cb()
    }
    if (position > 0) sync(true, position, finalSave = true, cb = ::complete) else complete(null)
  }

  fun pause(cb: () -> Unit) {
    if (!listeningTimerRunning) return
    val owner = currentPlaybackSession ?: return
    cancelTimer()
    val position = playerNotificationService.getCurrentTimeSeconds()
    fun complete(result: SyncResult?) {
      if (currentPlaybackSession === owner) {
        lastSyncTime = 0L
        failedSyncs = 0
      }
      MediaEventManager.pauseEvent(owner, result)
      cb()
    }
    if (position > 0) sync(true, position, finalSave = true, cb = ::complete) else complete(null)
  }

  fun finished(cb: () -> Unit) {
    if (!listeningTimerRunning) return
    val owner = currentPlaybackSession ?: return
    cancelTimer()
    sync(true, owner.duration, finalSave = true) { result ->
      MediaEventManager.finishedEvent(owner, result)
      if (!state.owns(owner, playerNotificationService.currentPlaybackSession)) return@sync
      reset()
      cb()
    }
  }

  fun seek() {
    val owner = currentPlaybackSession ?: return
    if (!state.owns(owner, playerNotificationService.currentPlaybackSession)) return
    owner.currentTime = playerNotificationService.getCurrentTimeSeconds()
    MediaEventManager.seekEvent(owner, null)
  }

  // Preserve the server completion flag when applying a newer position to an open download.
  fun syncFromServerProgress(mediaProgress: MediaProgress) {
    currentPlaybackSession?.let {
      it.updatedAt = mediaProgress.lastUpdate
      it.currentTime = mediaProgress.currentTime

      MediaEventManager.syncEvent(
              mediaProgress,
              "Received from server get media progress request while playback session open"
      )
      saveLocalProgress(it, mediaProgress)
    }
  }

  private fun sync(shouldSyncServer: Boolean, currentTime: Double, finalSave: Boolean = false, cb: (SyncResult?) -> Unit) {
    val owner = currentPlaybackSession ?: return cb(null)
    if (!state.owns(owner, playerNotificationService.currentPlaybackSession) || lastSyncTime <= 0) return cb(null)

    val elapsed = System.currentTimeMillis() - lastSyncTime
    // Even a sub-second handoff can follow a seek to a different chapter.
    if (elapsed < 1000L && !finalSave) return cb(null)
    val syncData = MediaProgressSyncData(elapsed.coerceAtLeast(0L) / 1000L, owner.duration, currentTime)
    owner.syncData(syncData)
    if (!owner.progress.isFinite()) return cb(null)

    // Keep the request immutable while the timer continues advancing the live session.
    val sent = owner.clone()
    DeviceManager.dbManager.savePlaybackSession(sent)
    val details = "(title: \"${sent.displayTitle}\") (currentTime: $currentTime) (session id: ${sent.id})"
    if (sent.isLocal) {
      saveLocalProgress(sent)
      lastSyncTime = System.currentTimeMillis()
      AbsLogger.info(tag, "sync: Saved local progress $details")
    }

    val sameServer = sent.serverConnectionConfigId != null && sent.serverConnectionConfigId == DeviceManager.serverConnectionConfigId
    if (!shouldSyncServer || !DeviceManager.checkConnectivity(playerNotificationService) ||
        sent.isLocal && (sent.libraryItemId.isNullOrEmpty() || !sameServer)) {
      AbsLogger.info(tag, "sync: Not sending progress to server $details")
      return cb(SyncResult(false, null, null))
    }

    fun complete(success: Boolean, error: String?) {
      main.post {
        // A late response may acknowledge its own queued snapshot, but must not
        // reset another session's timer, retry count or sync indicator.
        if (success) DeviceManager.dbManager.acknowledgePlaybackSession(sent)
        if (state.owns(owner, playerNotificationService.currentPlaybackSession) && owner.matchesSavedProgress(sent)) {
          if (success) {
            failedSyncs = 0
            playerNotificationService.alertSyncSuccess()
            if (!sent.isLocal) lastSyncTime = System.currentTimeMillis()
          } else if (++failedSyncs == 2) {
            playerNotificationService.alertSyncFailing()
            failedSyncs = 0
          }
        }
        if (success) AbsLogger.info(tag, "sync: Successfully synced progress $details")
        else AbsLogger.error(tag, "sync: Progress sync failed $details")
        cb(SyncResult(true, success, error))
      }
    }
    if (sent.isLocal) {
      apiHandler.sendLocalProgressSync(sent, ::complete)
    } else {
      apiHandler.sendProgressSync(sent.id, syncData, ::complete)
    }
  }

  private fun saveLocalProgress(playbackSession: PlaybackSession, serverProgress: MediaProgress? = null) {
    val id = playbackSession.localMediaProgressId
    val local = currentLocalMediaProgress?.takeIf { it.id == id }
      ?: DeviceManager.dbManager.getLocalMediaProgress(id)
      ?: playbackSession.getNewLocalMediaProgress()
    if (serverProgress != null) {
      local.updateFromServerMediaProgress(serverProgress)
    } else {
      local.updateFromPlaybackSession(playbackSession, completionCache.ruleFor(playbackSession))
    }
    currentLocalMediaProgress = local
    local.let {
      if (it.progress.isNaN()) {
        Log.e(tag, "Invalid progress on local media progress")
      } else {
        DeviceManager.dbManager.saveLocalMediaProgress(it)
        playerNotificationService.clientEventEmitter?.onLocalMediaProgressUpdate(it)
        Log.d(
                tag,
                "Saved Local Progress Current Time: ID ${it.id} | ${it.currentTime} | Duration ${it.duration} | Progress ${it.progressPercent}%"
        )
      }
    }
  }

  fun reset() {
    cancelTimer()
    state.clear()
    currentLocalMediaProgress = null
    lastSyncTime = 0L
    Log.d(tag, "reset: Set last sync time 0 $lastSyncTime")
    failedSyncs = 0
  }
}
