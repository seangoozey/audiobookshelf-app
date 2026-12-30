package com.audiobookshelf.app.player

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import com.audiobookshelf.app.data.*
import com.audiobookshelf.app.device.DeviceManager
import org.json.JSONObject

/** Shared by the foreground UI and Android Auto. All player decisions run on the main thread. */
class ResumePlayer(private val service: PlayerNotificationService) {
  private val main = Handler(Looper.getMainLooper())
  private val prefs = service.getSharedPreferences("resumeHistory", Context.MODE_PRIVATE)
  private val settings get() = DeviceManager.deviceData.deviceSettings
  private val account get() = DeviceManager.serverConnectionConfig ?: DeviceManager.deviceData.getLastServerConnectionConfig()
  private val scope get() = account?.let { "${it.id}:${it.userId}" } ?: "local"
  private val mode get() = settings?.resumeTarget ?: "anywhere"

  companion object {
    private var dismissed = false
  }

  private fun remember(key: String, target: Target) {
    val data = JSONObject().put("item", target.item).put("local", target.local)
      .put("episode", target.episode).put("localEpisode", target.localEpisode).put("time", target.time)
    prefs.edit().putString("$scope:$key", data.toString()).apply()
  }

  private fun read(key: String): Target? {
    val raw = prefs.getString("$scope:$key", null) ?: return null
    val data = JSONObject(raw)
    fun value(name: String) = data.optString(name).takeIf { it.isNotBlank() }
    return Target(value("item"), value("local"), value("episode"), value("localEpisode"), data.optLong("time"))
  }

  private fun record(session: PlaybackSession, key: String) {
    if (session.serverConnectionConfigId != null && session.serverConnectionConfigId != account?.id) return
    remember(key, Target(session.libraryItemId, session.localLibraryItem?.id, session.episodeId,
      session.localEpisodeId, System.currentTimeMillis()))
  }

  fun opened(session: PlaybackSession) {
    dismissed = false
    record(session, "opened")
  }

  fun played(session: PlaybackSession) {
    record(session, "played")
    record(session, "anywhere")
  }

  private class Request(val accountKey: String, val targetMode: String, val auto: Boolean) {
    var play = false
  }
  @Volatile private var pending: Request? = null
  private var autoConnected = false

  fun cancel() { pending = null }
  fun dismiss() {
    dismissed = true
    cancel()
  }
  fun pause() { pending?.play = false }
  fun prepare() {
    if (autoConnected) request(auto = true)
  }
  fun requestPlay() {
    prepare()
    pending?.play = true
  }

  private fun enabled(auto: Boolean) = if (auto) settings?.restoreAndroidAuto == true else settings?.reopenLastPlayedItem == true
  private fun valid(r: Request) = pending === r && !dismissed && r.accountKey == scope &&
    r.targetMode == mode && enabled(r.auto) && service.currentPlaybackSession == null && service.getMediaPlayer() != PLAYER_CAST

  fun request(auto: Boolean) {
    if (auto) autoConnected = true
    if (dismissed || !enabled(auto) || service.currentPlaybackSession != null || service.getMediaPlayer() == PLAYER_CAST) return
    if (pending?.let { valid(it) } == true) return
    val r = Request(scope, mode, auto)
    pending = r
    main.postDelayed({ if (pending === r) cancel() }, 12000)
    val config = account?.takeIf { DeviceManager.checkConnectivity(service) }
    if (mode != "anywhere" || config == null) {
      resolve(r, read(mode), config)
      return
    }

    service.apiHandler.getLatestListeningSession(config) { response ->
      main.post {
        if (!valid(r)) return@post
        val sessions = response.optJSONArray("sessions")
        if (sessions == null) {
          resolve(r, read("anywhere"), null)
          return@post
        }
        val row = sessions.optJSONObject(0)
        val local = read("played")
        val server = row?.let {
          Target(if (it.isNull("libraryItemId")) null else it.optString("libraryItemId"), null,
            if (it.isNull("episodeId")) null else it.optString("episodeId"), null, it.optLong("updatedAt"))
        }
        val latest = ResumePolicy.anywhere(local, server, row?.optDouble("timeListening", 0.0) ?: 0.0)
        if (latest != null) remember("anywhere", latest) else prefs.edit().remove("$scope:anywhere").apply()
        resolve(r, latest, config)
      }
    }
  }

  private fun resolve(r: Request, target: Target?, config: ServerConnectionConfig?) {
    if (target == null) return cancel()
    if (config == null || target.item == null) {
      load(r, target, null, null)
      return
    }
    service.apiHandler.getMediaProgress(target.item, target.episode, config) { progress ->
      main.post {
        if (valid(r)) load(r, target, config, progress)
      }
    }
  }

  private fun load(r: Request, t: Target, config: ServerConnectionConfig?, progress: MediaProgress?) {
    if (!valid(r)) return
    val db = DeviceManager.dbManager
    val item = (t.local?.let { db.getLocalLibraryItem(it) }
      ?: t.item?.let { id -> db.getLocalLibraryItems().find { it.libraryItemId == id && it.serverConnectionConfigId == account?.id } })
    if (item != null) {
      if (item.serverConnectionConfigId != null && item.serverConnectionConfigId != account?.id ||
          item.serverUserId != null && item.serverUserId != account?.userId) return cancel()
      val episode = (item.media as? Podcast)?.episodes?.find { it.id == t.localEpisode || t.episode != null && it.serverEpisodeId == t.episode }
      if ((t.episode != null || t.localEpisode != null || item.media is Podcast) && episode == null) return cancel()
      if (!item.hasTracks(service, episode)) return cancel()
      val local = db.getLocalMediaProgress(if (episode == null) item.id else "${item.id}-${episode.id}")
      val latest = if (progress != null && progress.lastUpdate >= (local?.lastUpdate ?: 0L)) progress else local
      if (!ResumePolicy.eligible(mode, latest?.isFinished, progress?.hideFromContinueListening == true)) return cancel()
      val session = item.getPlaybackSession(episode, service.getDeviceInfo())
      session.currentTime = latest?.currentTime ?: 0.0
      finish(r, session)
      return
    }

    if (t.item == null || config == null || progress == null || !ResumePolicy.eligible(mode, progress.isFinished, progress.hideFromContinueListening)) return cancel()
    val network = service.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    if (network.isActiveNetworkMetered && settings?.streamingUsingCellular != StreamingUsingCellularSetting.ALWAYS) return cancel()
    if (DeviceManager.serverConnectionConfig == null) DeviceManager.serverConnectionConfig = config
    service.apiHandler.playLibraryItem(t.item, t.episode, service.getPlayItemRequestPayload(false)) { session ->
      main.post {
        if (!valid(r)) {
          if (session != null) service.apiHandler.closePlaybackSession(session.id, config) {}
        } else if (session == null) cancel() else finish(r, session)
      }
    }
  }

  private fun finish(r: Request, session: PlaybackSession) {
    if (!valid(r)) return
    cancel()
    service.mediaProgressSyncer.reset()
    service.preparePlayer(session, r.play, service.mediaManager.getSavedPlaybackRate(), restoring = true)
  }
}
