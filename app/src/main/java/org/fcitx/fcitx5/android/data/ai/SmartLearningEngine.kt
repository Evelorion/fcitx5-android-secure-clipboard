/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import splitties.bitflags.hasFlag
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.ln
import kotlin.math.min

enum class AppScene(val id: String, val displayNameZh: String) {
    SOCIAL("social", "社交聊天"),
    CODING_TECH("coding", "编程与技术"),
    WORK_MAIL("work", "办公与邮件"),
    SHOPPING_LIFE("shopping", "购物与生活"),
    GENERAL("general", "通用输入");

    companion object {
        fun classify(packageName: String?): AppScene {
            if (packageName.isNullOrBlank()) return GENERAL
            val p = packageName.lowercase()
            return when {
                p.contains("tencent.mm") || p.contains("mobileqq") || p.contains("telegram") ||
                    p.contains("whatsapp") || p.contains("discord") || p.contains("weibo") ||
                    p.contains("xingin.xhs") || p.contains("ugc.aweme") || p.contains("danmaku.bili") ||
                    p.contains("mms") || p.contains("messaging") || p.contains("signal") ||
                    p.contains("instagram") || p.contains("twitter") || p.contains("zhihu") -> SOCIAL

                p.contains("github") || p.contains("termux") || p.contains("terminal") ||
                    p.contains("connectbot") || p.contains("juicessh") || p.contains("aide") ||
                    p.contains("obsidian") || p.contains("markdown") || p.contains("openai") ||
                    p.contains("anthropic") || p.contains("deepseek") || p.contains("gitlab") ||
                    p.contains("code") -> CODING_TECH

                p.contains("android.lark") || p.contains("rimet") || p.contains("wework") ||
                    p.contains("gmail") || p.contains("outlook") || p.contains("email") ||
                    p.contains("kmail") || p.contains("wps") || p.contains("office") ||
                    p.contains("teams") || p.contains("zoom") || p.contains("notion") ||
                    p.contains("slack") || p.contains("feishu") -> WORK_MAIL

                p.contains("taobao") || p.contains("jingdong") || p.contains("xunmeng.pinduoduo") ||
                    p.contains("sankuai.meituan") || p.contains("ele") || p.contains("alipay") ||
                    p.contains("dianping") || p.contains("autonavi") || p.contains("baidumap") ||
                    p.contains("12306") || p.contains("ctrip") || p.contains("idlefish") -> SHOPPING_LIFE

                else -> GENERAL
            }
        }
    }
}

data class RerankResult(
    val words: Array<CandidateWord>,
    val nativeIndices: IntArray
) {
    val topNativeIndex: Int
        get() = if (nativeIndices.isNotEmpty()) nativeIndices[0] else 0
}

data class AiDashboardStats(
    val activeVocabVectors: Int,
    val personalTrainedWords: Int,
    val totalBackpropSteps: Int,
    val emaContrastiveLoss: Float,
    val adaptedAppCount: Int,
    val topTypoInsights: List<Pair<String, Int>>,
    val customLlmConfigured: Boolean,
    val customLlmModel: String
)

/**
 * Pure Neural Habit & Semantic Reranking Model powered 100% by [ContinualNeuralNetwork].
 *
 * Replaces all manual N-gram frequency tables with continual neural representation learning:
 *  - Forward candidate reranking & next-word generation via Causal Self-Attention + 2-Layer SiLU
 *    Residual MLP over compositional word/character embeddings, phonetic subword n-grams, and
 *    app/scene embeddings.
 *  - Online analytical backpropagation with contrastive listwise cross-entropy & L2-SP prior
 *    regularization.
 *  - Int8 symmetric tensor quantization inside [EncryptedAiMemoryVault] (AES-256-GCM).
 */
