package com.telegrambotstudio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.UnknownHostException
import java.net.SocketTimeoutException
import java.net.ConnectException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class TelegramBotIdentity(val firstName: String, val username: String)

data class TelegramWebhookInfo(val active: Boolean, val host: String, val pendingUpdates: Int)

data class TelegramIncomingMessage(
    val updateId: Long,
    val chatId: String,
    val text: String,
    val username: String,
    val firstName: String = "",
    val lastName: String = "",
    val languageCode: String = "",
    val chatType: String = "",
    val chatTitle: String = "",
    val userId: String = "",
    val callbackQueryId: String = ""
)

object BotTokenVault {
    private const val PREFS = "secure_bot_tokens"
    private const val KEYSTORE = "AndroidKeyStore"

    fun save(context: Context, botUsername: String, token: String) {
        require(token.isNotBlank()) { "Token is empty." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(aliasFor(botUsername)))
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        val encoded = Base64.encodeToString(packed, Base64.NO_WRAP)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(normalize(botUsername), encoded).apply()
    }

    fun read(context: Context, botUsername: String): String? {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(normalize(botUsername), null) ?: return null
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 12) { "Encrypted token data is invalid." }
        val iv = packed.copyOfRange(0, 12)
        val encrypted = packed.copyOfRange(12, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(aliasFor(botUsername)), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    fun delete(context: Context, botUsername: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(normalize(botUsername)).apply()
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val alias = aliasFor(botUsername)
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    private fun normalize(value: String) = value.trim().removePrefix("@").lowercase()

    private fun aliasFor(username: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normalize(username).toByteArray(Charsets.UTF_8))
        return "telegram_bot_" + digest.joinToString("") { "%02x".format(it) }
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}

object TelegramBotApi {
    @Volatile private var httpClient: okhttp3.OkHttpClient? = null

    /** Apply an optional HTTP or SOCKS proxy to Telegram API traffic only. */
    @Synchronized
    fun configureProxy(type: String, host: String, port: Int) {
        val normalized = type.trim().uppercase()
        val proxy = if (host.isBlank()) null else {
            require(normalized == "HTTP" || normalized == "SOCKS") { "Proxy type must be HTTP or SOCKS." }
            require(port in 1..65535) { "Proxy port must be between 1 and 65535." }
            java.net.Proxy(
                if (normalized == "SOCKS") java.net.Proxy.Type.SOCKS else java.net.Proxy.Type.HTTP,
                java.net.InetSocketAddress(host.trim(), port)
            )
        }
        httpClient = buildClient(proxy)
    }

    private fun buildClient(proxy: java.net.Proxy? = null): okhttp3.OkHttpClient =
        okhttp3.OkHttpClient.Builder()
            .proxy(proxy)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname.equals("api.telegram.org", ignoreCase = true)) {
                        TelegramDnsResolver.resolve()
                    } else {
                        okhttp3.Dns.SYSTEM.lookup(hostname)
                    }
            })
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()

    private fun client(): okhttp3.OkHttpClient =
        httpClient ?: synchronized(this) {
            httpClient ?: buildClient().also { httpClient = it }
        }

    /** Sends a selected phone file using Telegram's native photo/video methods when supported. */
    fun sendMedia(context: Context, token: String, chatId: String, uri: android.net.Uri, caption: String = "") {
        require(chatId.isNotBlank()) { "Chat ID is required." }
        val resolver = context.contentResolver
        val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        } ?: "upload"
        val mime = (resolver.getType(uri) ?: "application/octet-stream").lowercase()
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= 50 * 1024 * 1024) { "File exceeds Telegram's 50 MB upload limit." }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } ?: throw IllegalStateException("Could not read the selected file.")
        // Telegram sendPhoto has a smaller upload limit; larger images are sent as documents.
        val method: String
        val field: String
        when {
            mime == "image/jpeg" && bytes.size <= 10 * 1024 * 1024 -> {
                method = "sendPhoto"; field = "photo"
            }
            mime == "video/mp4" -> {
                method = "sendVideo"; field = "video"
            }
            else -> {
                method = "sendDocument"; field = "document"
            }
        }
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId)
            .addFormDataPart("caption", caption.take(1024))
            .addFormDataPart(field, name, bytes.toRequestBody(mime.toMediaType()))
            .build()
        val request = okhttp3.Request.Builder()
            .url("https://api.telegram.org/bot$token/$method")
            .post(body).build()
        client().newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = try { JSONObject(raw) } catch (_: Exception) {
                throw IllegalStateException("Telegram returned an unreadable upload response (HTTP ${response.code}).")
            }
            if (!response.isSuccessful || !json.optBoolean("ok", false)) {
                throw IllegalStateException(json.optString("description", "Telegram media upload failed."))
            }
        }
    }

    /** Sends a persisted workflow attachment from app-private storage. */
    fun sendLocalFile(token: String, chatId: String, path: String, caption: String = "", replyMarkupJson: String? = null) {
        require(chatId.isNotBlank()) { "Chat ID is required." }
        val file = java.io.File(path)
        require(file.isFile && file.canRead()) { "Workflow attachment is missing. Re-select it in the workflow editor." }
        require(file.length() in 1..(50L * 1024L * 1024L)) { "Workflow attachment must be between 1 byte and 50 MB." }
        val mime = java.net.URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream"
        val method: String
        val field: String
        when {
            mime.startsWith("image/") && mime == "image/jpeg" && file.length() <= 10L * 1024L * 1024L -> {
                method = "sendPhoto"; field = "photo"
            }
            mime == "video/mp4" -> {
                method = "sendVideo"; field = "video"
            }
            else -> {
                method = "sendDocument"; field = "document"
            }
        }
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId)
            .addFormDataPart("caption", caption.take(1024))
            .apply { if (!replyMarkupJson.isNullOrBlank()) addFormDataPart("reply_markup", replyMarkupJson) }
            .addFormDataPart(field, file.name, file.asRequestBody(mime.toMediaType()))
            .build()
        val request = okhttp3.Request.Builder()
            .url("https://api.telegram.org/bot$token/$method")
            .post(body).build()
        client().newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = try { JSONObject(raw) } catch (_: Exception) {
                throw IllegalStateException("Telegram returned an unreadable attachment response (HTTP ${response.code}).")
            }
            if (!response.isSuccessful || !json.optBoolean("ok", false)) {
                throw IllegalStateException(json.optString("description", "Telegram workflow attachment failed."))
            }
        }
    }

    /** Backward-compatible alias for document upload callers. */
    fun sendDocument(context: Context, token: String, chatId: String, uri: android.net.Uri, caption: String = "") =
        sendMedia(context, token, chatId, uri, caption)

    /** Read webhook status without changing or deleting the configured webhook. */
    fun getWebhookInfo(token: String): TelegramWebhookInfo {
        val result = request(token, "getWebhookInfo", JSONObject())
        val info = result.getJSONObject("result")
        val url = info.optString("url")
        val host = try {
            if (url.isBlank()) "" else java.net.URI(url).host.orEmpty()
        } catch (_: Exception) { "" }
        return TelegramWebhookInfo(
            active = url.isNotBlank(),
            host = host,
            pendingUpdates = info.optInt("pending_update_count", 0).coerceAtLeast(0)
        )
    }

    fun getMe(token: String): TelegramBotIdentity {
        val result = request(token, "getMe", JSONObject())
        val user = result.getJSONObject("result")
        val username = user.optString("username")
        if (username.isBlank()) throw IllegalStateException("Telegram did not return a bot username.")
        return TelegramBotIdentity(user.optString("first_name", "Telegram Bot"), username)
    }

    fun sendMessage(token: String, chatId: String, text: String, replyMarkupJson: String? = null): String {
        require(chatId.isNotBlank()) { "Chat ID is required." }
        require(text.isNotBlank()) { "Message text is empty." }
        val body = JSONObject().put("chat_id", chatId).put("text", text)
        if (!replyMarkupJson.isNullOrBlank()) body.put("reply_markup", JSONObject(replyMarkupJson))
        val result = request(token, "sendMessage", body)
        return result.getJSONObject("result").optString("message_id")
    }

    fun answerCallbackQuery(token: String, callbackQueryId: String, text: String = "") {
        if (callbackQueryId.isBlank()) return
        val body = JSONObject().put("callback_query_id", callbackQueryId)
        if (text.isNotBlank()) body.put("text", text.take(180))
        request(token, "answerCallbackQuery", body)
    }

    fun getUpdates(token: String, offset: Long, timeoutSeconds: Int = 10): List<TelegramIncomingMessage> {
        val body = JSONObject().put("offset", offset)
            .put("timeout", timeoutSeconds.coerceIn(0, 20))
            .put("allowed_updates", org.json.JSONArray().put("message").put("callback_query"))
        val result = request(token, "getUpdates", body)
        val updates = result.getJSONArray("result")
        return (0 until updates.length()).mapNotNull { index ->
            val update = updates.getJSONObject(index)
            val callback = update.optJSONObject("callback_query")
            val message = callback?.optJSONObject("message") ?: update.optJSONObject("message")
                ?: return@mapNotNull null
            val chat = message.optJSONObject("chat") ?: return@mapNotNull null
            val from = callback?.optJSONObject("from") ?: message.optJSONObject("from")
            // Keep non-text message updates so the polling service can advance the offset.
            // Dropping them here would replay the same update forever and block later messages.
            val text = callback?.optString("data").orEmpty().ifBlank { message.optString("text") }
            TelegramIncomingMessage(
                update.optLong("update_id", 0L), chat.optLong("id").toString(), text,
                from?.optString("username").orEmpty(),
                from?.optString("first_name").orEmpty(),
                from?.optString("last_name").orEmpty(),
                from?.optString("language_code").orEmpty(),
                chat.optString("type"),
                chat.optString("title"),
                from?.optLong("id", 0L)?.takeIf { it > 0L }?.toString().orEmpty(),
                callback?.optString("id").orEmpty()
            )
        }
    }

    private fun request(token: String, method: String, body: JSONObject): JSONObject {
        require(token.isNotBlank()) { "Bot token is empty." }
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = okhttp3.Request.Builder()
            .url("https://api.telegram.org/bot$token/$method")
            .post(body.toString().toRequestBody(mediaType))
            .build()
        try {
            client().newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val json = try { JSONObject(raw) } catch (_: Exception) {
                    throw IllegalStateException("Telegram returned an unreadable response (HTTP ${response.code}).")
                }
                if (!response.isSuccessful || !json.optBoolean("ok", false)) {
                    throw IllegalStateException(json.optString("description", "Telegram request failed."))
                }
                return json
            }
        } catch (error: java.net.UnknownHostException) {
            throw IllegalStateException(
                "DNS could not find a safe public address for api.telegram.org. System DNS and secure DNS fallbacks failed. / " +
                    "هیچ نشانی عمومی و امنی برای سرور تلگرام از DNS سیستم یا DNS امن دریافت نشد.",
                error
            )
        } catch (error: java.net.SocketTimeoutException) {
            throw IllegalStateException(
                "Connection to Telegram timed out. Check network access or VPN/proxy routing. / " +
                    "اتصال به تلگرام بیش از حد طول کشید؛ دسترسی شبکه یا مسیر VPN/پراکسی را بررسی کنید.",
                error
            )
        } catch (error: java.io.IOException) {
            throw IllegalStateException(
                "Could not establish a secure HTTPS connection to Telegram. Check network access, DNS and VPN/proxy routing. / " +
                    "اتصال امن HTTPS به تلگرام برقرار نشد؛ شبکه، DNS و مسیر VPN/پراکسی را بررسی کنید.",
                error
            )
        }
    }
}

