/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

enum class AiTransformAction(val isOffline: Boolean) {
    PANGU_FORMAT(isOffline = true),
    MASK_PRIVACY_PII(isOffline = true),
    POLITE_POLISH(isOffline = false),
    FORMAL_BUSINESS(isOffline = false),
    CONCISE(isOffline = false),
    TRANSLATE_ZH_EN(isOffline = false),
    SMART_REPLY(isOffline = false)
}

sealed class AiTransformResult {
    data class Success(val output: String) : AiTransformResult()
    data object NeedEndpointConfig : AiTransformResult()
    data class Failure(val reason: String) : AiTransformResult()
}

/**
 * Dual-mode AI writing assistant engine:
 *  1. 100% offline sub-millisecond deterministic text intelligence (Pangu CJK-Latin typography &
 *     personal PII redaction before sending).
 *  2. Optional user-configured BYOK OpenAI-compatible client (supports HTTPS endpoints and
 *     private local/LAN HTTP endpoints such as Ollama / vLLM; blocks cleartext HTTP over public WAN).
 *     Zero telemetry and zero prompt/response logging.
 */
object AiAssistantClient {

    private val json = Json { ignoreUnknownKeys = true }

    private val CJK_TO_LATIN_REGEX = Regex("([\\u4e00-\\u9fff])([A-Za-z0-9@#\\$%])")
    private val LATIN_TO_CJK_REGEX = Regex("([A-Za-z0-9%!\\$])([\\u4e00-\\u9fff])")
    private val MULTI_SPACE_REGEX = Regex("[ \\t]{2,}")
    private val CJK_HALF_COMMA_REGEX = Regex("([\\u4e00-\\u9fffA-Za-z0-9]),\\s*(?=[\\u4e00-\\u9fff])")
    private val CJK_HALF_PERIOD_REGEX = Regex("([\\u4e00-\\u9fff])\\.\\s*(?=[\\u4e00-\\u9fff])")
    private val CJK_HALF_QMARK_REGEX = Regex("([\\u4e00-\\u9fff])\\?")
    private val CJK_HALF_EMARK_REGEX = Regex("([\\u4e00-\\u9fff])!")

    // Mainland mobile phone (11 digits), 18-digit ID card, 16-19 digit bank card, Email, IPv4
    private val CN_ID_CARD_REGEX = Regex("(?<!\\d)(\\d{4})\\d{10}([\\dXx]{4})(?!\\d)")
    private val BANK_CARD_REGEX = Regex("(?<!\\d)(\\d{4})[ -]?\\d{4}[ -]?\\d{4}[ -]?(\\d{4,7})(?!\\d)")
    private val CN_PHONE_REGEX = Regex("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)")
    private val EMAIL_REGEX = Regex("([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})")
    private val IPV4_REGEX = Regex("(?<!\\d)(\\d{1,3}\\.\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}(?!\\d)")

    /**
     * Pure offline Pangu spacing & CJK punctuation cleanup (< 0.5 ms).
     */
    fun panguFormat(input: String): String {
        if (input.isBlank()) return input
        return input.lines().joinToString("\n") { line ->
            var s = line
            s = CJK_TO_LATIN_REGEX.replace(s, "$1 $2")
            s = LATIN_TO_CJK_REGEX.replace(s, "$1 $2")
            s = CJK_HALF_COMMA_REGEX.replace(s, "$1，")
            s = CJK_HALF_PERIOD_REGEX.replace(s, "$1。")
            s = CJK_HALF_QMARK_REGEX.replace(s, "$1？")
            s = CJK_HALF_EMARK_REGEX.replace(s, "$1！")
            s = MULTI_SPACE_REGEX.replace(s, " ")
            s.trimEnd()
        }
    }

    /**
     * Pure offline PII privacy redaction for phones, ID numbers, bank cards, emails, and IPs.
     */
    fun maskPrivacyPii(input: String): String {
        if (input.isBlank()) return input
        var s = input
        s = CN_ID_CARD_REGEX.replace(s, "$1**********$2")
        s = BANK_CARD_REGEX.replace(s, "$1 **** **** $2")
        s = CN_PHONE_REGEX.replace(s, "$1****$2")
        s = EMAIL_REGEX.replace(s, "$1***@$2")
        s = IPV4_REGEX.replace(s, "$1.*.*")
        return s
    }

