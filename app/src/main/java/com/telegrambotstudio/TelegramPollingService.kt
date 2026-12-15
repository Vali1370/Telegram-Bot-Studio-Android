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
import java.util.concurrent.atomic.AtomicBoolean

class TelegramPollingService : Service() {
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    private var activeBot: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                running.set(false)
                worker?.interrupt()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val username = intent.getStringExtra(EXTRA_BOT_USERNAME)?.trim().orEmpty().removePrefix("@")
                if (username.isBlank()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (running.get() && activeBot.equals(username, true)) return START_NOT_STICKY

                running.set(false)
                worker?.interrupt()
                activeBot = username
                startForeground(NOTIFICATION_ID, buildNotification(username))
                running.set(true)
                worker = Thread({ poll(username) }, "telegram-poll-$username").also { it.start() }
            }
        }
        return START_NOT_STICKY
    }

    private fun poll(username: String) {
        val currentWorker = Thread.currentThread()
        try {
            val token = BotTokenVault.read(this, username)
                ?: throw IllegalStateException("Stored token not found. Add this bot again.")
            val prefs = getSharedPreferences("telegram_poll_offsets", MODE_PRIVATE)
            var offset = prefs.getLong(username.lowercase(), 0L)
            var retryDelayMs = 2_000L

            while (running.get() && !currentWorker.isInterrupted) {
                try {
                    val updates = TelegramBotApi.getUpdates(token, offset, 10)
                    retryDelayMs = 2_000L
                    for (update in updates) {
                        if (!running.get() || currentWorker.isInterrupted) break

                        val flow = FlowEngine.execute(update.text, update.username, loadFlowBlocks())
                        val reply = flow.reply
                        if (!reply.isNullOrBlank()) {
                            TelegramBotApi.sendMessage(token, update.chatId, reply)
                        }
                        saveConversation(username, update.chatId, update.username, update.text)

                        // Acknowledge an update only after its workflow and reply processing finish.
                        offset = maxOf(offset, update.updateId + 1L)
                        prefs.edit().putLong(username.lowercase(), offset).apply()
                    }
                } catch (error: Exception) {
                    if (!running.get() || currentWorker.isInterrupted) break
                    val message = error.message ?: "Telegram polling failed"
                    val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                    manager.notify(NOTIFICATION_ID, buildNotification(username, "Retrying: $message"))

                    val normalized = message.lowercase()
                    if (normalized.contains("unauthorized") ||
                        normalized.contains("invalid token") ||
                        normalized.contains("conflict with a webhook") ||
                        normalized.contains("terminated by other getupdates")) {
                        break
                    }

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
            if (running.get() && !currentWorker.isInterrupted) {
                val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(username, error.message ?: "Could not start polling"))
            }
        } finally {
            // An older worker must not stop a newer worker after switching bots.
            if (worker === currentWorker) {
                running.set(false)
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    private fun loadFlowBlocks(): List<FlowBlock> = try {
        val raw = getSharedPreferences("bot_studio_flows", MODE_PRIVATE)
            .getString("blocks", "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            FlowBlock(item.getLong("id"), item.getString("kind"), item.getString("title"), item.getString("detail"))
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

    private fun buildNotification(username: String, message: String = "Receiving Telegram messages"): Notification {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Bot background activity", NotificationManager.IMPORTANCE_LOW))
        }
        val stopIntent = Intent(this, TelegramPollingService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(this, 2, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Telegram Bot Studio · @$username")
            .setContentText(message)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
            .build()
    }

    override fun onDestroy() {
        running.set(false)
        worker?.interrupt()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.telegrambotstudio.action.START_POLLING"
        const val ACTION_STOP = "com.telegrambotstudio.action.STOP_POLLING"
        const val EXTRA_BOT_USERNAME = "bot_username"
        private const val CHANNEL_ID = "telegram_bot_runtime"
        private const val NOTIFICATION_ID = 7312
    }
}
