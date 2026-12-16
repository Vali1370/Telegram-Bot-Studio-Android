package com.telegrambotstudio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ServerBot(val id: String, val username: String)

object ServerConfigVault {
    private const val PREFS = "secure_server_config"
    private const val KEY_ALIAS = "telegram_server_config_key"

    fun save(context: Context, baseUrl: String, apiKey: String) {
        require(baseUrl.startsWith("https://"))
        require(apiKey.isNotBlank())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base_url", baseUrl.trim().trimEnd('/'))
            .putString("api_key", Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }

    fun baseUrl(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString("base_url", "").orEmpty()

    fun apiKey(context: Context): String? {
        val packed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("api_key", null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        require(packed.size > 12) { "Saved server key is damaged." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        return String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}

object ServerApiClient {
    fun health(baseUrl: String): Boolean {
        val json = request(baseUrl, "/health", null, null)
        return json.optBoolean("ok", false)
    }

    fun listBots(context: Context): List<ServerBot> {
        val json = request(ServerConfigVault.baseUrl(context), "/api/bots",
            ServerConfigVault.apiKey(context), null)
        val bots = json.optJSONArray("bots") ?: return emptyList()
        return (0 until bots.length()).map { i ->
            val item = bots.getJSONObject(i)
            ServerBot(item.getString("id"), item.getString("username"))
        }
    }

    fun registerBot(context: Context, token: String): ServerBot {
        require(token.isNotBlank()) { "Telegram bot token is missing." }
        val body = JSONObject().put("token", token)
        val json = request(ServerConfigVault.baseUrl(context), "/api/bots",
            ServerConfigVault.apiKey(context), body)
        return ServerBot(json.getString("id"), json.getString("username"))
    }

    fun updateFlow(context: Context, botId: String, flow: org.json.JSONArray): Int {
        val body = JSONObject().put("flow", flow)
        val json = request(ServerConfigVault.baseUrl(context), "/api/bots/$botId/flow",
            ServerConfigVault.apiKey(context), body, "PUT")
        return json.optInt("steps", 0)
    }

    fun syncVisualFlow(context: Context, botId: String, blocks: List<FlowBlock>): Int {
        val validationErrors = FlowEngine.validate(blocks)
        require(validationErrors.isEmpty()) {
            "Workflow validation failed: " + validationErrors.take(8).joinToString("; ")
        }
        val flow = org.json.JSONArray()
        val pendingConditions = mutableListOf<Triple<String, String, String>>()
        var elseNextReply = false
        var elseIfNextReply = false
        blocks.forEach { block ->
            when (block.kind) {
                "keyboard" -> throw IllegalArgumentException(
                    "Telegram keyboard blocks currently run in on-device mode only. Server keyboard delivery is not implemented yet."
                )
                "set_variable" -> {
                    val split = block.detail.indexOf('=')
                    require(split > 0) { "Use variable syntax name=value." }
                    val name = block.detail.substring(0, split).trim()
                    val value = block.detail.substring(split + 1)
                    require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) { "Invalid variable name." }
                    require(value.length <= 1000) { "Variable value is too long." }
                    flow.put(JSONObject().put("type", "set_variable").put("name", name).put("value", value))
                }
                "increment_variable" -> {
                    val parts = block.detail.trim().split('=', limit = 2)
                    val name = parts[0].trim()
                    require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) { "Invalid counter name." }
                    val step = if (parts.size == 2) parts[1].trim().toIntOrNull()
                        ?: throw IllegalArgumentException("Counter step must be a whole number.") else 1
                    flow.put(JSONObject().put("type", "increment_variable").put("name", name).put("step", step))
                }
                "reset_variable", "delete_variable" -> {
                    val name = block.detail.trim()
                    require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) { "Invalid variable name." }
                    flow.put(JSONObject().put("type", block.kind).put("name", name))
                }
                "condition" -> {
                    elseNextReply = false
                    elseIfNextReply = false
                    val rule = block.detail.trim()
                    val parts = rule.split(':', limit = 3)
                    if (parts.size >= 2) {
                        val field = if (parts.size == 3) parts[0].trim().lowercase() else "message"
                        val operator = if (parts.size == 3) parts[1].trim().lowercase() else parts[0].trim().lowercase()
                        val value = parts.last().trim()
                        val allowedFields = setOf("message", "username", "first_name", "last_name", "chat_id", "chat_type", "chat_title", "language_code", "bot_username")
                        require(field in allowedFields || field.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) { "Unknown condition field '$field'." }
                        val mappedOperator = when (operator) {
                            "contains" -> "contains"
                            "equals" -> "equals"
                            "startswith" -> "startsWith"
                            "gt" -> "gt"
                            "gte" -> "gte"
                            "lt" -> "lt"
                            "lte" -> "lte"
                            else -> null
                        }
                        if (mappedOperator != null && value.isNotEmpty()) pendingConditions += Triple(field, mappedOperator, value)
                    }
                }
                "else_if" -> {
                    elseNextReply = false
                    elseIfNextReply = true
                    val rule = block.detail.trim()
                    val parts = rule.split(':', limit = 3)
                    require(parts.size >= 2) { "Else If requires a condition such as contains:word." }
                    val field = if (parts.size == 3) parts[0].trim().lowercase() else "message"
                    val operator = if (parts.size == 3) parts[1].trim().lowercase() else parts[0].trim().lowercase()
                    val value = parts.last().trim()
                    val allowedFields = setOf("message", "username", "first_name", "last_name", "chat_id", "chat_type", "chat_title", "language_code", "bot_username")
                    require(field in allowedFields || field.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) { "Unknown condition field '$field'." }
                    val mappedOperator = when (operator) {
                        "contains" -> "contains"
                        "equals" -> "equals"
                        "startswith" -> "startsWith"
                        "gt" -> "gt"
                        "gte" -> "gte"
                        "lt" -> "lt"
                        "lte" -> "lte"
                        else -> null
                    }
                    require(mappedOperator != null && value.isNotEmpty()) { "Invalid Else If condition." }
                    pendingConditions += Triple(field, mappedOperator, value)
                }
                "else" -> { elseNextReply = true; elseIfNextReply = false }
                "reply" -> {
                    val item = JSONObject().put("type", "reply").put("text", block.detail)
                    if (elseNextReply) item.put("branch", "else")
                    if (elseIfNextReply) item.put("branch", "else_if")
                    if (pendingConditions.isNotEmpty()) {
                        val conditions = org.json.JSONArray()
                        pendingConditions.forEach { (field, operator, value) ->
                            conditions.put(JSONObject().put("field", field).put("operator", operator).put("value", value))
                        }
                        item.put("conditions", conditions)
                    }
                    flow.put(item)
                    pendingConditions.clear()
                }
            }
        }
        require(flow.length() > 0) { "Add and edit at least one Reply block before syncing the workflow." }
        return updateFlow(context, botId, flow)
    }

    fun deleteBot(context: Context, botId: String) {
        request(ServerConfigVault.baseUrl(context), "/api/bots/$botId",
            ServerConfigVault.apiKey(context), null, "DELETE")
    }

    private fun request(base: String, path: String, key: String?, body: JSONObject?,
                       method: String = if (body == null) "GET" else "POST"): JSONObject {
        val normalized = base.trim().trimEnd('/')
        require(normalized.startsWith("https://")) {
            "Use HTTPS for secure server communication."
        }
        val connection = URL(normalized + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 12000
            connection.readTimeout = 20000
            connection.setRequestProperty("Accept", "application/json")
            if (key != null) connection.setRequestProperty("Authorization", "Bearer $key")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(raw) } catch (_: Exception) {
                throw IllegalStateException("Server returned HTTP $status with an unreadable response.")
            }
            if (status !in 200..299) throw IllegalStateException(json.optString("error", "Server request failed (HTTP $status)."))
            return json
        } finally { connection.disconnect() }
    }
}
