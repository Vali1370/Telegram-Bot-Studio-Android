package com.telegrambotstudio

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.concurrent.atomic.AtomicBoolean

private val Navy = Color(0xFF101827)
private val Panel = Color(0xFF1B2738)
private val Accent = Color(0xFF6C63FF)
private val Muted = Color(0xFF9AA8BA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { BotStudioApp() }
    }
}
private data class Bot(val name: String, val username: String)
private data class ChatContact(val botUsername: String, val chatId: String, val username: String, val lastMessage: String)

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

private fun loadFlowBlocks(context: android.content.Context): List<FlowBlock> = try {
    val raw = context.getSharedPreferences("bot_studio_flows", android.content.Context.MODE_PRIVATE)
        .getString("blocks", "[]") ?: "[]"
    val array = org.json.JSONArray(raw)
    (0 until array.length()).map { i ->
        val item = array.getJSONObject(i)
        FlowBlock(item.getLong("id"), item.getString("kind"), item.getString("title"), item.getString("detail"))
    }
} catch (_: Exception) { emptyList() }

@Composable
private fun BotStudioApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var isEnglish by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    var selectedBot by remember { mutableStateOf<Bot?>(null) }
    var showSendMessage by remember { mutableStateOf(false) }
    var chatId by remember { mutableStateOf("") }
    var outgoingMessage by remember { mutableStateOf("") }
    var sendingMessage by remember { mutableStateOf(false) }
    var sendStatus by remember { mutableStateOf<String?>(null) }
    var polling by remember { mutableStateOf(false) }
    var pollStatus by remember { mutableStateOf<String?>(null) }
    val pollRunning = remember { AtomicBoolean(false) }
    var botName by remember { mutableStateOf("") }
    var botUser by remember { mutableStateOf("") }
    var botToken by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var connectionMessage by remember { mutableStateOf<String?>(null) }
    var bots by remember { mutableStateOf(loadSavedBots(context)) }
    var recentChats by remember { mutableStateOf(loadRecentChats(context)) }
    LaunchedEffect(bots) { saveBots(context, bots) }
    val nav = if (isEnglish) listOf("Home", "Bots", "Flow Builder", "Settings") else listOf("خانه", "ربات‌ها", "طراحی ربات", "تنظیمات")
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Navy, surface = Panel)) {
        Scaffold(containerColor = Navy, bottomBar = {
            NavigationBar(containerColor = Panel) {
                val icons = listOf(Icons.Default.Home, Icons.Default.SmartToy, Icons.Default.AccountTree, Icons.Default.Settings)
                nav.forEachIndexed { index, label ->
                    NavigationBarItem(selected = selectedTab == index, onClick = { selectedTab = index },
                        icon = { Icon(icons[index], contentDescription = label) }, label = { Text(label, fontSize = 10.sp) })
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("TELEGRAM", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text(if (isEnglish) "Bot Studio" else "ربات‌ساز تلگرام", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = { isEnglish = !isEnglish }) { Text(if (isEnglish) "فارسی" else "English", color = Color.White) }
                }
                when (selectedTab) {
                    0 -> HomeScreen(isEnglish, bots.size, { showAdd = true }, { selectedTab = 2 })
                    1 -> BotsScreen(isEnglish, bots, { showAdd = true }) { bot ->
                        selectedBot = bot
                        chatId = ""
                        outgoingMessage = ""
                        sendStatus = null
                        pollStatus = null
                        showSendMessage = true
                    }
                    2 -> FlowScreen(isEnglish)
                    else -> SettingsScreen(isEnglish)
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
        if (showSendMessage && selectedBot != null) {
            AlertDialog(
                onDismissRequest = { if (!sendingMessage) { pollRunning.set(false); polling = false; showSendMessage = false } },
                title = { Text(if (isEnglish) "Send a test message" else "ارسال پیام آزمایشی") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedBot!!.username, color = Muted, fontSize = 12.sp)
                        OutlinedTextField(chatId, { chatId = it }, label = { Text("Chat ID") }, singleLine = true)
                        OutlinedTextField(outgoingMessage, { outgoingMessage = it }, label = { Text(if (isEnglish) "Message" else "متن پیام") }, minLines = 2)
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
                            if (pollRunning.get()) {
                                pollRunning.set(false)
                                polling = false
                            } else {
                                val bot = selectedBot ?: return@OutlinedButton
                                pollRunning.set(true)
                                polling = true
                                pollStatus = if (isEnglish) "Listening for messages..." else "در انتظار پیام..."
                                Thread {
                                    try {
                                        val token = BotTokenVault.read(context, bot.username)
                                            ?: throw IllegalStateException("Stored token not found. Add this bot again.")
                                        var offset = 0L
                                        while (pollRunning.get()) {
                                            val updates = TelegramBotApi.getUpdates(token, offset, 10)
                                            for (update in updates) {
                                                offset = maxOf(offset, update.updateId + 1L)
                                                val flow = FlowEngine.execute(update.text, update.username, loadFlowBlocks(context))
                                                val reply = flow.reply
                                                if (!reply.isNullOrBlank()) TelegramBotApi.sendMessage(token, update.chatId, reply)
                                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                    val contact = ChatContact(bot.username, update.chatId, update.username, update.text.take(120))
                                                    recentChats = (listOf(contact) + recentChats.filterNot {
                                                        it.botUsername.equals(bot.username, true) && it.chatId == update.chatId
                                                    }).take(100)
                                                    saveRecentChats(context, recentChats)
                                                    pollStatus = if (!reply.isNullOrBlank()) {
                                                        if (isEnglish) "Message received; automatic reply sent." else "پیام دریافت شد؛ پاسخ خودکار ارسال شد."
                                                    } else {
                                                        if (isEnglish) "Message received; no workflow reply." else "پیام دریافت شد؛ گردش کار پاسخی نداشت."
                                                    }
                                                }
                                            }
                                        }
                                    } catch (error: Exception) {
                                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                                            pollStatus = error.message ?: "Telegram polling failed."
                                        }
                                    } finally {
                                        pollRunning.set(false)
                                        android.os.Handler(android.os.Looper.getMainLooper()).post { polling = false }
                                    }
                                }.start()
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(if (polling) Icons.Default.Stop else Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(if (polling) (if (isEnglish) "Stop receiving" else "توقف دریافت") else (if (isEnglish) "Start receiving" else "شروع دریافت"))
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = !sendingMessage && chatId.isNotBlank() && outgoingMessage.isNotBlank(), onClick = {
                        val bot = selectedBot ?: return@TextButton
                        sendingMessage = true
                        sendStatus = null
                        Thread {
                            try {
                                val token = BotTokenVault.read(context, bot.username)
                                    ?: throw IllegalStateException("Stored token not found. Remove and add this bot again.")
                                TelegramBotApi.sendMessage(token, chatId.trim(), outgoingMessage)
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    sendingMessage = false
                                    sendStatus = if (isEnglish) "✓ Message sent." else "✓ پیام با موفقیت ارسال شد."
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
                dismissButton = { TextButton(enabled = !sendingMessage, onClick = { pollRunning.set(false); polling = false; showSendMessage = false }) { Text(if (isEnglish) "Close" else "بستن") } },
                containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
            )
        }
    }
}
@Composable private fun HomeScreen(en: Boolean, count: Int, add: () -> Unit, builder: () -> Unit) {
    Text(if (en) "Your automation workspace" else "فضای مدیریت و اتوماسیون شما", color = Muted)
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatCard(if (en) "Your bots" else "ربات‌های شما", count.toString(), Modifier.weight(1f))
        StatCard(if (en) "Runtime" else "وضعیت اجرا", if (en) "Ready" else "آماده‌سازی", Modifier.weight(1f))
    }
    Spacer(Modifier.height(20.dp))
    Text(if (en) "Quick actions" else "دسترسی سریع", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    ActionCard(Icons.Default.Add, if (en) "Create a bot" else "ساخت ربات جدید", if (en) "Add and configure a Telegram bot" else "افزودن و پیکربندی ربات تلگرام", add)
    ActionCard(Icons.Default.AccountTree, if (en) "Visual flow builder" else "طراحی بصری مکالمه", if (en) "Build conversations with connected blocks" else "ساخت مکالمه با بلوک‌های متصل", builder)
    Spacer(Modifier.height(12.dp))
    InfoCard(if (en) "On-device execution" else "اجرای محلی", if (en) "Runs while Android allows the background service." else "تا زمانی که اندروید اجازه اجرای سرویس پس‌زمینه را بدهد فعال می‌ماند.")
    InfoCard(if (en) "Server execution" else "اجرای سروری", if (en) "Designed for always-on webhook or polling deployment." else "برای اجرای دائمی با وب‌هوک یا پولینگ روی سرور طراحی می‌شود.")
}
@Composable private fun BotsScreen(en: Boolean, bots: List<Bot>, add: () -> Unit, openBot: (Bot) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (en) "Manage bots" else "مدیریت ربات‌ها", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Button(onClick = add) { Icon(Icons.Default.Add, null); Text(if (en) "Add" else "افزودن") }
    }
    Spacer(Modifier.height(12.dp))
    if (bots.isEmpty()) InfoCard(if (en) "No bots yet" else "هنوز رباتی اضافه نشده", if (en) "Create your first bot." else "اولین ربات خود را بسازید.")
    bots.forEach { bot ->
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).background(Panel, RoundedCornerShape(16.dp)).clickable { openBot(bot) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.SmartToy, null, tint = Accent, modifier = Modifier.size(28.dp)); Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(bot.name, color = Color.White, fontWeight = FontWeight.Bold); Text(bot.username, color = Muted, fontSize = 12.sp) }
            Icon(Icons.Default.Send, contentDescription = if (en) "Send message" else "ارسال پیام", tint = Accent, modifier = Modifier.size(18.dp))
        }
    }
}
@Composable private fun FlowScreen(en: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("bot_studio_flows", android.content.Context.MODE_PRIVATE) }
    val defaults = listOf(
        FlowBlock(1L, "trigger", if (en) "Incoming message" else "دریافت پیام", if (en) "Starts when a user sends a message" else "با دریافت پیام از کاربر آغاز می‌شود"),
        FlowBlock(2L, "condition", if (en) "Check condition" else "بررسی شرط", if (en) "Evaluate message text or variables" else "متن پیام یا متغیرها را بررسی می‌کند"),
        FlowBlock(3L, "reply", if (en) "Send a reply" else "ارسال پاسخ", if (en) "Send a text response to the user" else "یک پاسخ متنی برای کاربر می‌فرستد")
    )
    fun encode(blocks: List<FlowBlock>): String {
        val array = org.json.JSONArray()
        blocks.forEach { b ->
            array.put(org.json.JSONObject().put("id", b.id).put("kind", b.kind).put("title", b.title).put("detail", b.detail))
        }
        return array.toString()
    }
    fun decode(raw: String): List<FlowBlock> = try {
        val array = org.json.JSONArray(raw)
        (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            FlowBlock(item.getLong("id"), item.getString("kind"), item.getString("title"), item.getString("detail"))
        }
    } catch (_: Exception) { defaults }
    var blocks by remember { mutableStateOf(decode(prefs.getString("blocks", "")?.takeIf { it.isNotBlank() } ?: encode(defaults))) }
    var editing by remember { mutableStateOf<FlowBlock?>(null) }
    var nextId by remember { mutableLongStateOf((blocks.maxOfOrNull { it.id } ?: 0L) + 1L) }
    var previewMessage by remember { mutableStateOf("hello") }
    var previewResult by remember { mutableStateOf<String?>(null) }
    fun save(updated: List<FlowBlock>) {
        blocks = updated
        prefs.edit().putString("blocks", encode(updated)).apply()
    }
    Column(Modifier.fillMaxSize()) {
        Text(if (en) "Conversation flow" else "جریان مکالمه ربات", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(if (en) "Create and edit your bot's steps" else "مراحل مکالمه ربات را بسازید و ویرایش کنید", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(
                Triple("trigger", if (en) "+ Trigger" else "+ شروع", Accent),
                Triple("condition", if (en) "+ Condition" else "+ شرط", Color(0xFF13A88A)),
                Triple("reply", if (en) "+ Reply" else "+ پاسخ", Color(0xFFE6A23C))
            ).forEach { (kind, label, _) ->
                OutlinedButton(onClick = {
                    val title = when (kind) {
                        "trigger" -> if (en) "Incoming message" else "دریافت پیام"
                        "condition" -> if (en) "Check condition" else "بررسی شرط"
                        else -> if (en) "Send a reply" else "ارسال پاسخ"
                    }
                    val detail = when (kind) {
                        "trigger" -> if (en) "Starts when a user sends a message" else "با دریافت پیام از کاربر آغاز می‌شود"
                        "condition" -> if (en) "Evaluate message text or variables" else "متن پیام یا متغیرها را بررسی می‌کند"
                        else -> if (en) "Send a text response to the user" else "یک پاسخ متنی برای کاربر می‌فرستد"
                    }
                    save(blocks + FlowBlock(nextId++, kind, title, detail))
                }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                    Text(label, fontSize = 11.sp, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (blocks.isEmpty()) {
            InfoCard(if (en) "Empty workflow" else "گردش کار خالی است", if (en) "Add a trigger, condition or reply block." else "یک بلوک شروع، شرط یا پاسخ اضافه کنید.")
        }
        blocks.forEachIndexed { index, block ->
            val tint = when (block.kind) { "trigger" -> Accent; "condition" -> Color(0xFF13A88A); else -> Color(0xFFE6A23C) }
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
            val result = FlowEngine.execute(previewMessage, "test_user", blocks)
            previewResult = buildString {
                append(if (result.success) (if (en) "Workflow completed" else "اجرای آزمایشی تمام شد") else (if (en) "Workflow error" else "خطای گردش کار"))
                result.reply?.let { append("\\n"); append(if (en) "Reply: " else "پاسخ: "); append(it) }
                result.error?.let { append("\\n"); append(it) }
                result.trace.forEach { append("\\n• "); append(it) }
                if (result.success && result.reply == null && result.error == null) append("\\n" + (if (en) "No reply was produced (a condition may not have matched)." else "پاسخی تولید نشد (ممکن است شرط برقرار نبوده باشد)."))
            }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text(if (en) "Run local test" else "اجرای آزمایشی")
        }
        previewResult?.let { resultText ->
            Text(resultText, color = Color(0xFFB8C7D9), fontSize = 12.sp, modifier = Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(12.dp)).padding(12.dp))
        }
        InfoCard(if (en) "Saved on this device" else "ذخیره‌شده روی دستگاه", if (en) "Workflow edits are saved locally. This preview runs the flow engine on-device; it does not yet connect to Telegram or send real messages." else "ویرایش‌ها محلی ذخیره می‌شوند. این پیش‌نمایش موتور گردش کار را روی گوشی اجرا می‌کند؛ هنوز به تلگرام وصل نمی‌شود و پیام واقعی نمی‌فرستد.")
    }
    editing?.let { current ->
        var title by remember(current.id) { mutableStateOf(current.title) }
        var detail by remember(current.id) { mutableStateOf(current.detail) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (en) "Edit block" else "ویرایش بلوک") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(if (en) "Title" else "عنوان") }, singleLine = true)
                    OutlinedTextField(value = detail, onValueChange = { detail = it }, label = { Text(if (en) "Description / message" else "توضیح / متن پیام") }, minLines = 2)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    save(blocks.map { if (it.id == current.id) it.copy(title = title, detail = detail) else it })
                    editing = null
                }) { Text(if (en) "Save" else "ذخیره") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(if (en) "Cancel" else "انصراف") } },
            containerColor = Panel, titleContentColor = Color.White, textContentColor = Color.White
        )
    }
}
@Composable private fun SettingsScreen(en: Boolean) {
    Text(if (en) "Settings" else "تنظیمات", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    InfoCard(if (en) "Language" else "زبان", if (en) "Persian / English — use the switch in the top bar." else "فارسی / انگلیسی — از کلید تغییر زبان بالای صفحه استفاده کنید.")
    InfoCard(if (en) "Security" else "امنیت", if (en) "Bot tokens are encrypted with Android Keystore. Bot names and usernames are stored locally." else "توکن ربات‌ها با Android Keystore رمزگذاری می‌شود؛ نام و شناسه ربات‌ها به‌صورت محلی ذخیره می‌شوند.")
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
