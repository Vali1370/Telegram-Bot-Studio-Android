package com.telegrambotstudio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal fun isTelegramPollingConflict(message: String): Boolean {
    val normalized = message.lowercase()
    return normalized.contains("conflict") &&
        (normalized.contains("webhook") ||
            normalized.contains("getupdates") ||
            normalized.contains("get updates"))
}

class TelegramPollingService : Service() {
    private data class BotWorker(val username: String, @Volatile var stopped: Boolean = false) {
        @Volatile var thread: Thread? = null
    }

    private val workers = ConcurrentHashMap<String, BotWorker>()
    private val lock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val username = intent?.getStringExtra(EXTRA_BOT_USERNAME)?.trim().orEmpty().removePrefix("@")
        when (intent?.action) {
            // START_STICKY may recreate the service with a null intent after process death.
            // Restore only bots that were active before the process was terminated.
            null -> {
                val savedBots = loadPersistedActiveWorkers()
                if (savedBots.isEmpty()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                startForeground(NOTIFICATION_ID, buildNotification())
                synchronized(lock) {
                    savedBots.forEach { startWorkerLocked(it) }
                    updateNotification()
                }
            }
            ACTION_STOP_ALL -> {
                synchronized(lock) {
                    workers.values.forEach { stopWorker(it) }
                    workers.clear()
                    persistActiveWorkers()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
                stopSelf(startId)
            }
            ACTION_STOP -> {
                synchronized(lock) {
                    val key = username.lowercase()
                    workers[key]?.let { stopWorker(it); workers.remove(key) }
                    persistActiveWorkers()
                    if (workers.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    } else {
                        updateNotification()
                    }
                }
            }
            ACTION_START -> {
                if (username.isBlank()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                synchronized(lock) {
                    startWorkerLocked(username)
                    updateNotification()
                }
            }
        }
        return START_STICKY
    }

    /** Must be called while holding [lock]. */
    private fun startWorkerLocked(username: String) {
        val normalized = username.trim().removePrefix("@")
        if (normalized.isBlank()) return
        val key = normalized.lowercase()
        if (workers.containsKey(key)) return
        if (workers.isEmpty()) startForeground(NOTIFICATION_ID, buildNotification())
        val botWorker = BotWorker(normalized)
        workers[key] = botWorker
        persistActiveWorkers()
        botWorker.thread = Thread({ poll(botWorker) }, "telegram-poll-$normalized").also { it.start() }
    }

    private fun loadPersistedActiveWorkers(): List<String> = try {
        val raw = getSharedPreferences(PREFS_ACTIVE_BOTS, MODE_PRIVATE)
            .getString(KEY_ACTIVE_BOTS, "[]") ?: "[]"
        val names = JSONArray(raw)
        (0 until names.length()).mapNotNull { index ->
            names.optString(index).trim().removePrefix("@").takeIf { it.isNotBlank() }
        }.distinctBy { it.lowercase() }
    } catch (_: Exception) {
        emptyList()
    }

    private fun stopWorker(worker: BotWorker) {
        worker.stopped = true
        worker.thread?.interrupt()
    }

    private fun poll(botWorker: BotWorker) {
        val username = botWorker.username
        val currentWorker = Thread.currentThread()
        try {
            val token = BotTokenVault.read(this, username)
                ?: throw IllegalStateException("Stored token not found. Add this bot again.")
            val prefs = getSharedPreferences("telegram_poll_offsets", MODE_PRIVATE)
            var offset = prefs.getLong(username.lowercase(), 0L)
            var retryDelayMs = 2_000L

            // Report an existing webhook before the first getUpdates request.
            // This is read-only: never remove or modify a webhook automatically.
            try {
                val webhook = TelegramBotApi.getWebhookInfo(token)
                if (webhook.active) {
                    val host = webhook.host.takeIf { it.isNotBlank() }?.let { " on $it" }.orEmpty()
                    updateNotification(
                        " @$username: Webhook is active$host; pending updates: ${webhook.pendingUpdates}. " +
                            "On-device polling needs that webhook disabled at its current provider."
                    )
                }
            } catch (_: Exception) {
                // Diagnostics must not prevent normal polling when the status endpoint is unavailable.
            }

            while (!botWorker.stopped && !currentWorker.isInterrupted) {
                try {
                    val updates = TelegramBotApi.getUpdates(token, offset, 10)
                    retryDelayMs = 2_000L
                    for (update in updates) {
                        if (botWorker.stopped || currentWorker.isInterrupted) break
                        if (update.callbackQueryId.isNotBlank()) {
                            // A callback acknowledgement is best-effort: an expired query or
                            // a transient answerCallbackQuery error must not discard the user's
                            // button selection before the workflow can process it.
                            try {
                                TelegramBotApi.answerCallbackQuery(token, update.callbackQueryId)
                            } catch (_: Exception) {
                                // Continue with callback_data; sending the workflow reply below
                                // will still surface genuine API/network failures.
                            }
                        }
                        if (update.text.isBlank()) {
                            // A photo, sticker, document, or other non-text update must not
                            // remain at the head of getUpdates forever.
                            offset = maxOf(offset, update.updateId + 1L)
                            prefs.edit().putLong(username.lowercase(), offset).apply()
                            continue
                        }
                        val stateScope = "${update.chatId}:${update.userId.ifBlank { update.chatId }}"
                        val flow = FlowEngine.execute(
                            update.text,
                            update.username.ifBlank { update.firstName },
                            loadFlowBlocks(username),
                            mapOf(
                                "first_name" to update.firstName,
                                "last_name" to update.lastName,
                                "chat_id" to update.chatId,
                                "chat_type" to update.chatType,
                                "chat_title" to update.chatTitle,
                                "language_code" to update.languageCode,
                                "bot_username" to username.removePrefix("@")
                            ),
                            UserStateStore.load(this, username, stateScope)
                        )
                        if (flow.success) {
                            flow.replies.forEachIndexed { index, reply ->
                                val attachment = flow.replyAttachments.getOrNull(index)
                                if ((reply.isNotBlank() || !attachment.isNullOrBlank()) && !botWorker.stopped) {
                                    val markup = flow.replyMarkups.getOrNull(index)
                                    if (!attachment.isNullOrBlank()) {
                                        TelegramBotApi.sendLocalFile(token, update.chatId, attachment, reply, markup)
                                    } else {
                                        TelegramBotApi.sendMessage(token, update.chatId, reply, markup)
                                    }
                                }
                            }
                        } else if (!botWorker.stopped) {
                            val reason = flow.error?.replace("\\n", " ")?.take(240) ?: "Unknown workflow error"
                            updateNotification(" @$username workflow error: $reason")
                            TelegramBotApi.sendMessage(
                                token,
                                update.chatId,
                                "This bot is temporarily unable to process the request. Please contact its owner."
                            )
                        }
                        if (flow.success) UserStateStore.save(this, username, stateScope, flow.userState)
                        saveConversation(username, update.chatId, update.username, update.text)
                        offset = maxOf(offset, update.updateId + 1L)
                        prefs.edit().putLong(username.lowercase(), offset).apply()
                    }
                } catch (error: Exception) {
                    if (botWorker.stopped || currentWorker.isInterrupted) break
                    val message = error.message ?: "Telegram polling failed"
                    val normalized = message.lowercase()
                    if (isTelegramPollingConflict(message)) {
                        val diagnostic = try {
                            val storedToken = BotTokenVault.read(this, username)
                                ?: throw IllegalStateException("Stored token not found")
                            val webhook = TelegramBotApi.getWebhookInfo(storedToken)
                            if (webhook.active) {
                                "Webhook is active" +
                                    (if (webhook.host.isNotBlank()) " on ${webhook.host}" else "") +
                                    "; pending updates: ${webhook.pendingUpdates}. Disable it at its current provider only if you intend to use on-device polling."
                            } else {
                                "No active webhook reported. Another getUpdates client may be using this bot token."
                            }
                        } catch (diagnosticError: Exception) {
                            "Webhook status could not be checked: ${diagnosticError.message ?: "unknown error"}"
                        }
                        updateNotification(" @$username: Polling conflict. $diagnostic")
                        break
                    }
                    updateNotification(" @$username: $message")
                    if (normalized.contains("unauthorized") ||
                        normalized.contains("invalid token") ||
                        normalized.contains("terminated by other getupdates")) break
                    try {
                        Thread.sleep(retryDelayMs)
                    } catch (_: InterruptedException) {
                        currentWorker.interrupt()
                        break
                    }
                    retryDelayMs = (retryDelayMs * 2L).coerceAtMost(60_000L)
                }
            }
        } catch (error: Exception) {
            if (!botWorker.stopped && !currentWorker.isInterrupted) {
                updateNotification(" @$username: ${error.message ?: "Unable to start"}")
            }
        } finally {
            synchronized(lock) {
                val key = username.lowercase()
                // A worker removed by an explicit stop or onDestroy must not
                // overwrite the persisted recovery list from its late finally block.
                if (workers[key] === botWorker) {
                    workers.remove(key)
                    persistActiveWorkers()
                    if (workers.isEmpty()) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        updateNotification()
                    }
                }
            }
        }
    }

    private fun loadFlowBlocks(username: String): List<FlowBlock> = try {
        val prefs = getSharedPreferences("bot_studio_flows", MODE_PRIVATE)
        val key = "bot_" + username.removePrefix("@").lowercase()
        val raw = prefs.getString(key, null) ?: prefs.getString("blocks", "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            FlowBlock(item.getLong("id"), item.getString("kind"), item.getString("title"), item.getString("detail"), item.optString("attachmentPath", ""))
        }
    } catch (_: Exception) { emptyList() }

    private fun saveConversation(bot: String, chatId: String, username: String, message: String) {
        val prefs = getSharedPreferences("bot_studio_chats", MODE_PRIVATE)
        val old = try { JSONArray(prefs.getString("items", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val next = JSONArray()
        next.put(JSONObject().put("botUsername", "@$bot").put("chatId", chatId)
            .put("username", username).put("lastMessage", message.take(120)))
        for (i in 0 until old.length()) {
            val item = old.optJSONObject(i) ?: continue
            if (item.optString("botUsername").equals("@$bot", true) && item.optString("chatId") == chatId) continue
            if (next.length() < 100) next.put(item)
        }
        prefs.edit().putString("items", next.toString()).apply()
    }

    private fun persistActiveWorkers() {
        val names = JSONArray()
        workers.values.map { it.username.lowercase() }.distinct().sorted().forEach { names.put(it) }
        getSharedPreferences(PREFS_ACTIVE_BOTS, MODE_PRIVATE).edit()
            .putString(KEY_ACTIVE_BOTS, names.toString()).apply()
    }

    private fun updateNotification(extra: String? = null) {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(extra))
    }

    private fun buildNotification(message: String? = null): Notification {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Bot background activity", NotificationManager.IMPORTANCE_LOW))
        }
        val names = workers.values.map { "@${it.username}" }.sorted()
        val title = if (names.isEmpty()) "Telegram Bot Studio" else "Telegram Bot Studio · ${names.joinToString(", ")}"
        val stopIntent = Intent(this, TelegramPollingService::class.java).setAction(ACTION_STOP_ALL)
        val stopPending = PendingIntent.getService(this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(message ?: if (names.isEmpty()) "No active bots" else "Receiving from ${names.size} bot(s)")
            .setOngoing(names.isNotEmpty())
            .addAction(android.R.drawable.ic_media_pause, "Stop all", stopPending)
            .build()
    }

    override fun onDestroy() {
        synchronized(lock) {
            // Do not overwrite the persisted active-bot list here.
            // Android may destroy a service while the app is backgrounded;
            // START_STICKY or the next app launch needs that list to recover.
            workers.values.forEach { stopWorker(it) }
            workers.clear()
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.telegrambotstudio.action.START_POLLING"
        const val ACTION_STOP = "com.telegrambotstudio.action.STOP_POLLING"
        const val ACTION_STOP_ALL = "com.telegrambotstudio.action.STOP_ALL_POLLING"
        const val EXTRA_BOT_USERNAME = "bot_username"
        const val PREFS_ACTIVE_BOTS = "telegram_active_bots"
        const val KEY_ACTIVE_BOTS = "active_usernames"
        private const val CHANNEL_ID = "telegram_bot_runtime"
        private const val NOTIFICATION_ID = 7312
    }
}
