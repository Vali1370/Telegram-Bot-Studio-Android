package com.telegrambotstudio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF101827)
private val Panel = Color(0xFF1B2738)
private val Accent = Color(0xFF6C63FF)
private val Muted = Color(0xFF9AA8BA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // If Android did not recreate the sticky service, resume bots when
        // the user next opens the app. ACTION_START is idempotent in the service.
        loadActivePollingBots(this).forEach { username ->
            val serviceIntent = android.content.Intent(this, TelegramPollingService::class.java)
                .setAction(TelegramPollingService.ACTION_START)
                .putExtra(TelegramPollingService.EXTRA_BOT_USERNAME, username)
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
            } catch (_: Exception) {
                // Keep the UI available; the Bots screen can start polling manually.
            }
        }
        setContent { BotStudioApp() }
    }
}
private data class Bot(val name: String, val username: String)
private data class ChatContact(val botUsername: String, val chatId: String, val username: String, val lastMessage: String)

private fun loadActivePollingBots(context: android.content.Context): Set<String> = try {
    val raw = context.getSharedPreferences(TelegramPollingService.PREFS_ACTIVE_BOTS, android.content.Context.MODE_PRIVATE)
        .getString(TelegramPollingService.KEY_ACTIVE_BOTS, "[]") ?: "[]"
    val array = org.json.JSONArray(raw)
    (0 until array.length()).map { array.getString(it).lowercase() }.toSet()
} catch (_: Exception) { emptySet() }

private fun loadRecentChats(context: android.content.Context): List<ChatContact> = try {
    val raw = context.getSharedPreferences("bot_studio_chats", android.content.Context.MODE_PRIVATE)
        .getString("items", "[]") ?: "[]"
    val array = org.json.JSONArray(raw)
    (0 until array.length()).map { i ->
        val item = array.getJSONObject(i)
        ChatContact(item.getString("botUsername"), item.getString("chatId"), item.optString("username"), item.optString("lastMessage"))
    }
} catch (_: Exception) { emptyList() }

private fun saveRecentChats(context: android.content.Context, chats: List<ChatContact>) {
    val array = org.json.JSONArray()
    chats.take(100).forEach { chat ->
        array.put(org.json.JSONObject().put("botUsername", chat.botUsername).put("chatId", chat.chatId)
            .put("username", chat.username).put("lastMessage", chat.lastMessage))
    }
    context.getSharedPreferences("bot_studio_chats", android.content.Context.MODE_PRIVATE)
        .edit().putString("items", array.toString()).apply()
}

private fun loadSavedBots(context: android.content.Context): List<Bot> = try {
    val raw = context.getSharedPreferences("bot_studio_bots", android.content.Context.MODE_PRIVATE)
        .getString("items", "[]") ?: "[]"
    val array = org.json.JSONArray(raw)
    (0 until array.length()).map { index ->
        val item = array.getJSONObject(index)
        Bot(item.getString("name"), item.getString("username"))
    }
} catch (_: Exception) { emptyList() }

private fun saveBots(context: android.content.Context, bots: List<Bot>) {
    val array = org.json.JSONArray()
    bots.forEach { bot -> array.put(org.json.JSONObject().put("name", bot.name).put("username", bot.username)) }
    context.getSharedPreferences("bot_studio_bots", android.content.Context.MODE_PRIVATE)
        .edit().putString("items", array.toString()).apply()
}

private fun flowPreferenceKey(username: String): String =
    if (username.isBlank()) "blocks" else "bot_" + username.removePrefix("@").lowercase()

private fun loadFlowBlocks(context: android.content.Context, username: String = ""): List<FlowBlock> = try {
    val prefs = context.getSharedPreferences("bot_studio_flows", android.content.Context.MODE_PRIVATE)
    val key = flowPreferenceKey(username)
    val raw = prefs.getString(key, null)
        ?: prefs.getString("blocks", "[]") ?: "[]"
    val array = org.json.JSONArray(raw)
    (0 until array.length()).map { i ->
        val item = array.getJSONObject(i)
        FlowBlock(item.getLong("id"), item.getString("kind"), item.getString("title"), item.getString("detail"), item.optString("attachmentPath", ""))
    }
} catch (_: Exception) { emptyList() }