class SmartLearningModel(
    private val vault: EncryptedAiMemoryVault
) {
    companion object {
        private const val RERANK_WINDOW = 256
        private const val ZIPF_RANK_PRIOR_BETA = 0.46f
        private const val TOP_OVERTAKE_MARGIN = 0.30f
        private const val MAX_TYPO_PAIRS = 128

        private const val CLAUSE_GRAMMAR_SINGLE_CHARS =
            "我你他她它这那哪谁什怎几多的了地得着过个把被给在去来想看吃喝说做打买拿发找用有" +
                "是没有不未别莫也就还都很太和跟与同或但而却因所如若虽比从到向往对为按让叫使请再又才刚只" +
                "吧吗呢啊呀嘛哦噢喔哈啦呗呐哇嗯哼唉"

        private val CLAUSE_FUNCTION_WORDS: Set<String> = setOf(
            "我们", "你们", "他们", "她们", "它们", "自己", "大家", "这个", "那个", "这些", "那些",
            "今天", "明天", "昨天", "现在", "刚才", "马上", "已经", "正在", "最近", "晚上", "早上", "中午", "下午",
            "因为", "所以", "虽然", "但是", "不过", "其实", "如果", "或者", "还是", "而且", "然后",
            "可以", "能够", "需要", "应该", "可能", "一定", "非常", "特别", "比较", "有点", "不用", "不要", "不能", "没有"
        )

        internal fun countCjkCodePoints(s: String): Int {
            var count = 0
            for (ch in s) {
                if (ch.code in 0x4E00..0x9FFF) count++
            }
            return count
        }

        internal fun looksLikeCompoundPhraseCandidate(
            targetText: String,
            segmentedTokens: List<String>,
            syllableCount: Int
        ): Boolean {
            if (segmentedTokens.size <= 1) return true
            val cjkLen = countCjkCodePoints(targetText)
            if (cjkLen !in 2..5 || cjkLen != targetText.length) return false
            if (syllableCount > 0 && syllableCount != cjkLen) return false
            for (tok in segmentedTokens) {
                if (tok.length == 1 && CLAUSE_GRAMMAR_SINGLE_CHARS.indexOf(tok[0]) >= 0) {
                    return false
                }
                if (tok in CLAUSE_FUNCTION_WORDS) {
                    return false
                }
            }
            return true
        }

        fun isLearnableWord(raw: String): Boolean {
            val word = raw.trim()
            if (word.isEmpty() || word.length > 16) return false
            if (word.contains('@') || word.contains("://") || word.contains("www.", ignoreCase = true)) {
                return false
            }
            var hasCjk = false
            var hasAlpha = false
            var digitCount = 0
            for (ch in word) {
                if (ch.isISOControl() || ch.isWhitespace()) return false
                when {
                    ch.code in 0x4E00..0x9FFF -> hasCjk = true
                    ch in 'a'..'z' || ch in 'A'..'Z' -> hasAlpha = true
                    ch.isDigit() -> digitCount++
                    else -> return false
                }
            }
            if (digitCount > 0) return false
            if (hasCjk && hasAlpha) return false
            if (hasAlpha && word.length < 2) return false
            return hasCjk || hasAlpha
        }
    }

    val neuralNet = ContinualNeuralNetwork()

    private val metaLock = Any()
    private val typoPairs = HashMap<String, Int>(32)
    private var customLlmConfig = CustomLlmConfig()

    @Volatile
    private var dirty = false

    /**
     * Set to true when an encrypted vault already exists on disk (`ai_memory.enc` / `.bak`) but
     * startup decryption transiently failed (e.g. Keystore temporarily unavailable). While true,
     * [saveToVaultIfDirty] refuses to clobber the existing disk vault unless recovery succeeds or
     * the user explicitly invokes [wipeAll]!
     */
    @Volatile
    private var protectExistingVaultFromOverwrite = false

    fun loadFromVault(): Boolean {
        return when (val outcome = vault.loadNeuralCheckpointOutcome(neuralNet)) {
            is EncryptedAiMemoryVault.VaultLoadOutcome.NoVaultOnDisk -> {
                protectExistingVaultFromOverwrite = false
                false
            }
            is EncryptedAiMemoryVault.VaultLoadOutcome.Loaded -> {
                val restored = outcome.metadata
                synchronized(metaLock) {
                    customLlmConfig = restored.customLlmConfig
                    typoPairs.clear()
                    typoPairs.putAll(restored.typoPairs)
                    dirty = false
                    protectExistingVaultFromOverwrite = false
                }
                true
            }
            is EncryptedAiMemoryVault.VaultLoadOutcome.TransientOrDecryptError -> {
                protectExistingVaultFromOverwrite = true
                false
            }
        }
    }

    fun saveToVaultIfDirty(force: Boolean = false): Boolean {
        if (protectExistingVaultFromOverwrite && vault.hasExistingVaultOnDisk()) {
            // Attempt non-destructive recovery & merge of existing on-disk vault before saving!
            val tempNet = ContinualNeuralNetwork()
            val retry = vault.loadNeuralCheckpointOutcome(tempNet)
            if (retry !is EncryptedAiMemoryVault.VaultLoadOutcome.Loaded) {
                // Still transiently unreadable: NEVER overwrite the user's on-disk encrypted vault!
                return false
            }
            // Merge any in-memory session updates on top of the recovered historical network
            val currentSessionBytes = ByteArrayOutputStream().also { baos ->
                DataOutputStream(baos).use { neuralNet.writeQuantizedCheckpoint(it) }
            }.toByteArray()
            DataInputStream(ByteArrayInputStream(currentSessionBytes)).use {
                tempNet.mergeQuantizedCheckpoint(it)
            }
            val tempFullBytes = ByteArrayOutputStream().also { baos ->
                DataOutputStream(baos).use { tempNet.writeQuantizedCheckpoint(it) }
            }.toByteArray()
            DataInputStream(ByteArrayInputStream(tempFullBytes)).use {
                neuralNet.readQuantizedCheckpoint(it)
            }
            synchronized(metaLock) {
                if (!customLlmConfig.isConfigured && retry.metadata.customLlmConfig.isConfigured) {
                    customLlmConfig = retry.metadata.customLlmConfig
                }
                for ((tag, cnt) in retry.metadata.typoPairs) {
                    typoPairs[tag] = min((typoPairs[tag] ?: 0) + cnt, 5_000)
                }
                protectExistingVaultFromOverwrite = false
            }
        }

        val (llmCfg, typosSnap) = synchronized(metaLock) {
            if (!dirty && !force) return true
            dirty = false
            customLlmConfig to HashMap(typoPairs)
        }
        val ok = vault.saveNeuralCheckpoint(neuralNet, llmCfg, typosSnap)
        if (!ok) {
            synchronized(metaLock) { dirty = true }
        }
        return ok
    }

    fun exportPortableBackup(passphrase: CharArray): ByteArray? {
        val (llmCfg, typosSnap) = synchronized(metaLock) {
            customLlmConfig to HashMap(typoPairs)
        }
        return vault.exportPasswordEncryptedBackup(passphrase, neuralNet, llmCfg, typosSnap)
    }

    fun importPortableBackup(
        backupBytes: ByteArray,
        passphrase: CharArray,
        mergeIntoExisting: Boolean = true
    ): Boolean {
        val restored = vault.importPasswordEncryptedBackup(
            backupBytes = backupBytes,
            passphrase = passphrase,
            network = neuralNet,
            mergeIntoExisting = mergeIntoExisting
        ) ?: return false
        synchronized(metaLock) {
            if (!mergeIntoExisting || (!customLlmConfig.isConfigured && restored.customLlmConfig.isConfigured)) {
                customLlmConfig = restored.customLlmConfig
            }
            if (!mergeIntoExisting) typoPairs.clear()
            for ((tag, cnt) in restored.typoPairs) {
                if (typoPairs.size >= MAX_TYPO_PAIRS && !typoPairs.containsKey(tag)) {
                    typoPairs.minByOrNull { it.value }?.key?.let { typoPairs.remove(it) }
                }
                typoPairs[tag] = min((typoPairs[tag] ?: 0) + cnt, 5_000)
            }
            protectExistingVaultFromOverwrite = false
            dirty = true
        }
        saveToVaultIfDirty(force = true)
        return true
    }

    fun wipeAll(preserveCustomLlm: Boolean = false) {
        val savedLlm = synchronized(metaLock) {
            val llm = customLlmConfig
            typoPairs.clear()
            if (!preserveCustomLlm) {
                customLlmConfig = CustomLlmConfig()
            }
            protectExistingVaultFromOverwrite = false
            dirty = false
            llm
        }
        neuralNet.resetToPretrainedSemanticPrior()
        vault.wipe()
        if (preserveCustomLlm && savedLlm.isConfigured) {
            synchronized(metaLock) {
                customLlmConfig = savedLlm
                dirty = true
            }
            saveToVaultIfDirty(force = true)
        }
    }

    fun getCustomLlmConfig(): CustomLlmConfig = synchronized(metaLock) { customLlmConfig }

    fun setCustomLlmConfig(config: CustomLlmConfig) {
        synchronized(metaLock) {
            customLlmConfig = config.copy(
                endpointUrl = config.endpointUrl.trim(),
                apiKey = config.apiKey.trim(),
                modelName = config.modelName.trim().ifEmpty { "gpt-4o-mini" }
            )
            dirty = true
        }
        saveToVaultIfDirty(force = true)
    }

    fun isKnownDynamicWord(word: String): Boolean = neuralNet.isKnownWord(word)

    /**
     * Trains the continual neural network on a committed word or full-sentence clause, returning
     * the updated rolling context window (up to 4 tokens).
     *
     * Automatically bridges Full Pinyin -> Jianpin (syllable initials) in both neural phonetic
     * subword space and personal phonetic-lexical affinity space, and amplifies explicit deep
     * candidate selections so bottom candidates promote rapidly within 1-2 taps.
     */
    fun trainOnCommittedClause(
        committedRaw: String,
        contextWindow: List<String>,
        packageName: String?,
        committedPreeditRaw: String = "",
        abortedTypoPreeditRaw: String = "",
        onScreenCandidates: List<String> = emptyList(),
        bypassedTopWord: String? = null,
        explicitSelectionDepth: Int = 0,
        preeditConsumedCompletely: Boolean = true,
        enableTypoAdaptive: Boolean = true,
        canLearn: Boolean = true
    ): List<String> {
        val text = committedRaw.trim()
        if (!isLearnableWord(text)) return contextWindow

        val rolling = ArrayList<String>(contextWindow.takeLast(ContinualNeuralNetwork.MAX_CTX_WINDOW))
        val preeditInfo = PhoneticTypoMatcher.analyzePreedit(committedPreeditRaw)

        // Separate any leading CJK segments that Rime already converted inside a multi-part composition
        // (e.g. preedit "去吃chong qing xiao mian" -> prefix "去吃", active phonetic target "重庆小面")
        val cjkPrefix = preeditInfo.committedCjkPrefix
        val hasAlignedPrefix = cjkPrefix.isNotEmpty() &&
            text.startsWith(cjkPrefix) &&
            text.length > cjkPrefix.length
        val prefixText = if (hasAlignedPrefix) cjkPrefix else ""
        val targetText = if (hasAlignedPrefix) text.substring(cjkPrefix.length) else text

        if (prefixText.isNotEmpty() && isLearnableWord(prefixText)) {
            val prefixTokens = ChineseClauseTokenizer.segmentCommittedClause(prefixText) { isKnownDynamicWord(it) }
                .filter { isLearnableWord(it) }
                .ifEmpty { listOf(prefixText) }
            for (pt in prefixTokens) {
                if (canLearn) {
                    neuralNet.trainContinualStep(
                        contextTokens = rolling,
                        chosenWord = pt,
                        packageName = packageName,
                        preeditAlpha = ""
                    )
                    dirty = true
                }
                rolling.add(pt)
                if (rolling.size > ContinualNeuralNetwork.MAX_CTX_WINDOW) rolling.removeAt(0)
            }
        }

        if (!isLearnableWord(targetText)) return rolling

        val targetTokens = ChineseClauseTokenizer.segmentCommittedClause(targetText) { isKnownDynamicWord(it) }
            .filter { isLearnableWord(it) }
            .ifEmpty { listOf(targetText) }

        val targetPreeditRaw = if (preeditInfo.syllables.isNotEmpty()) {
            preeditInfo.syllables.joinToString(" ")
        } else {
            preeditInfo.normalizedAlpha
        }
        val preeditAlpha = preeditInfo.normalizedAlpha
        val targetCjkLen = countCjkCodePoints(targetText)

        val treatAsAtomicCandidate = targetTokens.size == 1 ||
            explicitSelectionDepth > 0 ||
            bypassedTopWord != null ||
            looksLikeCompoundPhraseCandidate(targetText, targetTokens, preeditInfo.syllables.size)

        if (treatAsAtomicCandidate) {
            if (canLearn) {
                val distractors = onScreenCandidates.filter { it != targetText }
                val stepLr = when {
                    explicitSelectionDepth >= 4 -> 0.19f
                    explicitSelectionDepth >= 1 -> 0.16f
                    else -> 0.14f
                }
                neuralNet.trainContinualStep(
                    contextTokens = rolling,
                    chosenWord = targetText,
                    packageName = packageName,
                    preeditAlpha = preeditAlpha,
                    onScreenNegatives = distractors,
                    bypassedTopWord = bypassedTopWord,
                    baseLr = stepLr,
                    allowCrossLengthBypass = preeditConsumedCompletely || explicitSelectionDepth > 0,
                    incrementUsage = true
                )

                if (preeditAlpha.isNotEmpty()) {
                    neuralNet.recordPhoneticHabit(
                        preeditRaw = targetPreeditRaw,
                        chosenWord = targetText,
                        bypassedTopWord = bypassedTopWord,
                        explicitSelectionDepth = explicitSelectionDepth
                    )

                    // Continual Full-Pinyin -> Jianpin neural phonetic transfer pass
                    val jp = preeditInfo.jianpinInitials
                    val syllableMatchesWord = (targetCjkLen == 0 || targetCjkLen == preeditInfo.syllables.size)
                    if (preeditInfo.hasFullVowelSyllable &&
                        jp.length >= 2 &&
                        jp != preeditAlpha &&
                        syllableMatchesWord
                    ) {
                        neuralNet.trainContinualStep(
                            contextTokens = rolling,
                            chosenWord = targetText,
                            packageName = packageName,
                            preeditAlpha = jp,
                            onScreenNegatives = distractors,
                            bypassedTopWord = bypassedTopWord,
                            baseLr = 0.11f,
                            negativeSampleCount = 4,
                            allowCrossLengthBypass = true,
                            incrementUsage = false
                        )
                    }
                }

                // Self-corrected fuzzy pinyin or adjacent-key slip adaptation
                if (enableTypoAdaptive && abortedTypoPreeditRaw.isNotEmpty() && preeditAlpha.isNotEmpty()) {
                    val abortedAlpha = PhoneticTypoMatcher.analyzePreedit(abortedTypoPreeditRaw).normalizedAlpha
                    val tag = PhoneticTypoMatcher.classifyCorrection(abortedAlpha, preeditAlpha)
                    if (tag != null) {
                        synchronized(metaLock) {
                            if (typoPairs.size >= MAX_TYPO_PAIRS && !typoPairs.containsKey(tag)) {
                                typoPairs.minByOrNull { it.value }?.key?.let { typoPairs.remove(it) }
                            }
                            typoPairs[tag] = min((typoPairs[tag] ?: 0) + 1, 5_000)
                        }
                        neuralNet.trainContinualStep(
                            contextTokens = rolling,
                            chosenWord = targetText,
                            packageName = packageName,
                            preeditAlpha = abortedAlpha,
                            onScreenNegatives = distractors,
                            baseLr = 0.16f,
                            negativeSampleCount = 4,
                            incrementUsage = false
                        )
                    }
                }
                dirty = true
            }
            rolling.add(targetText)
            if (rolling.size > ContinualNeuralNetwork.MAX_CTX_WINDOW) {
                rolling.removeAt(0)
            }
            return rolling
        }

        // Multi-token clause commit (e.g. "今天去吃重庆小面" with "jin tian qu chi chong qing xiao mian"):
        // align syllables 1-to-1 with each token when total CJK length matches syllable count!
        var totalClauseCjk = 0
        var allPureCjk = true
        for (tok in targetTokens) {
            val len = countCjkCodePoints(tok)
            if (len != tok.length || len <= 0) {
                allPureCjk = false
                break
            }
            totalClauseCjk += len
        }
        val alignSyllables = allPureCjk && totalClauseCjk == preeditInfo.syllables.size
        var sylOffset = 0

        for (i in targetTokens.indices) {
            val tok = targetTokens[i]
            val tokLen = tok.length
            val tokSyllables = if (alignSyllables) {
                preeditInfo.syllables.subList(sylOffset, sylOffset + tokLen)
            } else {
                emptyList()
            }
            if (alignSyllables) sylOffset += tokLen

            if (canLearn) {
                val tokAlpha = if (tokSyllables.isNotEmpty()) tokSyllables.joinToString("") else ""
                neuralNet.trainContinualStep(
                    contextTokens = rolling,
                    chosenWord = tok,
                    packageName = packageName,
                    preeditAlpha = tokAlpha
                )
                if (tokSyllables.isNotEmpty()) {
                    val tokPreeditStr = tokSyllables.joinToString(" ")
                    neuralNet.recordPhoneticHabit(
                        preeditRaw = tokPreeditStr,
                        chosenWord = tok
                    )
                    if (tokSyllables.size >= 2 && tokSyllables.any { s -> s.any { it in "aeiouüv" } }) {
                        val tokJp = buildString(tokSyllables.size) {
                            for (s in tokSyllables) append(s[0])
                        }
                        if (tokJp != tokAlpha) {
                            neuralNet.trainContinualStep(
                                contextTokens = rolling,
                                chosenWord = tok,
                                packageName = packageName,
                                preeditAlpha = tokJp,
                                baseLr = 0.10f,
                                negativeSampleCount = 3,
                                incrementUsage = false
                            )
                        }
                    }
                }
                dirty = true
            }
            rolling.add(tok)
            if (rolling.size > ContinualNeuralNetwork.MAX_CTX_WINDOW) {
                rolling.removeAt(0)
            }
        }
        return rolling
    }

    /**
     * Neural Contextual Candidate Reranker (< 0.10 ms forward pass across up to 256 candidates).
     */
    fun rerankCandidates(
        candidates: Array<CandidateWord>,
        contextWindow: List<String>,
        packageName: String?,
        preeditRaw: String = "",
        enableAppContext: Boolean = true
    ): RerankResult {
        val size = candidates.size
        val identity = IntArray(size) { it }
        if (size <= 1) return RerankResult(candidates, identity)

        val window = min(size, RERANK_WINDOW)
        val candLengths = IntArray(window) { i ->
            candidates[i].text.codePointCount(0, candidates[i].text.length)
        }
        val topCodePoints = candLengths[0]
        val preeditInfo = PhoneticTypoMatcher.analyzePreedit(preeditRaw)
        val preeditAlpha = preeditInfo.normalizedAlpha
        // Protect multi-syllable inputs (e.g. "ce shi jie kou" -> min 4 syllables, "jiekou" -> min 2)
        // from partial 1-char truncation, while allowing genuine 1-syllable homophones (e.g. "xian" -> min 1)
        // or longer Jianpin matches ("cqxm" -> 4 chars over 2-char #0 "重庆") to promote cleanly!
        val requiredFullSpan = if (preeditInfo.minCompleteSyllables > 0) {
            min(topCodePoints, preeditInfo.minCompleteSyllables)
        } else {
            topCodePoints
        }
        val effectivePkg = if (enableAppContext) packageName else null

        val neuralLogits = FloatArray(window)
        neuralNet.scoreCandidates(
            candidates = candidates,
            contextTokens = contextWindow,
            packageName = effectivePkg,
            preeditAlpha = preeditAlpha,
            outNeuralLogits = neuralLogits
        )

        val scores = FloatArray(window)
        for (i in 0 until window) {
            val effectiveRank = if (i <= 10) {
                i.toFloat()
            } else {
                10f + 2.5f * ln(1f + (i - 10).toFloat())
            }
            val rankPrior = -ZIPF_RANK_PRIOR_BETA * ln(1f + effectiveRank)
            scores[i] = rankPrior + neuralLogits[i]
        }

        val boxedOrder = Array(window) { it }
        boxedOrder.sortWith { a, b ->
            val aFullSpan = candLengths[a] >= requiredFullSpan
            val bFullSpan = candLengths[b] >= requiredFullSpan
            if (aFullSpan != bFullSpan && (a == 0 || b == 0 || requiredFullSpan >= 2)) {
                if (aFullSpan) -1 else 1
            } else {
                val cmp = scores[b].compareTo(scores[a])
                if (cmp != 0) cmp else a.compareTo(b)
            }
        }

        val winner = boxedOrder[0]
        if (winner != 0) {
            val winnerLen = candLengths[winner]
            val marginEnough = scores[winner] >= scores[0] + TOP_OVERTAKE_MARGIN
            if (winnerLen < requiredFullSpan || !marginEnough) {
                val posOfZero = boxedOrder.indexOf(0)
                for (k in posOfZero downTo 1) {
                    boxedOrder[k] = boxedOrder[k - 1]
                }
                boxedOrder[0] = 0
            }
        }

        var changed = false
        for (i in 0 until window) {
            if (boxedOrder[i] != i) {
                changed = true
                break
            }
        }
        if (!changed) return RerankResult(candidates, identity)

        val rerankedWords = Array(size) { idx ->
            if (idx < window) candidates[boxedOrder[idx]] else candidates[idx]
        }
        val mappedIndices = IntArray(size) { idx ->
            if (idx < window) boxedOrder[idx] else idx
        }
        return RerankResult(rerankedWords, mappedIndices)
    }

    /**
     * Neural Contextual Next-Word Generation.
     */
    fun predictNextWords(
        contextWindow: List<String>,
        packageName: String?,
        limit: Int = 6
    ): List<String> {
        if (contextWindow.isEmpty()) return emptyList()
        // Expand compound trailing chunks via RMM if needed
        val normalizedCtx = ArrayList<String>(ContinualNeuralNetwork.MAX_CTX_WINDOW * 2)
        for (tok in contextWindow) {
            val segs = ChineseClauseTokenizer.segmentCommittedClause(tok) { isKnownDynamicWord(it) }
            if (segs.isNotEmpty()) {
                normalizedCtx.addAll(segs)
            } else {
                normalizedCtx.add(tok)
            }
        }
        val window = normalizedCtx.takeLast(ContinualNeuralNetwork.MAX_CTX_WINDOW)
        return neuralNet.predictTopNextWords(window, packageName, limit)
    }

    fun getDashboardStats(): AiDashboardStats {
        val (llmCfg, topTypos) = synchronized(metaLock) {
            val sortedTypos = typoPairs.entries
                .sortedByDescending { it.value }
                .take(5)
                .map { it.key to it.value }
            customLlmConfig to sortedTypos
        }
        return AiDashboardStats(
            activeVocabVectors = neuralNet.vocabSize(),
            personalTrainedWords = neuralNet.learnedPersonalWordCount(),
            totalBackpropSteps = neuralNet.totalTrainSteps,
            emaContrastiveLoss = neuralNet.emaLoss,
            adaptedAppCount = neuralNet.adaptedAppCount(),
            topTypoInsights = topTypos,
            customLlmConfigured = llmCfg.isConfigured,
            customLlmModel = llmCfg.modelName
        )
    }
}

