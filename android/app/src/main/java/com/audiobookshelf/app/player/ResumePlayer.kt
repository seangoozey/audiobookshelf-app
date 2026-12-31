package com.audiobookshelf.app.player

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import com.audiobookshelf.app.data.*
import com.audiobookshelf.app.device.DeviceManager
import org.json.JSONObject

/**
 * Coordinates paused restoration for the phone and Android Auto. Both entry points share
 * one pending request. Network callbacks return to the main thread before touching the player.
 */
class ResumePlayer(private val service: PlayerNotificationService) {
  private val main = Handler(Looper.getMainLooper())
  private val prefs = service.getSharedPreferences("resumeHistory", Context.MODE_PRIVATE)
  private val settings get() = DeviceManager.deviceData.deviceSettings
  private val account get() = DeviceManager.serverConnectionConfig ?: DeviceManager.deviceData.getLastServerConnectionConfig()
  // Keep history separate for each server login, including while offline.
  private val scope get() = account?.let { "${it.id}:${it.userId}" } ?: "local"
  private val mode get() = settings?.resumeTarget ?: ResumeMode.PLAYED_ANYWHERE

  private companion object {
    // Expire an unanswered lookup so a delayed response cannot start playback much later.
    const val RESTORE_TIMEOUT_MS = 12_000L

    // A manual close survives service recreation until another item opens or the process exits.
    private var dismissed = false
  }

  private fun remember(key: String, target: ResumeTarget) {
    val data = JSONObject().put("item", target.libraryItemId).put("local", target.localLibraryItemId)
      .put("episode", target.episodeId).put("localEpisode", target.localEpisodeId).put("time", target.updatedAt)
    prefs.edit().putString("$scope:$key", data.toString()).apply()
  }

  private fun read(key: String): ResumeTarget? {
    val raw = prefs.getString("$scope:$key", null) ?: return null
    val data = JSONObject(raw)
    fun value(name: String) = data.optString(name).takeIf { it.isNotBlank() }
    return ResumeTarget(value("item"), value("local"), value("episode"), value("localEpisode"), data.optLong("time"))
  }

  private fun record(session: PlaybackSession, key: String) {
    if (session.serverConnectionConfigId != null && session.serverConnectionConfigId != account?.id) return
    remember(key, ResumeTarget(session.libraryItemId, session.localLibraryItem?.id, session.episodeId,
      session.localEpisodeId, System.currentTimeMillis()))
  }

  // Automatic restoration must never count as a new selection.
  fun opened(session: PlaybackSession) {
    dismissed = false
    record(session, ResumeMode.OPENED_HERE)
  }

  // Actual playback updates both device history and the offline copy of account history.
  fun played(session: PlaybackSession) {
    record(session, ResumeMode.PLAYED_HERE)
    record(session, ResumeMode.PLAYED_ANYWHERE)
  }

  private class Request(val accountKey: String, val targetMode: String, val auto: Boolean) {
    var playWhenReady = false
  }

  @Volatile private var pending: Request? = null
  // Generic media callbacks do not identify the client. Remember Auto for this service lifetime.
  private var hasAutoClient = false

  fun cancel() { pending = null }

  fun dismiss() {
    dismissed = true
    cancel()
  }

  fun pause() { pending?.playWhenReady = false }

  fun prepare() {
    if (hasAutoClient) request(auto = true)
  }

  /** Upgrade a pending preparation to Play without opening a second server session. */
  fun requestPlay() {
    prepare()
    pending?.playWhenReady = true
  }

  private fun isEnabled(auto: Boolean) = if (auto) settings?.restoreAndroidAuto == true else settings?.reopenLastPlayedItem == true

  // Cancellation invalidates the request by identity. Recheck after every asynchronous step
  // because the user may have changed accounts, selected a book or started casting.
  private fun isRequestValid(request: Request) =
    pending === request && !dismissed && request.accountKey == scope &&
      request.targetMode == mode && isEnabled(request.auto) &&
      service.currentPlaybackSession == null && service.getMediaPlayer() != PLAYER_CAST