    internal fun isAllowedEndpointUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (scheme == "https") return host.isNotBlank()
        if (scheme == "http") {
            // Allow cleartext HTTP exclusively for loopback or private LAN Ollama / vLLM servers
            return host == "localhost" ||
                host == "127.0.0.1" ||
                host == "::1" ||
                host.startsWith("10.") ||
                host.startsWith("192.168.") ||
                Regex("^172\\.(1[6-9]|2\\d|3[0-1])\\..*").matches(host)
        }
        return false
    }

    suspend fun execute(
        action: AiTransformAction,
        inputText: String,
        customConfig: CustomLlmConfig,
        customLlmEnabled: Boolean
    ): AiTransformResult {
        if (inputText.isBlank()) {
            return AiTransformResult.Failure("Empty input")
        }
        return when (action) {
            AiTransformAction.PANGU_FORMAT -> AiTransformResult.Success(panguFormat(inputText))
            AiTransformAction.MASK_PRIVACY_PII -> AiTransformResult.Success(maskPrivacyPii(inputText))
            else -> {
                if (!customLlmEnabled || !customConfig.isConfigured) {
                    AiTransformResult.NeedEndpointConfig
                } else {
                    callOpenAiCompatibleEndpoint(action, inputText, customConfig)
                }
            }
        }
    }

    private fun systemPromptFor(action: AiTransformAction): String = when (action) {
        AiTransformAction.POLITE_POLISH ->
            "你是键盘内置的高情商表达助手。请将用户的原话润色得温和、得体、有礼貌且自然，不改变核心意思。直接输出润色后的文本，不要带任何解释或引号。"
        AiTransformAction.FORMAL_BUSINESS ->
            "你是商务书面语写作助手。请将用户的输入改写为专业、清晰、得体的职场/邮件书面表达。直接输出改写后的正文，不要带任何解释或引号。"
        AiTransformAction.CONCISE ->
            "你是文字精简助手。请去除冗余口水话，保留全部关键信息，使表达简明扼要。直接输出精简后的文本，不要带任何解释。"
        AiTransformAction.TRANSLATE_ZH_EN ->
            "你是地道中英互译专家。如果输入主要是中文，请翻译为自然地道的英文；如果输入主要是英文或其他外语，请翻译为自然流畅的中文。直接输出译文，不要带任何解释。"
        AiTransformAction.SMART_REPLY ->
            "你是即时回复助手。假设用户输入的是刚收到的一段话或草稿，请直接给出1条最自然、得体、可直接发送的回复正文，不要带编号、引号或多余解释。"
        else -> ""
    }

    private suspend fun callOpenAiCompatibleEndpoint(
        action: AiTransformAction,
        inputText: String,
        config: CustomLlmConfig
    ): AiTransformResult = withContext(Dispatchers.IO) {
        val urlStr = config.endpointUrl.trim()
        if (!isAllowedEndpointUrl(urlStr)) {
            return@withContext AiTransformResult.Failure("仅支持 HTTPS 接口或本地局域网 (127.0.0.1 / LAN) 接口")
        }

        val payloadJson = buildJsonObject {
            put("model", config.modelName.trim())
            put("temperature", 0.35)
            put("max_tokens", 512)
            put("stream", false)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPromptFor(action))
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", inputText.take(1500))
                })
            })
        }.toString()

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 25_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                if (config.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                }
            }
            conn.outputStream.use { out ->
                out.write(payloadJson.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return@withContext AiTransformResult.Failure("接口返回 HTTP $code")
            }
            val root = json.parseToJsonElement(body).jsonObject
            val content = root["choices"]
                ?.jsonArray
                ?.firstOrNull()
                ?.jsonObject
                ?.get("message")
                ?.jsonObject
                ?.get("content")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
            if (content.isNullOrEmpty()) {
                AiTransformResult.Failure("接口未返回有效文本")
            } else {
                AiTransformResult.Success(content)
            }
        } catch (e: Exception) {
            AiTransformResult.Failure("请求失败：${e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }
}