/**
 * Application-scoped coordinator wrapping [SmartLearningModel] with:
 *  - Preceding cursor context extraction (`getTextBeforeCursor`)
 *  - Non-blocking background coroutine analytical backpropagation (`neuralTrainDispatcher`)
 *  - Strict password / incognito privacy gating & debounced AES-256-GCM Int8 checkpoint saves.
 */
object SmartLearningEngine {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val trainDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val trainScope = CoroutineScope(SupervisorJob() + trainDispatcher + CoroutineName("NeuralBackprop"))

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher + CoroutineName("NeuralVaultIO"))
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var model: SmartLearningModel? = null
    private var initialLoadJob: Job? = null
    private var flushJob: Job? = null

    @Volatile
    var isInitialLoadFinished: Boolean = false
        private set

    private val stateChangedListeners = CopyOnWriteArraySet<() -> Unit>()

    fun addOnStateChangedListener(listener: () -> Unit) {
        stateChangedListeners.add(listener)
    }

    fun removeOnStateChangedListener(listener: () -> Unit) {
        stateChangedListeners.remove(listener)
    }

    private fun notifyStateChangedOnMain() {
        if (stateChangedListeners.isEmpty()) return
        runCatching {
            mainHandler.post {
                for (l in stateChangedListeners) l.invoke()
            }
        }
    }

    @Volatile
    var currentPackageName: String = ""
        private set

    @Volatile
    var isCurrentSessionSensitive: Boolean = false
        private set

    @Volatile
    private var liveContextWindow: List<String> = emptyList()

    @Volatile
    private var lastOnScreenCandidates: List<String> = emptyList()

    @Volatile
    private var lastAbortedPreedit: String = ""

    @Volatile
    private var lastAbortedAtMs: Long = 0L

    @Volatile
    private var lastLivePreedit: String = ""

    @Volatile
    private var pendingBypassedTopCandidate: String? = null

    @Volatile
    private var pendingExplicitChoiceText: String? = null

    @Volatile
    private var pendingExplicitDisplayPosition: Int = 0

    fun peekLivePreedit(): String = lastLivePreedit

    fun init(context: Context) {
        if (model != null) return
        // Always bind to credential-protected applicationContext.filesDir so app updates & reboots
        // consistently address /data/user/0/<pkg>/files/ai_memory.enc.
        val appCtx = context.applicationContext ?: context
        val vaultFile = File(appCtx.filesDir, EncryptedAiMemoryVault.VAULT_FILE_NAME)
        val instance = SmartLearningModel(EncryptedAiMemoryVault(vaultFile))
        model = instance
        isInitialLoadFinished = false
        initialLoadJob = ioScope.launch {
            try {
                instance.loadFromVault()
            } finally {
                isInitialLoadFinished = true
                notifyStateChangedOnMain()
            }
        }
    }

    fun getModelOrNull(): SmartLearningModel? = model

    fun isSensitiveEditor(info: EditorInfo?, capFlags: CapabilityFlags): Boolean {
        if (info == null) return true
        if (capFlags.has(CapabilityFlag.PasswordOrSensitive) ||
            capFlags.has(CapabilityFlag.Number) ||
            capFlags.has(CapabilityFlag.Dialable)
        ) {
            return true
        }
        if (info.imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)) {
            return true
        }
        val klass = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        if (klass == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }
        if (klass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                )
        ) {
            return true
        }
        return false
    }

    fun onStartEditorSession(
        packageName: String?,
        info: EditorInfo?,
        capFlags: CapabilityFlags,
        precedingTextSample: CharSequence?
    ) {
        currentPackageName = packageName.orEmpty()
        isCurrentSessionSensitive = isSensitiveEditor(info, capFlags)
        lastLivePreedit = ""
        lastAbortedPreedit = ""
        lastOnScreenCandidates = emptyList()
        pendingBypassedTopCandidate = null
        pendingExplicitChoiceText = null
        pendingExplicitDisplayPosition = 0
        if (isCurrentSessionSensitive) {
            liveContextWindow = emptyList()
            return
        }
        val m = model
        liveContextWindow = ChineseClauseTokenizer.extractTrailingContextWindow(
            precedingText = precedingTextSample,
            maxTokens = ContinualNeuralNetwork.MAX_CTX_WINDOW
        ) { word -> m?.isKnownDynamicWord(word) == true }
    }

    /**
     * Refreshes causal context from `getTextBeforeCursor` asynchronously when cursor jumps or
     * external text exists before typing begins.
     */
    fun refreshPrecedingCursorContext(precedingTextSample: CharSequence?) {
        if (isCurrentSessionSensitive || precedingTextSample == null) return
        val m = model
        liveContextWindow = ChineseClauseTokenizer.extractTrailingContextWindow(
            precedingText = precedingTextSample,
            maxTokens = ContinualNeuralNetwork.MAX_CTX_WINDOW
        ) { word -> m?.isKnownDynamicWord(word) == true }
    }

    fun onPreeditChanged(newPreedit: String, fromClientPreedit: Boolean = false) {
        if (isCurrentSessionSensitive) return
        val cleaned = newPreedit.trim()
        val curAlpha = PhoneticTypoMatcher.analyzePreedit(cleaned).normalizedAlpha
        // ClientPreeditEvent on Android is empty (PreeditMode::No) or CJK preview text (CommitPreview);
        // ignore it when it carries no alphabetic pinyin so it never clobbers InputPanelEvent's pinyin
        // or triggers false backspace-abort detections on normal forward keystrokes!
        if (fromClientPreedit && curAlpha.isEmpty()) return

        val prevAlpha = PhoneticTypoMatcher.analyzePreedit(lastLivePreedit).normalizedAlpha
        if (prevAlpha.length >= 2 && curAlpha.isNotEmpty() && curAlpha.length < prevAlpha.length) {
            lastAbortedPreedit = lastLivePreedit
            lastAbortedAtMs = System.currentTimeMillis()
        }
        if (curAlpha.isNotEmpty()) {
            lastLivePreedit = cleaned
        }
    }

    fun onCandidateExplicitlyTapped(
        displayPosition: Int,
        chosenText: String,
        displayedTopText: String?
    ) {
        if (isCurrentSessionSensitive) return
        if (displayPosition > 0 && chosenText.isNotBlank()) {
            pendingBypassedTopCandidate = displayedTopText?.takeIf { it.isNotBlank() && it != chosenText }
            pendingExplicitChoiceText = chosenText
            pendingExplicitDisplayPosition = displayPosition
        } else {
            pendingBypassedTopCandidate = null
            pendingExplicitChoiceText = null
            pendingExplicitDisplayPosition = 0
        }
    }

    fun hasUnseenLearnedCandidate(seenCandidates: Array<CandidateWord>): Boolean {
        val m = model ?: return false
        val aiPrefs = runCatching { AppPrefs.getInstance().ai }.getOrNull() ?: return false
        if (!aiPrefs.aiEnabled.getValue() || isCurrentSessionSensitive) return false
        val preedit = lastLivePreedit
        if (preedit.isEmpty()) return false
        return m.neuralNet.hasUnseenLearnedCandidateForPreedit(preedit, seenCandidates)
    }

    fun rerankCandidates(candidates: Array<CandidateWord>): RerankResult {
        val m = model
        val aiPrefs = runCatching { AppPrefs.getInstance().ai }.getOrNull()
        if (m == null ||
            aiPrefs == null ||
            !aiPrefs.aiEnabled.getValue() ||
            isCurrentSessionSensitive ||
            candidates.size <= 1
        ) {
            return RerankResult(candidates, IntArray(candidates.size) { it })
        }
        // Snapshot top on-screen candidates as contrastive hard negatives for the upcoming commit
        val snapLimit = min(candidates.size, 8)
        val snap = ArrayList<String>(snapLimit)
        for (i in 0 until snapLimit) snap.add(candidates[i].text)
        lastOnScreenCandidates = snap

        return m.rerankCandidates(
            candidates = candidates,
            contextWindow = liveContextWindow,
            packageName = currentPackageName,
            preeditRaw = lastLivePreedit,
            enableAppContext = aiPrefs.aiAppContextRerank.getValue()
        )
    }

    /**
     * Updates rolling context immediately for zero-latency neural next-word generation, while
     * dispatching analytical backpropagation asynchronously onto [trainScope] off the UI thread!
     */
    fun onTextCommittedAndPredict(committedRaw: String, preeditEmptyAfterCommit: Boolean): List<String> {
        val m = model ?: return emptyList()
        val aiPrefs = runCatching { AppPrefs.getInstance().ai }.getOrNull() ?: return emptyList()
        if (!aiPrefs.aiEnabled.getValue() || isCurrentSessionSensitive) {
            return emptyList()
        }

        val committed = committedRaw.trim()
        if (committed.isEmpty()) return emptyList()

        val canLearn = !aiPrefs.aiIncognitoPaused.getValue()
        val typoAdaptive = aiPrefs.aiTypoAdaptive.getValue()
        val committedPreedit = lastLivePreedit
        val abortedPreedit = if (
            lastAbortedPreedit.isNotEmpty() &&
            System.currentTimeMillis() - lastAbortedAtMs <= 4_500L
        ) {
            lastAbortedPreedit
        } else {
            ""
        }
        val onScreenSnap = lastOnScreenCandidates
        val explicitChoice = pendingExplicitChoiceText
        val explicitMatch = !explicitChoice.isNullOrEmpty() &&
            (explicitChoice == committed || committed.endsWith(explicitChoice))
        val bypassedTop = if (explicitMatch) pendingBypassedTopCandidate else null
        val explicitDepth = if (explicitMatch) pendingExplicitDisplayPosition else 0

        lastLivePreedit = ""
        lastAbortedPreedit = ""
        lastOnScreenCandidates = emptyList()
        pendingBypassedTopCandidate = null
        pendingExplicitChoiceText = null
        pendingExplicitDisplayPosition = 0

        if (SmartLearningModel.isLearnableWord(committed)) {
            val prevWindow = liveContextWindow
            // 1. Advance live context window immediately on main thread (< 15 µs)
            val newTokens = ChineseClauseTokenizer.segmentCommittedClause(committed) { m.isKnownDynamicWord(it) }
                .filter { SmartLearningModel.isLearnableWord(it) }
                .ifEmpty { listOf(committed) }
            val updatedWindow = (prevWindow + newTokens).takeLast(ContinualNeuralNetwork.MAX_CTX_WINDOW)
            liveContextWindow = updatedWindow

            // 2. Dispatch analytical backpropagation asynchronously off the UI thread!
            if (canLearn) {
                val pkgSnap = currentPackageName
                trainScope.launch {
                    // Wait for cold-start Keystore vault restore to complete so early typing right
                    // after an app update merges ON TOP OF historical memory instead of racing!
                    initialLoadJob?.join()
                    m.trainOnCommittedClause(
                        committedRaw = committed,
                        contextWindow = prevWindow,
                        packageName = pkgSnap,
                        committedPreeditRaw = committedPreedit,
                        abortedTypoPreeditRaw = abortedPreedit,
                        onScreenCandidates = onScreenSnap,
                        bypassedTopWord = bypassedTop,
                        explicitSelectionDepth = explicitDepth,
                        preeditConsumedCompletely = preeditEmptyAfterCommit,
                        enableTypoAdaptive = typoAdaptive,
                        canLearn = true
                    )
                    scheduleDebouncedSave()
                }
            }
        } else {
            if (committed.any { it in "。！？!?；;\n" }) {
                liveContextWindow = emptyList()
            }
            return emptyList()
        }

        if (!preeditEmptyAfterCommit || !aiPrefs.aiNextWordPrediction.getValue()) {
            return emptyList()
        }
        return m.predictNextWords(
            contextWindow = liveContextWindow,
            packageName = currentPackageName,
            limit = 6
        )
    }

    private fun scheduleDebouncedSave() {
        flushJob?.cancel()
        flushJob = ioScope.launch {
            delay(1_200L)
            initialLoadJob?.join()
            model?.saveToVaultIfDirty()
        }
    }

    /**
     * Immediately flushes any pending learned neural weights to disk on the serialized IO thread.
     * Invoked whenever the keyboard window hides or finishes an input session, ensuring zero loss
     * if the user immediately installs an APK update or if the OS freezes background processes!
     */
    fun flushAsync() {
        flushJob?.cancel()
        flushJob = ioScope.launch {
            initialLoadJob?.join()
            model?.saveToVaultIfDirty()
        }
    }

    fun flushSync() {
        flushJob?.cancel()
        if (isInitialLoadFinished) {
            model?.saveToVaultIfDirty()
        }
    }

    fun wipeAllMemory(preserveCustomLlm: Boolean = true) {
        flushJob?.cancel()
        liveContextWindow = emptyList()
        lastOnScreenCandidates = emptyList()
        lastAbortedPreedit = ""
        lastLivePreedit = ""
        pendingBypassedTopCandidate = null
        pendingExplicitChoiceText = null
        pendingExplicitDisplayPosition = 0
        model?.wipeAll(preserveCustomLlm = preserveCustomLlm)
        notifyStateChangedOnMain()
    }
}