  /**
   * Phone focus and Auto connection can arrive together. Reuse a valid lookup so both
   * callers prepare the same item paused unless a Play command arrives before it finishes.
   */
  fun request(auto: Boolean) {
    if (auto) hasAutoClient = true
    if (dismissed || !isEnabled(auto) || service.currentPlaybackSession != null || service.getMediaPlayer() == PLAYER_CAST) return
    if (pending?.let { isRequestValid(it) } == true) return
    val request = Request(scope, mode, auto)
    pending = request
    main.postDelayed({ if (pending === request) cancel() }, RESTORE_TIMEOUT_MS)
    val config = account?.takeIf { DeviceManager.checkConnectivity(service) }
    if (mode != ResumeMode.PLAYED_ANYWHERE || config == null) {
      resolve(request, read(mode), config)
      return
    }

    service.apiHandler.getLatestListeningSession(config) { response ->
      main.post {
        if (!isRequestValid(request)) return@post
        val sessions = response.optJSONArray("sessions")
        // An unavailable history response can still be served from a cached download.
        if (sessions == null) {
          resolve(request, read(ResumeMode.PLAYED_ANYWHERE), null)
          return@post
        }
        val row = sessions.optJSONObject(0)
        val local = read(ResumeMode.PLAYED_HERE)
        val server = row?.let {
          ResumeTarget(if (it.isNull("libraryItemId")) null else it.optString("libraryItemId"), null,
            if (it.isNull("episodeId")) null else it.optString("episodeId"), null, it.optLong("updatedAt"))
        }
        val latest = ResumePolicy.latestPlayback(local, server, row?.optDouble("timeListening", 0.0) ?: 0.0)
        if (latest != null) remember(ResumeMode.PLAYED_ANYWHERE, latest) else prefs.edit().remove("$scope:${ResumeMode.PLAYED_ANYWHERE}").apply()
        resolve(request, latest, config)
      }
    }
  }

  private fun resolve(request: Request, target: ResumeTarget?, config: ServerConnectionConfig?) {
    if (target == null) return cancel()
    if (config == null || target.libraryItemId == null) {
      load(request, target, null, null)
      return
    }
    service.apiHandler.getMediaProgress(target.libraryItemId, target.episodeId, config) { progress ->
      main.post {
        if (isRequestValid(request)) load(request, target, config, progress)
      }
    }
  }

  private fun load(request: Request, target: ResumeTarget, config: ServerConnectionConfig?, progress: MediaProgress?) {
    if (!isRequestValid(request)) return
    val db = DeviceManager.dbManager
    val item = target.localLibraryItemId?.let { db.getLocalLibraryItem(it) }
      ?: target.libraryItemId?.let { id ->
        db.getLocalLibraryItems().find { it.libraryItemId == id && it.serverConnectionConfigId == account?.id }
      }
    if (item != null) {
      if (item.serverConnectionConfigId != null && item.serverConnectionConfigId != account?.id ||
          item.serverUserId != null && item.serverUserId != account?.userId) return cancel()
      val episode = (item.media as? Podcast)?.episodes?.find {
        it.id == target.localEpisodeId || target.episodeId != null && it.serverEpisodeId == target.episodeId
      }
      if ((target.episodeId != null || target.localEpisodeId != null || item.media is Podcast) && episode == null) return cancel()
      if (!item.hasTracks(service, episode)) return cancel()
      val local = db.getLocalMediaProgress(if (episode == null) item.id else "${item.id}-${episode.id}")
      // Prefer downloaded audio even when the newest position came from another device.
      val latest = if (progress != null && progress.lastUpdate >= (local?.lastUpdate ?: 0L)) progress else local
      if (!ResumePolicy.isEligible(mode, latest?.isFinished, progress?.hideFromContinueListening == true)) return cancel()
      val session = item.getPlaybackSession(episode, service.getDeviceInfo())
      session.currentTime = latest?.currentTime ?: 0.0
      finish(request, session)
      return
    }

    if (target.libraryItemId == null || config == null || progress == null) return cancel()
    if (!ResumePolicy.isEligible(mode, progress.isFinished, progress.hideFromContinueListening)) return cancel()
    val network = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    if (network.isActiveNetworkMetered && settings?.streamingUsingCellular != StreamingUsingCellularSetting.ALWAYS) return cancel()
    if (DeviceManager.serverConnectionConfig == null) DeviceManager.serverConnectionConfig = config
    service.apiHandler.playLibraryItem(target.libraryItemId, target.episodeId, service.getPlayItemRequestPayload(false)) { session ->
      main.post {
        if (!isRequestValid(request)) {
          // The server may have opened a session before cancellation reached this callback.
          if (session != null) service.apiHandler.closePlaybackSession(session.id, config) {}
        } else if (session == null) cancel() else finish(request, session)
      }
    }
  }

  private fun finish(request: Request, session: PlaybackSession) {
    if (!isRequestValid(request)) return
    cancel()
    service.mediaProgressSyncer.reset()
    service.preparePlayer(session, request.playWhenReady, service.mediaManager.getSavedPlaybackRate(), restoring = true)
  }
}