/**
 * Resolves Telegram through the Android resolver first, then uses independent
 * DNS-over-HTTPS providers if the system only returns non-public addresses.
 * OkHttp keeps api.telegram.org as the URL host, so TLS SNI and certificate
 * verification still use the real Telegram hostname when connecting to an IP.
 */
internal object TelegramDnsResolver {
    private const val HOST = "api.telegram.org"

    fun resolve(): List<InetAddress> {
        val systemAddresses = try {
            InetAddress.getAllByName(HOST).toList()
        } catch (_: Exception) {
            emptyList()
        }
        val safeSystem = systemAddresses.filter(TelegramDnsPolicy::isPublicInternetAddress).distinct()
        if (safeSystem.isNotEmpty()) return safeSystem

        val secureAddresses = linkedSetOf<InetAddress>()
        listOf(
            "https://dns.google/resolve?name=$HOST&type=A",
            "https://dns.google/resolve?name=$HOST&type=AAAA",
            "https://cloudflare-dns.com/dns-query?name=$HOST&type=A",
            "https://cloudflare-dns.com/dns-query?name=$HOST&type=AAAA"
        ).forEach { endpoint ->
            try {
                val connection = (URL(endpoint).openConnection() as HttpURLConnection)
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.setRequestProperty("Accept", "application/dns-json")
                try {
                    val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val dnsResponse = JSONObject(raw)
                    if (dnsResponse.optInt("Status", -1) != 0) return@forEach
                    val answers = dnsResponse.optJSONArray("Answer") ?: return@forEach
                    val records = (0 until answers.length()).mapNotNull { answers.optJSONObject(it) }
                    // DNS providers may return a CNAME chain before the final A/AAAA record.
                    // Follow only names linked from api.telegram.org, with a strict hop limit.
                    val trustedNames = linkedSetOf(HOST)
                    repeat(8) {
                        var changed = false
                        records.forEach { answer ->
                            val owner = answer.optString("name").trimEnd('.').lowercase()
                            if (answer.optInt("type", -1) == 5 && owner in trustedNames) {
                                val target = answer.optString("data").trim().trimEnd('.').lowercase()
                                if (target.isNotBlank() && trustedNames.add(target)) changed = true
                            }
                        }
                        if (!changed) return@repeat
                    }
                    records.forEach { answer ->
                        val answerName = answer.optString("name").trimEnd('.').lowercase()
                        val answerType = answer.optInt("type", -1)
                        if (answerName !in trustedNames || (answerType != 1 && answerType != 28)) return@forEach
                        val value = answer.optString("data").trim()
                        val isIpLiteral = value.matches(Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) || value.contains(":")
                        if (!isIpLiteral) return@forEach
                        val address = try { InetAddress.getByName(value) } catch (_: Exception) { null }
                        if (address != null && TelegramDnsPolicy.isPublicInternetAddress(address)) {
                            secureAddresses.add(address)
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) {
                // Try the next independent DoH endpoint; never trust an unsafe answer.
            }
        }
        if (secureAddresses.isNotEmpty()) return secureAddresses.toList()

        val observed = systemAddresses.firstOrNull()?.hostAddress
        if (observed != null) {
            throw IllegalStateException(
                "Unsafe DNS result: api.telegram.org resolved to non-public IP $observed, and secure DNS fallback did not return a public address. " +
                    "Check device DNS/VPN/proxy or try a network that permits DNS-over-HTTPS."
            )
        }
        throw java.net.UnknownHostException("No public DNS answer for api.telegram.org.")
    }
}

internal object TelegramDnsPolicy {
    fun isPublicInternetAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address.map { it.toInt() and 0xff }
        if (bytes.size == 4) {
            val a = bytes[0]; val b = bytes[1]; val c = bytes[2]
            if (a == 0 || a == 10 || a == 127 || a >= 224) return false
            if (a == 100 && b in 64..127) return false // Shared address space (100.64.0.0/10)
            if (a == 169 && b == 254) return false
            if (a == 172 && b in 16..31) return false
            if (a == 192 && b == 168) return false
            if (a == 192 && b == 0) return false // IETF protocol assignments and documentation
            if (a == 192 && b == 88 && c == 99) return false // Deprecated 6to4 relay anycast
            if (a == 198 && (b == 18 || b == 19)) return false
            if (a == 198 && b == 51 && c == 100) return false
            if (a == 203 && b == 0 && c == 113) return false
        } else if (bytes.size == 16) {
            // Accept only global-unicast 2000::/3; reject ULA, link-local,
            // multicast, documentation, benchmarking and other special ranges.
            if ((bytes[0] and 0xe0) != 0x20) return false
            if (bytes[0] == 0x20 && bytes[1] == 0x01) {
                if (bytes[2] == 0x0d && bytes[3] == 0xb8) return false // 2001:db8::/32 documentation
                if (bytes[2] == 0x00 && bytes[3] == 0x02 && bytes[4] == 0x00) return false // 2001:2::/48 benchmarking
                if (bytes[2] == 0x00 && (bytes[3] and 0xf0) == 0x10) return false // 2001:10::/28 ORCHID
                if (bytes[2] == 0x00 && (bytes[3] and 0xf0) == 0x20) return false // 2001:20::/28 ORCHIDv2
            }
        }
        return true
    }
}
