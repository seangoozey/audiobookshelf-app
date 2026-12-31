package com.audiobookshelf.app.data

import android.content.Context
import org.json.JSONObject

/** Persist associations separately so existing downloads need no database migration. */
class CompletionCache(context: Context) {
  private val prefs = context.getSharedPreferences("libraryCompletion", Context.MODE_PRIVATE)

  fun associate(configId: String, itemId: String, libraryId: String) {
    if (configId.isBlank() || itemId.isBlank() || libraryId.isBlank()) return
    prefs.edit().putString("item:$configId:$itemId", libraryId).apply()
  }

  fun library(configId: String, itemId: String) = prefs.getString("item:$configId:$itemId", null)

  fun save(configId: String, libraryId: String, settings: JSONObject) {
    if (configId.isBlank() || libraryId.isBlank()) return
    val rule = JSONObject()
    for (field in listOf("markAsFinishedTimeRemaining", "markAsFinishedPercentComplete")) {
      settings.optDouble(field).takeIf { it.isFinite() }?.let { rule.put(field, it) }
    }
    prefs.edit().putString("rule:$configId:$libraryId", rule.toString()).apply()
  }

  fun hasRule(configId: String, libraryId: String) = prefs.contains("rule:$configId:$libraryId")

  fun ruleFor(session: PlaybackSession): CompletionRule {
    val config = session.serverConnectionConfigId ?: return CompletionRule()
    val item = session.libraryItemId ?: return CompletionRule()
    val library = library(config, item) ?: return CompletionRule()
    val raw = prefs.getString("rule:$config:$library", null) ?: return CompletionRule()
    val rule = JSONObject(raw)
    return CompletionRule(rule.optDouble("markAsFinishedTimeRemaining", 10.0),
      rule.optDouble("markAsFinishedPercentComplete").takeIf { it.isFinite() })
  }
}
