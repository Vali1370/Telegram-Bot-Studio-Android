package com.telegrambotstudio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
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
    val userId: String = ""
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
    fun getMe(token: String): TelegramBotIdentity {
        val result = request(token, "getMe", JSONObject())
        val user = result.getJSONObject("result")
        val username = user.optString("username")
        if (username.isBlank()) throw IllegalStateException("Telegram did not return a bot username.")
        return TelegramBotIdentity(user.optString("first_name", "Telegram Bot"), username)
    }

    fun sendMessage(token: String, chatId: String, text: String): String {
        require(chatId.isNotBlank()) { "Chat ID is required." }
        require(text.isNotBlank()) { "Message text is empty." }
        val body = JSONObject().put("chat_id", chatId).put("text", text)
        val result = request(token, "sendMessage", body)
        return result.getJSONObject("result").optString("message_id")
    }

    fun getUpdates(token: String, offset: Long, timeoutSeconds: Int = 10): List<TelegramIncomingMessage> {
        val body = JSONObject().put("offset", offset)
            .put("timeout", timeoutSeconds.coerceIn(0, 20))
            .put("allowed_updates", org.json.JSONArray().put("message"))
        val result = request(token, "getUpdates", body)
        val updates = result.getJSONArray("result")
        return (0 until updates.length()).mapNotNull { index ->
            val update = updates.getJSONObject(index)
            val message = update.optJSONObject("message") ?: return@mapNotNull null
            val text = message.optString("text")
            val chat = message.optJSONObject("chat") ?: return@mapNotNull null
            if (text.isBlank()) return@mapNotNull null
            val from = message.optJSONObject("from")
            TelegramIncomingMessage(
                update.optLong("update_id", 0L), chat.optLong("id").toString(), text,
                from?.optString("username").orEmpty(),
                from?.optString("first_name").orEmpty(),
                from?.optString("last_name").orEmpty(),
                from?.optString("language_code").orEmpty(),
                chat.optString("type"),
                chat.optString("title"),
                from?.optLong("id", 0L)?.takeIf { it > 0L }?.toString().orEmpty()
            )
        }
    }

    private fun request(token: String, method: String, body: JSONObject): JSONObject {
        require(token.isNotBlank()) { "Bot token is empty." }
        val host = "api.telegram.org"
        val resolved = try {
            InetAddress.getAllByName(host)
        } catch (error: UnknownHostException) {
            throw IllegalStateException(
                "DNS could not resolve api.telegram.org. Check your internet, Private DNS, VPN or proxy settings. / " +
                    "نام دامنه تلگرام در DNS پیدا نشد؛ اینترنت، DNS خصوصی، VPN یا پراکسی را بررسی کنید.",
                error
            )
        }
        val privateAddress = resolved.firstOrNull {
            it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress || it.isSiteLocalAddress
        }
        if (privateAddress != null) {
            val address = privateAddress.hostAddress ?: "unknown"
            throw IllegalStateException(
                "Unsafe DNS result: api.telegram.org resolved to private/local IP $address, not a public Telegram server. " +
                    "Disable custom/Private DNS, ad-blocking DNS, VPN or proxy, then try another network (for example mobile data). " +
                    "/ پاسخ DNS برای api.telegram.org یک IP خصوصی ($address) است، نه سرور عمومی تلگرام. " +
                    "DNS خصوصی/سفارشی، مسدودکننده تبلیغات، VPN یا پراکسی را موقتاً غیرفعال کنید یا با اینترنت دیگری (مثلاً دیتای موبایل) امتحان کنید."
            )
        }
        val connection = (URL("https://$host/bot$token/$method").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(response) } catch (_: Exception) {
                throw IllegalStateException("Telegram returned an unreadable response (HTTP $status).")
            }
            if (status !in 200..299 || !json.optBoolean("ok", false)) {
                val description = json.optString("description", "Telegram request failed.")
                throw IllegalStateException(description)
            }
            return json
        } catch (error: SocketTimeoutException) {
            throw IllegalStateException(
                "Connection to Telegram timed out. Check your network or VPN/proxy route. / " +
                    "اتصال به تلگرام بیش از حد طول کشید؛ شبکه یا مسیر VPN/پراکسی را بررسی کنید.",
                error
            )
        } catch (error: ConnectException) {
            throw IllegalStateException(
                "Could not reach Telegram at the resolved server address. Check DNS, VPN/proxy and network access. / " +
                    "اتصال به سرور تلگرام برقرار نشد؛ DNS، VPN/پراکسی و دسترسی شبکه را بررسی کنید.",
                error
            )
        } finally {
            connection.disconnect()
        }
    }
}
