package com.telegrambotstudio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small bounded on-device state store, isolated by bot username and Telegram chat ID. */
object UserStateStore {
    private const val PREFS = "bot_studio_user_state"
    private const val KEY = "chat_states"
    private const val MAX_CHATS = 200
    private const val MAX_VARIABLES = 50
    private const val MAX_VALUE_LENGTH = 1000

    @Synchronized
    fun load(context: Context, botUsername: String, chatId: String): Map<String, String> {
        if (botUsername.isBlank() || chatId.isBlank()) return emptyMap()
        return try {
            val root = JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "{}") ?: "{}")
            val item = root.optJSONObject(stateKey(botUsername, chatId)) ?: return emptyMap()
            val result = linkedMapOf<String, String>()
            item.keys().forEach { name ->
                val value = item.opt(name)
                if (validName(name) && value is String && value.length <= MAX_VALUE_LENGTH) result[name] = value
            }
            result
        } catch (_: Exception) { emptyMap() }
    }

    @Synchronized
    fun save(context: Context, botUsername: String, chatId: String, values: Map<String, String>) {
        if (botUsername.isBlank() || chatId.isBlank()) return
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val root = JSONObject(prefs.getString(KEY, "{}") ?: "{}")
            val item = JSONObject()
            values.entries.asSequence().filter { validName(it.key) && it.value.length <= MAX_VALUE_LENGTH }
                .take(MAX_VARIABLES).forEach { item.put(it.key, it.value) }
            root.put(stateKey(botUsername, chatId), item)
            while (root.length() > MAX_CHATS) {
                val oldest = root.keys().asSequence().firstOrNull() ?: break
                root.remove(oldest)
            }
            prefs.edit().putString(KEY, root.toString()).apply()
        } catch (_: Exception) { /* Keep message processing alive if local storage is unavailable. */ }
    }

    @Synchronized
    fun deleteBot(context: Context, botUsername: String) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val root = JSONObject(prefs.getString(KEY, "{}") ?: "{}")
            val prefix = botUsername.removePrefix("@").lowercase() + "|"
            root.keys().asSequence().filter { it.startsWith(prefix) }.toList().forEach { root.remove(it) }
            prefs.edit().putString(KEY, root.toString()).apply()
        } catch (_: Exception) {}
    }

    private fun stateKey(botUsername: String, chatId: String) =
        botUsername.removePrefix("@").lowercase() + "|" + chatId

    private fun validName(name: String) = name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))
}