@Composable
private fun BotStudioApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var selectedUploadUris by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var selectedUploadNames by remember { mutableStateOf<List<String>>(emptyList()) }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val chosen = uris.take(10)
        selectedUploadUris = chosen
        selectedUploadNames = chosen.map { uri ->
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        }
    }
    LaunchedEffect(Unit) {
        val proxyPrefs = context.getSharedPreferences("telegram_proxy", android.content.Context.MODE_PRIVATE)
        val proxyEnabled = proxyPrefs.getBoolean("enabled", false)
        TelegramBotApi.configureProxy(
            proxyPrefs.getString("type", "HTTP") ?: "HTTP",
            if (proxyEnabled) proxyPrefs.getString("host", "").orEmpty() else "",
            if (proxyEnabled) proxyPrefs.getInt("port", 0) else 0
        )
    }
    var isEnglish by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var botPendingDeletion by remember { mutableStateOf<Bot?>(null) }
    var selectedBot by remember { mutableStateOf<Bot?>(null) }
    var showSendMessage by remember { mutableStateOf(false) }
    var chatId by remember { mutableStateOf("") }
    var outgoingMessage by remember { mutableStateOf("") }
    var sendingMessage by remember { mutableStateOf(false) }
    var sendStatus by remember { mutableStateOf<String?>(null) }
    var activePollingBots by remember { mutableStateOf(loadActivePollingBots(context)) }
    var pollStatus by remember { mutableStateOf<String?>(null) }
    var botName by remember { mutableStateOf("") }
    var botUser by remember { mutableStateOf("") }
    var botToken by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var connectionMessage by remember { mutableStateOf<String?>(null) }
    var bots by remember { mutableStateOf(loadSavedBots(context)) }
    var recentChats by remember { mutableStateOf(loadRecentChats(context)) }
    LaunchedEffect(bots) { saveBots(context, bots) }
    val nav = if (isEnglish) listOf("Home", "Bots", "Flow", "Chats", "Settings") else listOf("خانه", "ربات‌ها", "طراحی", "گفتگوها", "تنظیمات")
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Navy, surface = Panel)) {
        Scaffold(containerColor = Navy, bottomBar = {
            NavigationBar(containerColor = Panel) {
                val icons = listOf(Icons.Default.Home, Icons.Default.SmartToy, Icons.Default.AccountTree, Icons.Default.Chat, Icons.Default.Settings)
                nav.forEachIndexed { index, label ->
                    NavigationBarItem(selected = selectedTab == index, onClick = { selectedTab = index },
                        icon = { Icon(icons[index], contentDescription = label) }, label = { Text(label, fontSize = 10.sp) })
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("TELEGRAM", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text(if (isEnglish) "Bot Studio" else "ربات‌ساز تلگرام", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = { isEnglish = !isEnglish }) { Text(if (isEnglish) "فارسی" else "English", color = Color.White) }
                }
                when (selectedTab) {
                    0 -> HomeScreen(
                        isEnglish, bots.size, activePollingBots.size, recentChats.size,
                        { showAdd = true }, { selectedTab = 2 }, { selectedTab = 3 }
                    )
                    1 -> BotsScreen(isEnglish, bots, activePollingBots, { showAdd = true }, { botPendingDeletion = it }) { bot ->
                        selectedBot = bot
                        activePollingBots = loadActivePollingBots(context)
                        chatId = ""
                        outgoingMessage = ""
                        sendStatus = null
                        pollStatus = null
                        showSendMessage = true
                    }
                    2 -> FlowScreen(isEnglish, bots)
                    3 -> RecentChatsScreen(isEnglish, recentChats, bots) { bot, selectedChatId ->
                        selectedBot = bot
                        chatId = selectedChatId
                        outgoingMessage = ""
                        sendStatus = null
                        pollStatus = null
                        activePollingBots = loadActivePollingBots(context)
                        showSendMessage = true
                    }
                    else -> SettingsScreen(isEnglish, context, bots)
                }
            }
        }
        if (showAdd) AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(if (isEnglish) "Add a bot" else "افزودن ربات") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(botName, { botName = it }, label = { Text(if (isEnglish) "Bot name" else "نام ربات") }, singleLine = true)
                OutlinedTextField(botToken, { botToken = it; connectionMessage = null }, label = { Text(if (isEnglish) "BotFather token" else "توکن دریافتی از BotFather") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text(if (isEnglish) "The token is verified with Telegram and encrypted with Android Keystore before it is saved." else "توکن با تلگرام بررسی و پیش از ذخیره با Android Keystore رمزگذاری می‌شود.", color = Muted, fontSize = 12.sp)
                connectionMessage?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 12.sp) }
            } },
            confirmButton = {
                TextButton(enabled = !connecting && botToken.isNotBlank(), onClick = {
                    connecting = true
                    connectionMessage = null
                    val submittedToken = botToken.trim()
                    Thread {
                        try {
                            val identity = TelegramBotApi.getMe(submittedToken)
                            BotTokenVault.save(context, identity.username, submittedToken)
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                val displayName = botName.trim().ifBlank { identity.firstName }
                                bots = bots.filterNot { it.username.equals("@" + identity.username, true) } + Bot(displayName, "@" + identity.username)
                                botName = ""; botUser = ""; botToken = ""
                                connecting = false
                                showAdd = false
                            }
                        } catch (error: Exception) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                connecting = false
                                connectionMessage = error.message ?: (if (isEnglish) "Could not connect to Telegram." else "اتصال به تلگرام برقرار نشد.")
                            }
                        }
                    }.start()
                }) {
                    if (connecting) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(if (isEnglish) "Verify & Save" else "بررسی و ذخیره")
                }
            },
            dismissButton = { TextButton(enabled = !connecting, onClick = { showAdd = false; botToken = ""; connectionMessage = null }) { Text(if (isEnglish) "Cancel" else "انصراف") } },
            containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
        )
        botPendingDeletion?.let { bot ->
            AlertDialog(
                onDismissRequest = { botPendingDeletion = null },
                title = { Text(if (isEnglish) "Delete bot?" else "حذف ربات؟") },
                text = { Text(if (isEnglish)
                    "This removes the bot from this app, deletes its locally stored encrypted token and workflow, and stops its on-device receiver. It does not delete the bot from Telegram."
                    else "این کار ربات را از برنامه حذف می‌کند، توکن رمزگذاری‌شده و گردش‌کار محلی آن را پاک می‌کند و دریافت پیام روی گوشی را متوقف می‌کند. خود ربات در تلگرام حذف نخواهد شد.") },
                confirmButton = {
                    TextButton(onClick = {
                        val key = bot.username.removePrefix("@").lowercase()
                        val stopIntent = android.content.Intent(context, TelegramPollingService::class.java).apply {
                            action = TelegramPollingService.ACTION_STOP
                            putExtra(TelegramPollingService.EXTRA_BOT_USERNAME, bot.username)
                        }
                        try { context.startService(stopIntent) } catch (_: Exception) {}
                        BotTokenVault.delete(context, bot.username)
                        UserStateStore.deleteBot(context, bot.username)
                        context.getSharedPreferences("bot_studio_flows", android.content.Context.MODE_PRIVATE)
                            .edit().remove(flowPreferenceKey(bot.username)).apply()
                        bots = bots.filterNot { it.username.equals(bot.username, true) }
                        recentChats = recentChats.filterNot { it.botUsername.equals(bot.username, true) }
                        saveRecentChats(context, recentChats)
                        activePollingBots = activePollingBots - key
                        botPendingDeletion = null
                    }) { Text(if (isEnglish) "Delete" else "حذف", color = Color(0xFFE57373)) }
                },
                dismissButton = { TextButton(onClick = { botPendingDeletion = null }) { Text(if (isEnglish) "Cancel" else "انصراف") } },
                containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
            )
        }
        if (showSendMessage && selectedBot != null) {
            AlertDialog(
                onDismissRequest = { if (!sendingMessage) { showSendMessage = false } },
                title = { Text(if (isEnglish) "Send a test message" else "ارسال پیام آزمایشی") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedBot!!.username, color = Muted, fontSize = 12.sp)
                        OutlinedTextField(chatId, { chatId = it }, label = { Text("Chat ID") }, singleLine = true)
                        OutlinedTextField(outgoingMessage, { outgoingMessage = it }, label = { Text(if (isEnglish) "Message / file caption" else "متن پیام / توضیح فایل") }, minLines = 2)
                        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.AttachFile, null); Spacer(Modifier.width(6.dp))
                            Text(if (selectedUploadUris.isEmpty()) (if (isEnglish) "Choose photos, videos or files (up to 10)" else "انتخاب عکس، ویدئو یا فایل (حداکثر ۱۰ مورد)") else if (isEnglish) "${selectedUploadUris.size} files selected" else "${selectedUploadUris.size} فایل انتخاب شده")
                        }
                        if (selectedUploadUris.isNotEmpty()) {
                            Text(selectedUploadNames.take(3).joinToString("، ") +
                                if (selectedUploadNames.size > 3) " و ${selectedUploadNames.size - 3} فایل دیگر" else "",
                                color = Muted, fontSize = 11.sp, maxLines = 2)
                            TextButton(onClick = { selectedUploadUris = emptyList(); selectedUploadNames = emptyList() }) {
                                Text(if (isEnglish) "Clear selected files" else "پاک کردن فایل‌های انتخاب‌شده")
                            }
                        }
                        Text(if (isEnglish) "The user must first start the bot or add it to a group. Obtain the chat ID from an incoming update." else "کاربر باید ابتدا به ربات پیام بدهد یا ربات را به گروه اضافه کند. شناسه گفتگو را از پیام دریافتی ربات به دست آورید.", color = Muted, fontSize = 11.sp)
                        val botChats = recentChats.filter { it.botUsername.equals(selectedBot!!.username, true) }
                        if (botChats.isNotEmpty()) {
                            Text(if (isEnglish) "Recent conversations" else "گفتگوهای اخیر", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            botChats.take(8).forEach { contact ->
                                Row(Modifier.fillMaxWidth().clickable { chatId = contact.chatId; sendStatus = null }
                                    .background(Navy, RoundedCornerShape(10.dp)).padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(contact.username.ifBlank { if (isEnglish) "Telegram user / group" else "کاربر / گروه تلگرام" }, color = Color.White, fontSize = 12.sp)
                                        Text(contact.chatId, color = Accent, fontSize = 11.sp)
                                        Text(contact.lastMessage, color = Muted, fontSize = 10.sp, maxLines = 1)
                                    }
                                    TextButton(onClick = { chatId = contact.chatId; sendStatus = null }) { Text(if (isEnglish) "Use" else "انتخاب") }
                                }
                            }
                        }
                        sendStatus?.let { Text(it, color = if (it.startsWith("✓")) Color(0xFF81C784) else Color(0xFFFF8A80), fontSize = 12.sp) }
                        Text(if (isEnglish) "Receive messages and run the saved visual flow" else "دریافت پیام‌ها و اجرای گردش کار ذخیره‌شده", color = Color.White, fontSize = 12.sp)
                        pollStatus?.let { Text(it, color = Muted, fontSize = 11.sp) }
                        OutlinedButton(onClick = {
                            val bot = selectedBot ?: return@OutlinedButton
                            val serviceIntent = android.content.Intent(context, TelegramPollingService::class.java)
                            val botKey = bot.username.removePrefix("@").lowercase()
                            if (activePollingBots.contains(botKey)) {
                                serviceIntent.action = TelegramPollingService.ACTION_STOP
                                serviceIntent.putExtra(TelegramPollingService.EXTRA_BOT_USERNAME, bot.username)
                                context.startService(serviceIntent)
                                activePollingBots = activePollingBots - botKey
                                pollStatus = if (isEnglish) "Receiving stopped for this bot." else "دریافت پیام این ربات متوقف شد."
                            } else {
                                if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                                    (context as? android.app.Activity)?.requestPermissions(
                                        arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7313
                                    )
                                    pollStatus = if (isEnglish) "Allow notifications, then tap Start receiving again." else "مجوز اعلان‌ها را بدهید و دوباره شروع دریافت را بزنید."
                                    return@OutlinedButton
                                }
                                serviceIntent.action = TelegramPollingService.ACTION_START
                                serviceIntent.putExtra(TelegramPollingService.EXTRA_BOT_USERNAME, bot.username)
                                try {
                                    context.startForegroundService(serviceIntent)
                                    activePollingBots = activePollingBots + botKey
                                    pollStatus = if (isEnglish) "This bot is receiving in background. Other bots can run too." else "دریافت پیام این ربات در پس‌زمینه فعال شد؛ ربات‌های دیگر هم می‌توانند هم‌زمان اجرا شوند."
                                } catch (error: Exception) {
                                    pollStatus = error.message ?: "Could not start background service."
                                }
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(if (activePollingBots.contains(selectedBot?.username?.removePrefix("@")?.lowercase().orEmpty())) Icons.Default.Stop else Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (activePollingBots.contains(selectedBot?.username?.removePrefix("@")?.lowercase())) (if (isEnglish) "Stop this bot" else "توقف همین ربات") else (if (isEnglish) "Start receiving" else "شروع دریافت"))
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !sendingMessage && chatId.isNotBlank() && (outgoingMessage.isNotBlank() || selectedUploadUris.isNotEmpty()), onClick = {
                        val bot = selectedBot ?: return@TextButton
                        sendingMessage = true
                        sendStatus = null
                        Thread {
                            try {
                                val token = BotTokenVault.read(context, bot.username)
                                    ?: throw IllegalStateException("Stored token not found. Remove and add this bot again.")
                                val uploads = selectedUploadUris
                                if (uploads.isNotEmpty()) {
                                    var sent = 0
                                    val failures = mutableListOf<String>()
                                    uploads.forEachIndexed { index, uri ->
                                        try {
                                            TelegramBotApi.sendMedia(context, token, chatId.trim(), uri,
                                                if (index == 0) outgoingMessage else "")
                                            sent++
                                        } catch (error: Exception) {
                                            failures += "${selectedUploadNames.getOrNull(index) ?: "file"}: ${error.message ?: "failed"}"
                                        }
                                    }
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        sendingMessage = false
                                        if (failures.isEmpty()) {
                                            selectedUploadUris = emptyList()
                                            selectedUploadNames = emptyList()
                                            sendStatus = if (isEnglish) "✓ All $sent files sent." else "✓ هر $sent فایل ارسال شد."
                                        } else {
                                            sendStatus = (if (isEnglish) "Sent $sent of ${uploads.size}. Failed: " else "$sent از ${uploads.size} فایل ارسال شد. ناموفق: ") +
                                                failures.take(3).joinToString(" | ")
                                        }
                                    }
                                } else {
                                    TelegramBotApi.sendMessage(token, chatId.trim(), outgoingMessage)
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        sendingMessage = false
                                        sendStatus = if (isEnglish) "✓ Message sent." else "✓ پیام ارسال شد."
                                    }
                                }
                            } catch (error: Exception) {
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    sendingMessage = false
                                    sendStatus = error.message ?: (if (isEnglish) "Send failed." else "ارسال پیام ناموفق بود.")
                                }
                            }
                        }.start()
                    }) {
                        if (sendingMessage) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        else Text(if (isEnglish) "Send" else "ارسال")
                    }
                },
                dismissButton = { TextButton(enabled = !sendingMessage, onClick = { showSendMessage = false }) { Text(if (isEnglish) "Close" else "بستن") } },
                containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
            )
        }
    }
}
@Composable private fun HomeScreen(
    en: Boolean, count: Int, activeCount: Int, chatCount: Int,
    add: () -> Unit, builder: () -> Unit, openChats: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(
            Modifier.fillMaxWidth().background(
                Brush.linearGradient(listOf(Color(0xFF4038A8), Color(0xFF176B83))),
                RoundedCornerShape(24.dp)
            ).padding(20.dp)
        ) {
            Text(if (en) "YOUR WORKSPACE" else "فضای اختصاصی شما", color = Color(0xFFD8D5FF), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Spacer(Modifier.height(8.dp))
            Text(if (en) "Build smarter Telegram bots." else "ربات‌های تلگرامی هوشمندتر بسازید.", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(if (en) "Design conversations, manage bots and monitor activity in one place." else "مکالمه‌ها را طراحی کنید، ربات‌ها را مدیریت کنید و فعالیت‌ها را یک‌جا ببینید.", color = Color(0xFFE0E7FF), fontSize = 12.sp)
            Spacer(Modifier.height(16.dp))
            Button(onClick = add, colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF34318A))) {
                Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp)); Text(if (en) "Create your bot" else "ساخت ربات جدید")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatCard(if (en) "Bots" else "ربات‌ها", count.toString(), Modifier.weight(1f))
            StatCard(if (en) "Running" else "در حال اجرا", activeCount.toString(), Modifier.weight(1f))
            StatCard(if (en) "Chats" else "گفتگوها", chatCount.toString(), Modifier.weight(1f))
        }
        Text(if (en) "Workspace tools" else "ابزارهای فضای کار", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        ActionCard(Icons.Default.AccountTree, if (en) "Visual flow builder" else "طراحی بصری گفتگو", if (en) "Create branches, conditions and dynamic replies" else "ساخت شاخه‌ها، شرط‌ها و پاسخ‌های پویا", builder)
        ActionCard(Icons.Default.Chat, if (en) "Recent conversations" else "گفتگوهای اخیر", if (en) "Review chats and send a test message" else "مشاهده گفتگوها و ارسال پیام آزمایشی", openChats)
        ActionCard(Icons.Default.Security, if (en) "Secure bot management" else "مدیریت امن ربات‌ها", if (en) "Tokens are protected with Android Keystore" else "توکن‌ها با Android Keystore محافظت می‌شوند", add)
        InfoCard(if (en) "On-device mode" else "اجرای روی گوشی", if (en) "Bots can receive updates while Android allows the foreground service to run. Check battery optimization and notification permission if background work stops." else "ربات‌ها تا زمانی که اندروید اجازه اجرای سرویس پیش‌زمینه را بدهد پیام دریافت می‌کنند. اگر اجرای پس‌زمینه متوقف شد، مجوز اعلان و محدودیت باتری را بررسی کنید.")
    }
}
@Composable private fun BotsScreen(
    en: Boolean,
    bots: List<Bot>,
    activeBots: Set<String>,
    add: () -> Unit,
    deleteBot: (Bot) -> Unit,
    openBot: (Bot) -> Unit
) {
    var search by remember { mutableStateOf("") }
    val filtered = bots.filter { it.name.contains(search, true) || it.username.contains(search, true) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (en) "Your bots" else "ربات‌های شما", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(if (en) "${bots.size} configured bot(s)" else "${bots.size} ربات پیکربندی‌شده", color = Muted, fontSize = 11.sp)
        }
        Button(onClick = add) { Icon(Icons.Default.Add, null); Text(if (en) "Add" else "افزودن") }
    }
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
        label = { Text(if (en) "Search bots" else "جستجوی ربات‌ها") }
    )
    Spacer(Modifier.height(8.dp))
    if (filtered.isEmpty()) {
        InfoCard(if (en) "No bots found" else "رباتی پیدا نشد", if (bots.isEmpty()) {
            if (en) "Create your first bot to get started." else "برای شروع، اولین ربات خود را اضافه کنید."
        } else if (en) "Try another search." else "عبارت دیگری را جستجو کنید.")
    }
    filtered.forEach { bot ->
        val running = activeBots.contains(bot.username.removePrefix("@").lowercase())
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).background(Panel, RoundedCornerShape(18.dp)).clickable { openBot(bot) }.padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(Color(0xFF303D69), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.SmartToy, null, tint = Color(0xFFB9B3FF), modifier = Modifier.size(25.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(bot.name, color = Color.White, fontWeight = FontWeight.Bold)
                Text(bot.username, color = Muted, fontSize = 11.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(if (running) Color(0xFF66BB6A) else Muted, RoundedCornerShape(50)))
                    Spacer(Modifier.width(5.dp))
                    Text(if (running) (if (en) "Receiving updates" else "دریافت پیام فعال") else (if (en) "Stopped" else "متوقف"), color = if (running) Color(0xFF81C784) else Muted, fontSize = 10.sp)
                }
            }
            Icon(Icons.Default.Send, contentDescription = if (en) "Open bot" else "مدیریت ربات", tint = Accent, modifier = Modifier.size(18.dp))
            IconButton(onClick = { deleteBot(bot) }) {
                Icon(Icons.Default.Delete, contentDescription = if (en) "Delete bot" else "حذف ربات", tint = Color(0xFFE57373))
            }
        }
    }
}
@Composable private fun RecentChatsScreen(en: Boolean, chats: List<ChatContact>, bots: List<Bot>, openChat: (Bot, String) -> Unit) {
    var search by remember { mutableStateOf("") }
    val filtered = chats.filter { chat ->
        val bot = bots.firstOrNull { it.username.equals(chat.botUsername, true) }
        bot != null && (chat.username.contains(search, true) || chat.chatId.contains(search, true) ||
            chat.lastMessage.contains(search, true) || bot.name.contains(search, true) || bot.username.contains(search, true))
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (en) "Conversations" else "گفتگوها", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(if (en) "Recent chats collected from incoming bot updates." else "گفتگوهای اخیر ثبت‌شده از پیام‌های دریافتی ربات‌ها.", color = Muted, fontSize = 12.sp)
        OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null, tint = Muted) },
            label = { Text(if (en) "Search chats, users or bots" else "جستجوی گفتگو، کاربر یا ربات") })
        if (filtered.isEmpty()) {
            InfoCard(if (en) "No conversations found" else "گفتگویی پیدا نشد",
                if (chats.isEmpty()) {
                    if (en) "Start receiving updates for one of your bots. Chats will appear here after users message the bot." else "دریافت پیام را برای یکی از ربات‌ها فعال کنید. پس از پیام کاربران به ربات، گفتگوها در اینجا نمایش داده می‌شوند."
                } else { if (en) "Try another search phrase." else "عبارت جستجوی دیگری را امتحان کنید." })
        } else {
            filtered.forEach { chat ->
                val bot = bots.firstOrNull { it.username.equals(chat.botUsername, true) } ?: return@forEach
                Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).clickable { openChat(bot, chat.chatId) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(Color(0xFF303D69), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Default.ChatBubble, null, tint = Color(0xFFB9B3FF)) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(chat.username.ifBlank { if (en) "Telegram chat" else "گفتگوی تلگرام" }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(bot.name + " · " + bot.username, color = Accent, fontSize = 10.sp)
                        Text(chat.lastMessage.ifBlank { chat.chatId }, color = Muted, fontSize = 11.sp, maxLines = 1)
                    }
                    Icon(Icons.Default.ChevronRight, null, tint = Muted)
                }
            }
        }
    }
}
@Composable private fun FlowScreen(en: Boolean, bots: List<Bot>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("bot_studio_flows", android.content.Context.MODE_PRIVATE) }
    val defaults = listOf(
        FlowBlock(1L, "trigger", if (en) "Incoming message" else "دریافت پیام", if (en) "Starts when a user sends a message" else "با دریافت پیام از کاربر آغاز می‌شود"),
        FlowBlock(2L, "reply", if (en) "Automatic reply" else "پاسخ خودکار", if (en) "Thanks for your message! How can I help?" else "سلام! پیام شما دریافت شد. چطور می‌توانم کمک کنم؟")
    )
    fun encode(blocks: List<FlowBlock>): String {
        val array = org.json.JSONArray()
        blocks.forEach { b ->
            array.put(org.json.JSONObject().put("id", b.id).put("kind", b.kind).put("title", b.title).put("detail", b.detail).put("attachmentPath", b.attachmentPath))
        }
        return array.toString()
    }
    fun decode(raw: String): List<FlowBlock> = try {
        val array = org.json.JSONArray(raw)
        val parsed = (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            FlowBlock(item.getLong("id"), item.getString("kind"), item.getString("title"), item.getString("detail"), item.optString("attachmentPath", ""))
        }
        // Migrate the original placeholder workflow: its descriptive condition was
        // not a valid rule, so FlowEngine rejected every incoming update.
        val oldPlaceholder = parsed.size == 3 &&
            parsed[0].kind == "trigger" &&
            parsed[1].kind == "condition" &&
            parsed[1].detail in setOf("Evaluate message text or variables", "متن پیام یا متغیرها را بررسی می‌کند") &&
            parsed[2].kind == "reply" &&
            parsed[2].detail in setOf("Send a text response to the user", "یک پاسخ متنی برای کاربر می‌فرستد")
        if (oldPlaceholder) defaults else parsed
    } catch (_: Exception) { defaults }
    var selectedBotUsername by remember { mutableStateOf(bots.firstOrNull()?.username.orEmpty()) }
    var showBotPicker by remember { mutableStateOf(false) }
    var showTemplates by remember { mutableStateOf(false) }
    var showBlockPicker by remember { mutableStateOf(false) }
    var blockSearch by remember { mutableStateOf("") }
    var blockCategory by remember { mutableStateOf("all") }
    var blocks by remember { mutableStateOf(decode(loadFlowBlocks(context, bots.firstOrNull()?.username.orEmpty()).let { encode(it) })) }
    LaunchedEffect(selectedBotUsername) {
        val loaded = decode(prefs.getString(flowPreferenceKey(selectedBotUsername), null)
            ?: prefs.getString("blocks", null)?.takeIf { selectedBotUsername.isNotBlank() }
            ?: encode(defaults))
        blocks = loaded
        // Persist migrations immediately so the background polling service reads
        // the repaired workflow even if the user leaves this screen without editing.
        prefs.edit().putString(flowPreferenceKey(selectedBotUsername), encode(loaded)).apply()
    }
    LaunchedEffect(bots.map { it.username }) {
        if (bots.isNotEmpty() && bots.none { it.username == selectedBotUsername }) {
            selectedBotUsername = bots.first().username
        }
    }
    var editing by remember { mutableStateOf<FlowBlock?>(null) }
    var nextId by remember { mutableLongStateOf((blocks.maxOfOrNull { it.id } ?: 0L) + 1L) }
    var previewMessage by remember { mutableStateOf("hello") }
    var previewResult by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedBotUsername, blocks) {
        nextId = (blocks.maxOfOrNull { it.id } ?: 0L) + 1L
        editing = null
        previewResult = null
    }
    fun save(updated: List<FlowBlock>) {
        val normalized = updated.toMutableList()
        // A newly added keyboard should decorate the last existing reply by default.
        // Keep keyboards that already have a later reply in their intentional position.
        for (index in normalized.indices.reversed()) {
            if (normalized[index].kind != "keyboard" ||
                normalized.drop(index + 1).any { it.kind == "reply" }) continue
            val previousReply = (index - 1 downTo 0).firstOrNull { normalized[it].kind == "reply" }
            if (previousReply != null) {
                val keyboard = normalized.removeAt(index)
                normalized.add(previousReply, keyboard)
            }
        }
        blocks = normalized
        prefs.edit().putString(flowPreferenceKey(selectedBotUsername), encode(normalized)).apply()
    }
    Column(Modifier.fillMaxSize()) {
        Text(if (en) "Conversation flow" else "جریان مکالمه ربات", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(if (en) "Create and edit your bot's steps" else "مراحل مکالمه ربات را بسازید و ویرایش کنید", color = Muted, fontSize = 13.sp)
        val validationProblems = FlowEngine.validate(blocks)
        if (validationProblems.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 10.dp)
                    .background(Color(0xFF4A252B), RoundedCornerShape(12.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(if (en) "Workflow needs attention" else "گردش‌کار نیاز به اصلاح دارد",
                    color = Color(0xFFFFB4AB), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                validationProblems.take(6).forEach { problem ->
                    Text("• $problem", color = Color(0xFFFFDAD6), fontSize = 11.sp)
                }
                Text(if (en) "Incoming Telegram messages will not be processed until these issues are fixed."
                    else "تا زمان رفع این موارد، پیام‌های ورودی تلگرام پردازش نمی‌شوند.",
                    color = Color(0xFFFFB4AB), fontSize = 10.sp)
            }
        }
        InfoCard(
            if (en) "Dynamic reply variables" else "متغیرهای پاسخ پویا",
            if (en) "Use {message}, {username}, {first_name}, {last_name}, {chat_id}, {chat_type}, {chat_title}, {language_code}, and {bot_username} in any Reply. Values are filled from the real Telegram message when the bot runs."
            else "در متن هر پاسخ از {message}، {username}، {first_name}، {last_name}، {chat_id}، {chat_type}، {chat_title}، {language_code} و {bot_username} استفاده کنید. هنگام اجرای ربات، مقدارها از پیام واقعی تلگرام پر می‌شوند."
        )
        InfoCard(
            if (en) "Persistent user variables" else "متغیرهای ماندگار کاربر",
            if (en) "Add a Set Variable block with name=value, for example points=10 or visits={visits}. Use {points} in later replies and conditions. Values are saved separately for each bot and Telegram chat on this device."
            else "بلوک «تنظیم متغیر» را با ساختار name=value اضافه کنید؛ مانند points=10 یا visits={visits}. در پاسخ‌ها و شرط‌های بعدی از {points} استفاده کنید. مقدارها برای هر ربات و هر گفتگوی تلگرام جداگانه روی همین گوشی ذخیره می‌شوند."
        )
        InfoCard(
            if (en) "Condition rules" else "راهنمای شرط‌ها",
            if (en) "Use contains:word for message text or first_name:equals:Ali / chat_type:equals:private for Telegram fields. Consecutive conditions combine with AND. Numeric operators: gt, gte, lt, lte (example: visits:gte:5). Else If uses the same syntax; only the first matching branch runs. Else is the fallback."
            else "برای متن پیام از contains:متن و برای اطلاعات تلگرام از first_name:equals:علی یا chat_type:equals:private استفاده کنید. شرط‌های پشت‌سرهم با AND ترکیب می‌شوند. برای مقایسه عددی از visits:gte:5 یا points:lt:20 استفاده کنید (gt بزرگ‌تر، gte بزرگ‌تر یا مساوی، lt کوچک‌تر، lte کوچک‌تر یا مساوی). Else If همین ساختار را می‌پذیرد و فقط اولین شاخهٔ منطبق اجرا می‌شود. Else مسیر جایگزین است."
        )
        if (bots.isNotEmpty()) {
            OutlinedButton(onClick = { showBotPicker = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.SmartToy, null); Spacer(Modifier.width(8.dp))
                Text((if (en) "Workflow for: " else "گردش‌کار مخصوص: ") +
                    (bots.firstOrNull { it.username == selectedBotUsername }?.username ?: bots.first().username))
            }
        } else {
            InfoCard(if (en) "General workflow" else "گردش‌کار عمومی",
                if (en) "Add a bot to create a dedicated workflow for it." else "برای ساخت گردش‌کار اختصاصی، ابتدا یک ربات اضافه کنید.")
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(if (en) "Add a block" else "افزودن بلوک", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { showTemplates = true }) {
                Icon(Icons.Default.AutoAwesome, null, tint = Accent)
                Spacer(Modifier.width(4.dp))
                Text(if (en) "Templates" else "قالب‌های آماده")
            }
        }
        Button(onClick = { blockSearch = ""; blockCategory = "all"; showBlockPicker = true },
            modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 14.dp)) {
            Icon(Icons.Default.AddCircle, null); Spacer(Modifier.width(8.dp))
            Text(if (en) "Add a step" else "افزودن مرحله به ربات")
            Spacer(Modifier.weight(1f))
            Icon(Icons.Default.Tune, null)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showTemplates = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.AutoAwesome, null); Spacer(Modifier.width(5.dp))
                Text(if (en) "Ready templates" else "قالب‌های آماده", fontSize = 11.sp)
            }
            OutlinedButton(onClick = { previewResult = null }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.PlayCircleOutline, null); Spacer(Modifier.width(5.dp))
                Text(if (en) "Test flow below" else "آزمایش گردش‌کار", fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (blocks.isEmpty()) {
            InfoCard(if (en) "Empty workflow" else "گردش کار خالی است", if (en) "Add a trigger, condition or reply block." else "یک بلوک شروع، شرط یا پاسخ اضافه کنید.")
        }
        blocks.forEachIndexed { index, block ->
            val tint = when (block.kind) { "trigger" -> Accent; "condition" -> Color(0xFF13A88A); "else_if" -> Color(0xFFB18AE0); "else" -> Color(0xFF8E7CC3); "set_variable" -> Color(0xFF4DB6AC); "increment_variable" -> Color(0xFF80CBC4); else -> Color(0xFFE6A23C) }
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(Panel, RoundedCornerShape(14.dp)).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).background(tint, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Text((index + 1).toString(), color = Color.White, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(block.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(block.detail, color = Muted, fontSize = 11.sp, maxLines = 2)
                }
                IconButton(onClick = { editing = block }) { Icon(Icons.Default.Edit, contentDescription = if (en) "Edit" else "ویرایش", tint = Accent) }
                Column {
                    IconButton(onClick = {
                        if (index > 0) {
                            val changed = blocks.toMutableList()
                            val item = changed.removeAt(index); changed.add(index - 1, item); save(changed)
                        }
                    }, enabled = index > 0, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.ArrowUpward, null, tint = Muted, modifier = Modifier.size(17.dp)) }
                    IconButton(onClick = {
                        if (index < blocks.lastIndex) {
                            val changed = blocks.toMutableList()
                            val item = changed.removeAt(index); changed.add(index + 1, item); save(changed)
                        }
                    }, enabled = index < blocks.lastIndex, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.ArrowDownward, null, tint = Muted, modifier = Modifier.size(17.dp)) }
                }
                IconButton(onClick = { save(blocks.filterNot { it.id == block.id }) }) {
                    Icon(Icons.Default.Delete, contentDescription = if (en) "Delete" else "حذف", tint = Color(0xFFE57373))
                }
            }
            if (index < blocks.lastIndex) {
                Box(Modifier.padding(start = 26.dp).width(2.dp).height(12.dp).background(Accent))
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(if (en) "Test your workflow" else "آزمایش گردش کار", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        OutlinedTextField(value = previewMessage, onValueChange = { previewMessage = it; previewResult = null },
            modifier = Modifier.fillMaxWidth(), label = { Text(if (en) "Sample incoming message" else "پیام ورودی آزمایشی") }, singleLine = true)
        Button(onClick = {
            val result = FlowEngine.execute(previewMessage, "test_user", blocks, mapOf(
                "first_name" to "Test", "last_name" to "User", "chat_id" to "123456789",
                "chat_type" to "private", "chat_title" to "", "language_code" to "en",
                "bot_username" to "sample_bot"
            ))
            previewResult = buildString {
                append(if (result.success) (if (en) "Workflow completed" else "اجرای آزمایشی تمام شد") else (if (en) "Workflow error" else "خطای گردش کار"))
                result.replies.forEachIndexed { index, reply ->
                    append("\\n"); append(if (en) "Reply ${index + 1}: " else "پاسخ ${index + 1}: "); append(reply)
                }
                result.error?.let { append("\\n"); append(it) }
                result.trace.forEach { append("\\n• "); append(it) }
                if (result.success && result.replies.isEmpty() && result.error == null) append("\\n" + (if (en) "No reply matched the incoming message." else "هیچ پاسخی با پیام ورودی مطابقت نداشت."))
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (en) "Run local test" else "اجرای آزمایشی")
        }
        previewResult?.let { resultText ->
            Text(resultText, color = Color(0xFFB8C7D9), fontSize = 12.sp, modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp))
        }
        InfoCard(if (en) "Saved on this device" else "ذخیره‌شده روی دستگاه", if (en) "Workflow edits are saved locally. This preview runs the flow engine on-device; it does not yet connect to Telegram or send real messages." else "ویرایش‌ها محلی ذخیره می‌شوند. این پیش‌نمایش موتور گردش کار را روی گوشی اجرا می‌کند؛ هنوز به تلگرام وصل نمی‌شود و پیام واقعی نمی‌فرستد.")
    }
    if (showBlockPicker) {
        val choices = listOf(
            Triple("trigger", if (en) "Incoming message" else "شروع با پیام دریافتی", if (en) "Starts the workflow when a Telegram message arrives" else "با دریافت پیام جدید، گردش‌کار را آغاز می‌کند"),
            Triple("reply", if (en) "Send a reply" else "ارسال پاسخ", if (en) "Send text; supports {first_name}, {message} and variables" else "ارسال متن؛ پشتیبانی از {first_name}، {message} و متغیرها"),
            Triple("keyboard", if (en) "Add Telegram buttons" else "افزودن دکمه‌های تلگرام", if (en) "Adds an inline glass-button row by default; edit JSON for more buttons or a reply keyboard" else "به‌صورت پیش‌فرض دکمه‌های شیشه‌ای می‌سازد؛ برای تغییر چیدمان یا صفحه‌کلید معمولی JSON را ویرایش کنید"),
            Triple("condition", if (en) "If condition" else "اگر شرط برقرار بود", if (en) "Check text, Telegram fields or saved values" else "متن پیام، اطلاعات تلگرام یا مقدارهای ذخیره‌شده را بررسی می‌کند"),
            Triple("else_if", if (en) "Else if" else "وگرنه اگر", if (en) "Try another condition if the previous branch did not match" else "اگر شاخه قبلی برقرار نبود، شرط دیگری را بررسی می‌کند"),
            Triple("else", if (en) "Else / fallback" else "در غیر این صورت", if (en) "Fallback branch when earlier conditions do not match" else "وقتی شرط‌های قبلی برقرار نباشند اجرا می‌شود"),
            Triple("set_variable", if (en) "Save a value" else "ذخیره مقدار", if (en) "Save text as name=value for each chat" else "ذخیره متن با ساختار name=value برای هر گفتگو"),
            Triple("increment_variable", if (en) "Counter" else "شمارنده", if (en) "Increase a saved number: name or name=step" else "افزایش عدد ذخیره‌شده: name یا name=step"),
            Triple("reset_variable", if (en) "Reset value" else "صفر کردن مقدار", if (en) "Set a saved variable to zero" else "مقدار متغیر ذخیره‌شده را صفر می‌کند"),
            Triple("delete_variable", if (en) "Delete value" else "حذف مقدار", if (en) "Remove a saved variable from this chat" else "متغیر ذخیره‌شده را از این گفتگو حذف می‌کند")
        )
        val visibleChoices = choices.filter { (kind, title, detail) ->
            val triggerAllowed = kind != "trigger" || blocks.none { it.kind == "trigger" }
            val categoryMatch = triggerAllowed && when (blockCategory) {
                "flow" -> kind == "trigger" || kind == "reply" || kind == "keyboard"
                "logic" -> kind == "condition" || kind == "else_if" || kind == "else"
                "data" -> kind.endsWith("variable")
                else -> true
            }
            categoryMatch && (title.contains(blockSearch, true) || detail.contains(blockSearch, true))
        }
        AlertDialog(
            onDismissRequest = { showBlockPicker = false },
            title = { Text(if (en) "Add a workflow step" else "افزودن مرحله به گردش‌کار") },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(if (en) "Choose what your bot should do next. You can edit every step later." else "انتخاب کنید ربات در مرحله بعد چه کاری انجام دهد. همه مراحل بعداً قابل ویرایش هستند.",
                        color = Muted, fontSize = 12.sp)
                    OutlinedTextField(value = blockSearch, onValueChange = { blockSearch = it },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        label = { Text(if (en) "Search actions" else "جستجوی قابلیت‌ها") })
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("all" to (if (en) "All" else "همه"),
                            "flow" to (if (en) "Start & reply" else "شروع و پاسخ"),
                            "logic" to (if (en) "Logic" else "منطق"),
                            "data" to (if (en) "Variables" else "متغیرها")).forEach { (key, label) ->
                            FilterChip(selected = blockCategory == key, onClick = { blockCategory = key },
                                label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    visibleChoices.forEach { (kind, title, detail) ->
                        OutlinedButton(onClick = {
                            val colorTitle = title
                            val initialDetail = if (kind == "keyboard") {
                                """{"inline_keyboard":[[{"text":"بله","callback_data":"yes"},{"text":"خیر","callback_data":"no"}]]}"""
                            } else detail
                            save(blocks + FlowBlock(nextId++, kind, colorTitle, initialDetail))
                            showBlockPicker = false
                        }, modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text(detail, color = Muted, fontSize = 10.sp, maxLines = 2)
                            }
                            Icon(Icons.Default.Add, null, tint = Accent)
                        }
                    }
                    if (visibleChoices.isEmpty()) Text(if (en) "No matching actions." else "قابلیتی با این عبارت پیدا نشد.",
                        color = Muted, fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { showBlockPicker = false }) { Text(if (en) "Close" else "بستن") } },
            containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
        )
    }
    if (showTemplates) AlertDialog(
        onDismissRequest = { showTemplates = false },
        title = { Text(if (en) "Starter templates" else "قالب‌های آماده") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (en) "Insert a ready-to-edit conversation pattern into this bot's workflow." else "یک الگوی مکالمه آماده و قابل ویرایش به گردش‌کار این ربات اضافه کنید.", color = Muted, fontSize = 12.sp)
                OutlinedButton(onClick = {
                    save(blocks + listOf(
                        FlowBlock(nextId++, "condition", if (en) "Greeting condition" else "شرط خوشامدگویی", "contains:سلام"),
                        FlowBlock(nextId++, "reply", if (en) "Welcome reply" else "پاسخ خوشامدگویی", if (en) "Hello {first_name}! Welcome. How can I help you?" else "سلام {first_name}! خوش آمدی. چطور می‌توانم کمکت کنم؟")
                    ))
                    showTemplates = false
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.WavingHand, null); Spacer(Modifier.width(8.dp)); Text(if (en) "Welcome message" else "پیام خوشامدگویی")
                }
                OutlinedButton(onClick = {
                    save(blocks + listOf(
                        FlowBlock(nextId++, "condition", if (en) "Help condition" else "شرط درخواست راهنما", "contains:کمک"),
                        FlowBlock(nextId++, "reply", if (en) "Help response" else "پاسخ راهنما", if (en) "I can help you. Send your question and our team will get back to you." else "من آماده راهنمایی شما هستم. پرسش خود را ارسال کنید تا راهنمایی‌تان کنم.")
                    ))
                    showTemplates = false
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.HelpOutline, null); Spacer(Modifier.width(8.dp)); Text(if (en) "Help response" else "پاسخ درخواست کمک")
                }
                OutlinedButton(onClick = {
                    save(blocks + listOf(
                        FlowBlock(nextId++, "else", if (en) "Fallback branch" else "شاخه پاسخ پیش‌فرض", if (en) "Runs when previous conditions do not match" else "وقتی شرط‌های قبلی برقرار نباشند اجرا می‌شود"),
                        FlowBlock(nextId++, "reply", if (en) "Fallback reply" else "پاسخ پیش‌فرض", if (en) "I did not understand that. Please try another message." else "متوجه پیام شما نشدم. لطفاً پیام دیگری بفرستید.")
                    ))
                    showTemplates = false
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Forum, null); Spacer(Modifier.width(8.dp)); Text(if (en) "Default fallback" else "پاسخ پیش‌فرض")
                }
                OutlinedButton(onClick = {
                    val menuMarkup = """{"inline_keyboard":[[{"text":"🏠 خانه","callback_data":"menu:home"},{"text":"❓ راهنما","callback_data":"menu:help"}],[{"text":"☎️ ارتباط با ما","callback_data":"menu:contact"}]]}"""
                    val menuBlocks = listOf(
                        FlowBlock(nextId++, "keyboard", if (en) "Glass menu" else "منوی شیشه‌ای",
                            menuMarkup),
                        FlowBlock(nextId++, "reply", if (en) "Menu welcome" else "خوشامد منوی اصلی",
                            if (en) "Welcome! Choose an option below." else "خوش آمدید! یکی از گزینه‌های منو را انتخاب کنید."),
                        FlowBlock(nextId++, "condition", "Menu: home", "message:equals:menu:home"),
                        FlowBlock(nextId++, "keyboard", if (en) "Keep menu visible" else "نمایش دوباره منو", menuMarkup),
                        FlowBlock(nextId++, "reply", if (en) "Home response" else "پاسخ خانه",
                            if (en) "You are on the home page." else "شما در صفحه اصلی هستید."),
                        FlowBlock(nextId++, "condition", "Menu: help", "message:equals:menu:help"),
                        FlowBlock(nextId++, "keyboard", if (en) "Keep menu visible" else "نمایش دوباره منو", menuMarkup),
                        FlowBlock(nextId++, "reply", if (en) "Help response" else "پاسخ راهنما",
                            if (en) "Send your question and we will help." else "سوال خود را ارسال کنید تا راهنمایی‌تان کنیم."),
                        FlowBlock(nextId++, "condition", "Menu: contact", "message:equals:menu:contact"),
                        FlowBlock(nextId++, "keyboard", if (en) "Keep menu visible" else "نمایش دوباره منو", menuMarkup),
                        FlowBlock(nextId++, "reply", if (en) "Contact response" else "پاسخ ارتباط",
                            if (en) "Please describe how we can contact you." else "لطفاً توضیح دهید از چه طریقی می‌خواهید با ما ارتباط بگیرید.")
                    )
                    save(blocks + menuBlocks)
                    showTemplates = false
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Dashboard, null); Spacer(Modifier.width(8.dp)); Text(if (en) "Glass-style main menu" else "ساخت منوی شیشه‌ای آماده")
                }
            }
        },
        confirmButton = { TextButton(onClick = { showTemplates = false }) { Text(if (en) "Close" else "بستن") } },
        containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
    )
    if (showBotPicker) AlertDialog(
        onDismissRequest = { showBotPicker = false },
        title = { Text(if (en) "Choose a bot" else "انتخاب ربات") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            bots.forEach { bot ->
                TextButton(onClick = { selectedBotUsername = bot.username; showBotPicker = false },
                    modifier = Modifier.fillMaxWidth()) {
                    Text((if (selectedBotUsername == bot.username) "✓ " else "") + bot.name + " · " + bot.username)
                }
            }
        } },
        confirmButton = { TextButton(onClick = { showBotPicker = false }) { Text(if (en) "Close" else "بستن") } },
        containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
    )
    editing?.let { current ->
        var title by remember(current.id) { mutableStateOf(current.title) }
        var detail by remember(current.id) { mutableStateOf(current.detail) }
        var attachmentPath by remember(current.id) { mutableStateOf(current.attachmentPath) }
        var attachmentError by remember(current.id) { mutableStateOf<String?>(null) }
        var showMediaLibrary by remember(current.id) { mutableStateOf(false) }
        var libraryFiles by remember(current.id) { mutableStateOf<List<java.io.File>>(emptyList()) }
        var libraryStatus by remember(current.id) { mutableStateOf<String?>(null) }
        var librarySearch by remember(current.id) { mutableStateOf("") }
        var libraryCategory by remember(current.id) { mutableStateOf("all") }
        var previewFile by remember(current.id) { mutableStateOf<java.io.File?>(null) }
        val botFolder = selectedBotUsername.removePrefix("@").lowercase()
            .replace(Regex("[^a-z0-9_-]"), "_").ifBlank { "general" }
        val libraryDirectory = java.io.File(java.io.File(context.filesDir, "workflow_media"), botFolder)
        fun refreshLibrary() {
            libraryFiles = libraryDirectory.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
        }
        val libraryImportPicker = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
        ) { uris ->
            libraryStatus = null
            try {
                libraryDirectory.mkdirs()
                var imported = 0
                uris.take(10).forEach { uri ->
                    val originalName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                    } ?: "media_file"
                    val safeName = originalName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._ -]"), "_")
                        .trim().take(80).ifBlank { "media_file" }
                    val destination = java.io.File(libraryDirectory, "${System.currentTimeMillis()}_$safeName")
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            destination.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var total = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= 50L * 1024L * 1024L) { "Each file must be 50 MB or smaller." }
                                    output.write(buffer, 0, count)
                                }
                            }
                        } ?: throw IllegalStateException("Cannot read selected file.")
                        imported++
                    } catch (error: Exception) {
                        destination.delete()
                        throw error
                    }
                }
                refreshLibrary()
                libraryStatus = if (en) "Imported $imported file(s)." else "$imported فایل وارد کتابخانه شد."
            } catch (error: Exception) {
                refreshLibrary()
                libraryStatus = error.message ?: (if (en) "Import failed." else "وارد کردن فایل ناموفق بود.")
            }
        }
        val attachmentPicker = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                try {
                    libraryDirectory.mkdirs()
                    val directory = libraryDirectory
                    val originalName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                    } ?: "attachment"
                    val extension = originalName.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }?.let { ".$it" } ?: ".bin"
                    val destination = java.io.File.createTempFile("workflow_media_", extension, directory)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        destination.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 50L * 1024L * 1024L) { "File exceeds 50 MB." }
                                output.write(buffer, 0, count)
                            }
                        }
                    } ?: throw IllegalStateException("Cannot read selected file.")
                    attachmentPath = destination.absolutePath
                    refreshLibrary()
                    attachmentError = null
                } catch (error: Exception) {
                    attachmentError = error.message ?: "Could not copy attachment."
                }
            }
        }
        val previewBitmap = remember(previewFile?.absolutePath) {
            previewFile?.let { file ->
                try {
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
                    android.graphics.BitmapFactory.decodeFile(file.absolutePath,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                } catch (_: Exception) { null }
            }
        }
        previewFile?.let { file ->
            val extension = file.extension.lowercase()
            val isImage = extension in setOf("jpg", "jpeg", "png", "webp", "bmp")
            val isVideo = extension in setOf("mp4", "m4v", "mov", "webm", "mkv", "3gp")
            AlertDialog(
                onDismissRequest = { previewFile = null },
                title = { Text(if (en) "Media preview" else "پیش‌نمایش رسانه") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isImage && previewBitmap != null) {
                            androidx.compose.foundation.Image(
                                bitmap = previewBitmap.asImageBitmap(),
                                contentDescription = file.name,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)
                            )
                        } else {
                            Icon(if (isVideo) Icons.Default.VideoLibrary else Icons.Default.InsertDriveFile,
                                contentDescription = null, tint = Accent, modifier = Modifier.size(56.dp).align(Alignment.CenterHorizontally))
                            Text(if (isVideo) (if (en) "Video file" else "فایل ویدئویی") else (if (en) "Document or other file" else "سند یا فایل دیگر"),
                                color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally))
                        }
                        Text(file.name.substringAfter('_', file.name), color = Color.White, fontSize = 12.sp)
                        Text(String.format(java.util.Locale.US, "%.2f MB · %s",
                            file.length() / 1048576.0, file.extension.uppercase().ifBlank { "FILE" }),
                            color = Muted, fontSize = 11.sp)
                        if (isImage && previewBitmap == null) {
                            Text(if (en) "This image format could not be previewed." else "پیش‌نمایش این قالب تصویر در دسترس نیست.",
                                color = Muted, fontSize = 11.sp)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { attachmentPath = file.absolutePath; attachmentError = null; previewFile = null; showMediaLibrary = false }) {
                        Text(if (en) "Use this file" else "استفاده از این فایل")
                    }
                },
                dismissButton = { TextButton(onClick = { previewFile = null }) { Text(if (en) "Close" else "بستن") } },
                containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
            )
        }
        if (showMediaLibrary) AlertDialog(
            onDismissRequest = { showMediaLibrary = false },
            title = { Text(if (en) "Media library · " + botFolder else "کتابخانه رسانه · " + botFolder) },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (en) "Files are stored privately on this phone for this bot only. Import up to 10 files at a time; each file can be up to 50 MB." else "فایل‌ها فقط در حافظه خصوصی همین گوشی و برای همین ربات ذخیره می‌شوند. هر بار حداکثر ۱۰ فایل و هر فایل تا ۵۰ مگابایت قابل ورود است.",
                        color = Muted, fontSize = 11.sp)
                    Button(onClick = { libraryImportPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Add, null); Spacer(Modifier.width(6.dp))
                        Text(if (en) "Import files" else "وارد کردن فایل‌ها")
                    }
                    libraryStatus?.let { Text(it, color = Muted, fontSize = 11.sp) }
                    if (libraryFiles.isEmpty()) {
                        Text(if (en) "Your media library is empty." else "کتابخانه رسانه خالی است.", color = Muted, fontSize = 12.sp)
                    } else {
                        OutlinedTextField(
                            value = librarySearch, onValueChange = { librarySearch = it },
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            label = { Text(if (en) "Search files" else "جستجوی فایل‌ها") }
                        )
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("all" to (if (en) "All" else "همه"),
                                "images" to (if (en) "Images" else "تصاویر"),
                                "videos" to (if (en) "Videos" else "ویدئوها"),
                                "documents" to (if (en) "Documents" else "اسناد")).forEach { (key, label) ->
                                FilterChip(selected = libraryCategory == key, onClick = { libraryCategory = key },
                                    label = { Text(label, fontSize = 10.sp) })
                            }
                        }
                    }
                    val visibleLibraryFiles = libraryFiles.filter { file ->
                        val extension = file.extension.lowercase()
                        val image = extension in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
                        val video = extension in setOf("mp4", "m4v", "mov", "webm", "mkv", "3gp")
                        val categoryMatches = when (libraryCategory) {
                            "images" -> image
                            "videos" -> video
                            "documents" -> !image && !video
                            else -> true
                        }
                        categoryMatches && file.name.contains(librarySearch.trim(), ignoreCase = true)
                    }
                    if (libraryFiles.isNotEmpty() && visibleLibraryFiles.isEmpty()) {
                        Text(if (en) "No files match this filter." else "فایلی با این فیلتر پیدا نشد.", color = Muted, fontSize = 12.sp)
                    }
                    visibleLibraryFiles.forEach { file ->
                        val inUse = blocks.any { it.attachmentPath == file.absolutePath } || attachmentPath == file.absolutePath
                        Row(Modifier.fillMaxWidth().background(Navy, RoundedCornerShape(10.dp)).padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(file.name.substringAfter('_', file.name), color = Color.White, fontSize = 12.sp, maxLines = 2)
                                Text(String.format(java.util.Locale.US, "%.1f MB · %s",
                                    file.length() / 1048576.0, file.extension.uppercase().ifBlank { "FILE" }),
                                    color = Muted, fontSize = 10.sp)
                            }
                            IconButton(onClick = { previewFile = file }) {
                                Icon(Icons.Default.Visibility, contentDescription = if (en) "Preview" else "پیش‌نمایش", tint = Accent)
                            }
                            TextButton(onClick = {
                                attachmentPath = file.absolutePath
                                attachmentError = null
                                showMediaLibrary = false
                            }) { Text(if (en) "Use" else "انتخاب") }
                            IconButton(enabled = !inUse, onClick = {
                                file.delete()
                                refreshLibrary()
                                libraryStatus = if (en) "File deleted." else "فایل حذف شد."
                            }) {
                                Icon(Icons.Default.Delete, null, tint = if (inUse) Muted else Color(0xFFE57373))
                            }
                        }
                        if (inUse) Text(if (en) "In use by a workflow reply; remove it from the reply before deleting." else "این فایل در پاسخ گردش‌کار استفاده می‌شود؛ ابتدا پیوست را از پاسخ بردارید.",
                            color = Muted, fontSize = 9.sp)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMediaLibrary = false }) { Text(if (en) "Close" else "بستن") } },
            containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
        )
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (en) "Edit block" else "ویرایش بلوک") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(if (en) "Title" else "عنوان") }, singleLine = true)
                    if (current.kind == "keyboard") {
                        Text(
                            if (en) "Glass-style inline buttons are prefilled. Each callback_data value becomes the next workflow input. This button block is automatically placed before the reply it decorates." else "نمونه دکمه‌های شیشه‌ای از قبل آماده است. مقدار callback_data هر دکمه به‌عنوان ورودی گردش‌کار بعدی بررسی می‌شود. این بلوک به‌طور خودکار پیش از پاسخی قرار می‌گیرد که باید دکمه‌ها را نمایش دهد.",
                            color = Muted, fontSize = 11.sp
                        )
                    }
                    OutlinedTextField(
                        value = detail, onValueChange = { detail = it },
                        label = { Text(if (current.kind == "keyboard") "Telegram reply_markup JSON" else if (en) "Description / message" else "توضیح / متن پیام") },
                        minLines = if (current.kind == "keyboard") 5 else 2
                    )
                    if (current.kind == "reply") {
                        OutlinedButton(onClick = { attachmentPicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.AttachFile, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (attachmentPath.isBlank()) (if (en) "Attach image, video or file" else "پیوست عکس، ویدئو یا فایل") else (if (en) "Replace attached file" else "جایگزینی فایل پیوست"))
                        }
                        OutlinedButton(onClick = {
                            refreshLibrary()
                            libraryStatus = null
                            showMediaLibrary = true
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Collections, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (en) "Open this bot's media library" else "باز کردن کتابخانه رسانه این ربات")
                        }
                        if (attachmentPath.isNotBlank()) {
                            Text(if (en) "Attached: " + java.io.File(attachmentPath).name else "پیوست: " + java.io.File(attachmentPath).name,
                                color = Muted, fontSize = 11.sp, maxLines = 2)
                            TextButton(onClick = { attachmentPath = ""; attachmentError = null }) {
                                Text(if (en) "Remove attachment" else "حذف پیوست")
                            }
                        }
                        attachmentError?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 11.sp) }
                        Text(if (en) "The file is copied into app-private storage and sent automatically with this reply." else "فایل در حافظه خصوصی برنامه کپی می‌شود و همراه این پاسخ به‌صورت خودکار ارسال می‌شود.",
                            color = Muted, fontSize = 10.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    save(blocks.map { if (it.id == current.id) it.copy(title = title, detail = detail, attachmentPath = attachmentPath) else it })
                    editing = null
                }) { Text(if (en) "Save" else "ذخیره") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(if (en) "Cancel" else "انصراف") } },
            containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
        )
    }
}
@Composable private fun SettingsScreen(en: Boolean, context: android.content.Context, localBots: List<Bot>) {
    var baseUrl by remember { mutableStateOf(ServerConfigVault.baseUrl(context)) }
    var apiKey by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var remoteCount by remember { mutableIntStateOf(-1) }
    val proxyPrefs = remember { context.getSharedPreferences("telegram_proxy", android.content.Context.MODE_PRIVATE) }
    var proxyEnabled by remember { mutableStateOf(proxyPrefs.getBoolean("enabled", false)) }
    var proxyType by remember { mutableStateOf(proxyPrefs.getString("type", "HTTP") ?: "HTTP") }
    var proxyHost by remember { mutableStateOf(proxyPrefs.getString("host", "").orEmpty()) }
    var proxyPort by remember { mutableStateOf(proxyPrefs.getInt("port", 0).takeIf { it > 0 }?.toString().orEmpty()) }
    var proxyStatus by remember { mutableStateOf<String?>(null) }
    var telegramDiagnostic by remember { mutableStateOf<String?>(null) }
    var diagnosticBusy by remember { mutableStateOf(false) }
    Text(if (en) "Settings" else "تنظیمات", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    InfoCard(if (en) "Language" else "زبان", if (en) "Persian / English — use the switch in the top bar." else "فارسی / انگلیسی — از کلید تغییر زبان بالای صفحه استفاده کنید.")
    Spacer(Modifier.height(8.dp))
    Text(if (en) "Telegram proxy" else "پروکسی تلگرام", color = Color.White, fontWeight = FontWeight.Bold)
    Text(if (en) "Optional HTTP or SOCKS proxy for Telegram Bot API traffic. It does not change your phone's system proxy." else "پروکسی اختیاری HTTP یا SOCKS برای ارتباط برنامه با API تلگرام؛ تنظیمات پراکسی کل گوشی را تغییر نمی‌دهد.", color = Muted, fontSize = 11.sp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (en) "Enable proxy" else "فعال‌سازی پروکسی", color = Color.White, modifier = Modifier.weight(1f))
        Switch(checked = proxyEnabled, onCheckedChange = { proxyEnabled = it; proxyStatus = null })
    }
    if (proxyEnabled) {
        OutlinedTextField(proxyType, { proxyType = it.uppercase().filter { ch -> ch.isLetter() }.take(5) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (en) "Type: HTTP or SOCKS" else "نوع: HTTP یا SOCKS") })
        OutlinedTextField(proxyHost, { proxyHost = it; proxyStatus = null },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (en) "Proxy host / IP" else "میزبان / IP پروکسی") })
        OutlinedTextField(proxyPort, { proxyPort = it.filter(Char::isDigit).take(5); proxyStatus = null },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(if (en) "Port" else "پورت") })
    }
    Button(onClick = {
        try {
            val host = if (proxyEnabled) proxyHost.trim() else ""
            val port = if (host.isBlank()) 0 else proxyPort.toIntOrNull() ?: throw IllegalArgumentException("Invalid proxy port.")
            require(host.isBlank() || (proxyType in setOf("HTTP", "SOCKS") && port in 1..65535)) { "Enter a valid HTTP/SOCKS host and port." }
            proxyPrefs.edit().putBoolean("enabled", proxyEnabled).putString("type", proxyType)
                .putString("host", host).putInt("port", port).apply()
            TelegramBotApi.configureProxy(proxyType, host, port)
            proxyStatus = if (en) "Proxy settings saved." else "تنظیمات پروکسی ذخیره شد."
        } catch (error: Exception) {
            proxyStatus = error.message ?: (if (en) "Invalid proxy settings." else "تنظیمات پروکسی نامعتبر است.")
        }
    }, modifier = Modifier.fillMaxWidth()) { Text(if (en) "Save proxy settings" else "ذخیره تنظیمات پروکسی") }
    proxyStatus?.let { Text(it, color = if (it.contains("saved") || it.contains("ذخیره")) Color(0xFF81C784) else Color(0xFFFF8A80), fontSize = 12.sp) }
    Spacer(Modifier.height(14.dp))
    Text(if (en) "Telegram connection diagnostics" else "عیب‌یابی اتصال تلگرام", color = Color.White, fontWeight = FontWeight.Bold)
    Text(
        if (en) "Read-only check for each saved bot. It verifies the token and reports whether a webhook is active; it never changes or deletes webhook settings."
        else "بررسی فقط‌خواندنی برای هر ربات ذخیره‌شده؛ اعتبار توکن و فعال‌بودن وب‌هوک را بررسی می‌کند و هیچ تنظیمی را تغییر نمی‌دهد یا حذف نمی‌کند.",
        color = Muted, fontSize = 11.sp
    )
    if (localBots.isEmpty()) {
        Text(if (en) "Add a bot first to run diagnostics." else "برای عیب‌یابی ابتدا یک ربات اضافه کنید.", color = Muted, fontSize = 12.sp)
    } else {
        localBots.forEach { bot ->
            OutlinedButton(
                enabled = !diagnosticBusy,
                onClick = {
                    diagnosticBusy = true
                    telegramDiagnostic = if (en) "Checking @${bot.username}…" else "در حال بررسی @${bot.username}…"
                    Thread {
                        val result = try {
                            val token = BotTokenVault.read(context, bot.username)
                                ?: throw IllegalStateException(if (en) "Saved token not found. Remove and add this bot again." else "توکن ذخیره‌شده پیدا نشد؛ ربات را دوباره اضافه کنید.")
                            val info = TelegramBotApi.getWebhookInfo(token)
                            if (info.active) {
                                if (en) " @${bot.username}: Webhook ACTIVE on ${info.host.ifBlank { "unknown host" }}; pending updates: ${info.pendingUpdates}. On-device getUpdates polling cannot receive updates while this webhook is active."
                                else " @${bot.username}: وب‌هوک فعال است؛ میزبان: ${info.host.ifBlank { "نامشخص" }}؛ پیام‌های در انتظار: ${info.pendingUpdates}. تا وقتی وب‌هوک فعال باشد، دریافت با getUpdates روی گوشی انجام نمی‌شود."
                            } else {
                                if (en) " @${bot.username}: Token is valid and no webhook is active. If polling still reports a conflict, another app/device may be calling getUpdates with this token."
                                else " @${bot.username}: توکن معتبر است و وب‌هوک فعالی وجود ندارد. اگر همچنان خطای تداخل دریافت می‌کنید، احتمالاً برنامه یا دستگاه دیگری با همین توکن از getUpdates استفاده می‌کند."
                            }
                        } catch (error: Exception) {
                            (if (en) " @${bot.username}: Diagnostic failed — " else " @${bot.username}: عیب‌یابی ناموفق بود — ") + (error.message ?: "Unknown error")
                        }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            telegramDiagnostic = result
                            diagnosticBusy = false
                        }
                    }.start()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text((if (en) "Check @" else "بررسی @") + bot.username) }
        }
    }
    if (diagnosticBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
    telegramDiagnostic?.let { Text(it, color = if (it.contains("ACTIVE") || it.contains("فعال است") || it.contains("failed") || it.contains("ناموفق")) Color(0xFFFFB74D) else Color(0xFF81C784), fontSize = 12.sp) }
    Spacer(Modifier.height(12.dp))
    Text(if (en) "Cloud server connection" else "اتصال به سرور ابری", color = Color.White, fontWeight = FontWeight.Bold)
    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it; status = null },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(if (en) "Server URL (HTTPS)" else "آدرس سرور (HTTPS)") },
        placeholder = { Text("https://your-domain.example") })
    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it; status = null },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        label = { Text(if (en) "Admin API key" else "کلید مدیریتی API") })
    Text(if (en) "The key is encrypted with Android Keystore and is never displayed again after saving." else "کلید با Android Keystore رمزگذاری می‌شود و پس از ذخیره دوباره نمایش داده نمی‌شود.",
        color = Muted, fontSize = 11.sp)
    Button(enabled = !busy && baseUrl.startsWith("https://") && apiKey.isNotBlank(),
        onClick = {
            busy = true; status = null; remoteCount = -1
            try { ServerConfigVault.save(context, baseUrl, apiKey) }
            catch (e: Exception) { busy = false; status = e.message ?: "Invalid configuration"; return@Button }
            apiKey = ""
            Thread {
                try {
                    val connected = ServerApiClient.health(ServerConfigVault.baseUrl(context))
                    if (!connected) throw IllegalStateException("Server health check failed.")
                    val count = ServerApiClient.listBots(context).size
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        remoteCount = count; status = if (en) "Connected. Remote bots: $count" else "اتصال برقرار شد؛ تعداد ربات‌های سرور: $count"
                        busy = false
                    }
                } catch (e: Exception) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        status = e.message ?: (if (en) "Connection failed." else "اتصال ناموفق بود.")
                        busy = false
                    }
                }
            }.start()
        }, modifier = Modifier.fillMaxWidth()) {
        if (busy) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        else Text(if (en) "Save securely & connect" else "ذخیره امن و اتصال")
    }
    if (ServerConfigVault.baseUrl(context).isNotBlank()) {
        OutlinedButton(onClick = {
            ServerConfigVault.clear(context); baseUrl = ""; apiKey = ""; status = if (en) "Server credentials cleared." else "اطلاعات اتصال پاک شد."; remoteCount = -1
        }, modifier = Modifier.fillMaxWidth()) { Text(if (en) "Forget server credentials" else "پاک‌کردن اطلاعات سرور") }
    }
    if (ServerConfigVault.baseUrl(context).isNotBlank() && localBots.isNotEmpty()) {
        OutlinedButton(enabled = !busy, onClick = {
            busy = true; status = null
            Thread {
                try {
                    val prefs = context.getSharedPreferences("server_bot_links", android.content.Context.MODE_PRIVATE)
                    val linked = org.json.JSONObject(prefs.getString("links", "{}") ?: "{}")
                    var added = 0
                    localBots.forEach { bot ->
                        val key = bot.username.removePrefix("@").lowercase()
                        if (!linked.has(key)) {
                            if (loadActivePollingBots(context).contains(key)) {
                                val stop = android.content.Intent(context, TelegramPollingService::class.java)
                                    .setAction(TelegramPollingService.ACTION_STOP)
                                    .putExtra(TelegramPollingService.EXTRA_BOT_USERNAME, bot.username)
                                context.startService(stop)
                            }
                            val token = BotTokenVault.read(context, bot.username)
                                ?: throw IllegalStateException("Missing encrypted token for ${bot.username}")
                            val remote = ServerApiClient.registerBot(context, token)
                            linked.put(key, remote.id)
                            prefs.edit().putString("links", linked.toString()).apply()
                            added++
                        }
                    }
                    val total = ServerApiClient.listBots(context).size
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        remoteCount = total
                        status = if (en) "Registered $added bot(s). Server total: $total" else "$added ربات ثبت شد؛ مجموع ربات‌های سرور: $total"
                        busy = false
                    }
                } catch (e: Exception) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        status = e.message ?: (if (en) "Bot registration failed." else "ثبت ربات ناموفق بود.")
                        busy = false
                    }
                }
            }.start()
        }, modifier = Modifier.fillMaxWidth()) {
            Text(if (en) "Register local bots on server" else "ثبت ربات‌های محلی روی سرور")
        }
    }
    if (ServerConfigVault.baseUrl(context).isNotBlank() && localBots.isNotEmpty()) {
        OutlinedButton(enabled = !busy, onClick = {
            busy = true; status = null
            Thread {
                try {
                    val prefs = context.getSharedPreferences("server_bot_links", android.content.Context.MODE_PRIVATE)
                    val linked = org.json.JSONObject(prefs.getString("links", "{}") ?: "{}")
                    var synced = 0
                    localBots.forEach { bot ->
                        val blocks = loadFlowBlocks(context, bot.username)
                        val key = bot.username.removePrefix("@").lowercase()
                        val remoteId = linked.optString(key, "")
                        if (remoteId.isNotBlank()) {
                            if (loadActivePollingBots(context).contains(key)) {
                                val stop = android.content.Intent(context, TelegramPollingService::class.java)
                                    .setAction(TelegramPollingService.ACTION_STOP)
                                    .putExtra(TelegramPollingService.EXTRA_BOT_USERNAME, bot.username)
                                context.startService(stop)
                            }
                            ServerApiClient.syncVisualFlow(context, remoteId, blocks)
                            synced++
                        }
                    }
                    val total = ServerApiClient.listBots(context).size
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        status = if (en) "Workflow synced for $synced linked bot(s). Server total: $total" else "گردش‌کار برای $synced ربات متصل همگام شد؛ مجموع سرور: $total"
                        remoteCount = total
                        busy = false
                    }
                } catch (e: Exception) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        status = e.message ?: (if (en) "Workflow sync failed." else "همگام‌سازی گردش‌کار ناموفق بود.")
                        busy = false
                    }
                }
            }.start()
        }, modifier = Modifier.fillMaxWidth()) {
            Text(if (en) "Sync visual workflow to server" else "همگام‌سازی گردش‌کار بصری با سرور")
        }
    }
    status?.let { Text(it, color = if (remoteCount >= 0) Color(0xFF81C784) else Color(0xFFFF8A80), fontSize = 12.sp) }
    InfoCard(if (en) "Security" else "امنیت", if (en) "Bot tokens are encrypted with Android Keystore. Server admin key is also encrypted locally." else "توکن ربات‌ها و کلید مدیریتی سرور با Android Keystore رمزگذاری می‌شوند.")
    InfoCard(if (en) "Server mode limitation" else "محدودیت نسخه سرور", if (en) "The current server uses one shared administrator key. Do not expose it to untrusted users; production needs per-user authentication." else "نسخه فعلی سرور از یک کلید مدیریتی مشترک استفاده می‌کند؛ آن را در اختیار کاربران غیرقابل‌اعتماد قرار ندهید. نسخه نهایی به احراز هویت جداگانه هر کاربر نیاز دارد.")
    InfoCard(if (en) "About" else "درباره برنامه", "Telegram Bot Studio · 0.1.0")
}
@Composable private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.background(Panel, RoundedCornerShape(16.dp)).padding(16.dp)) {
        Text(label, color = Muted, fontSize = 12.sp); Spacer(Modifier.height(8.dp))
        Text(value, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
    }
}
@Composable private fun ActionCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).background(Panel, RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Accent, modifier = Modifier.size(28.dp)); Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) { Text(title, color = Color.White, fontWeight = FontWeight.Bold); Text(subtitle, color = Muted, fontSize = 12.sp) }
        Icon(Icons.Default.ChevronRight, null, tint = Muted)
    }
}
@Composable private fun InfoCard(title: String, body: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).background(Panel, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold); Spacer(Modifier.height(4.dp)); Text(body, color = Muted, fontSize = 12.sp)
    }
}
@Composable private fun FlowNode(number: String, title: String, type: String, color: Color) {
    Row(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(color, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) { Text(number, color = Color.White, fontWeight = FontWeight.Bold) }
        Spacer(Modifier.width(12.dp)); Column(Modifier.weight(1f)) { Text(title, color = Color.White, fontWeight = FontWeight.Bold); Text(type, color = Muted, fontSize = 11.sp) }
        Icon(Icons.Default.DragIndicator, null, tint = Muted)
    }
}
