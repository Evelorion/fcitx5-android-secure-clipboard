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
        private const val RERANK_WINDOW = 16
        private const val ZIPF_RANK_PRIOR_BETA = 0.46f
        private const val TOP_OVERTAKE_MARGIN = 0.30f
        private const val MAX_TYPO_PAIRS = 128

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
     */
    fun trainOnCommittedClause(
        committedRaw: String,
        contextWindow: List<String>,
        packageName: String?,
        committedPreeditRaw: String = "",
        abortedTypoPreeditRaw: String = "",
        onScreenCandidates: List<String> = emptyList(),
        bypassedTopWord: String? = null,
        enableTypoAdaptive: Boolean = true,
        canLearn: Boolean = true
    ): List<String> {
        val text = committedRaw.trim()
        if (!isLearnableWord(text)) return contextWindow

        val tokens = ChineseClauseTokenizer.segmentCommittedClause(text) { isKnownDynamicWord(it) }
            .filter { isLearnableWord(it) }
            .ifEmpty { listOf(text) }

        val rolling = ArrayList<String>(contextWindow.takeLast(ContinualNeuralNetwork.MAX_CTX_WINDOW))
        val preeditAlpha = PhoneticTypoMatcher.analyzePreedit(committedPreeditRaw).normalizedAlpha

        for (i in tokens.indices) {
            val tok = tokens[i]
            if (canLearn) {
                val isSingleAtomic = (tokens.size == 1)
                val tokPreedit = if (isSingleAtomic) preeditAlpha else ""
                val distractors = if (isSingleAtomic) {
                    onScreenCandidates.filter { it != tok }
                } else {
                    emptyList()
                }
                val bypassed = if (isSingleAtomic) bypassedTopWord else null

                neuralNet.trainContinualStep(
                    contextTokens = rolling,
                    chosenWord = tok,
                    packageName = packageName,
                    preeditAlpha = tokPreedit,
                    onScreenNegatives = distractors,
                    bypassedTopWord = bypassed
                )

                // If user self-corrected a fuzzy pinyin or adjacent-key slip, train the phonetic
                // subword encoder directly on (abortedPreedit -> intendedWord) via backprop!
                if (isSingleAtomic && enableTypoAdaptive &&
                    abortedTypoPreeditRaw.isNotEmpty() && preeditAlpha.isNotEmpty()
                ) {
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
                            chosenWord = tok,
                            packageName = packageName,
                            preeditAlpha = abortedAlpha,
                            onScreenNegatives = distractors,
                            baseLr = 0.16f,
                            negativeSampleCount = 4
                        )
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
     * Neural Contextual Candidate Reranker (< 0.10 ms forward pass).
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
        val preeditAlpha = PhoneticTypoMatcher.analyzePreedit(preeditRaw).normalizedAlpha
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
            val rankPrior = -ZIPF_RANK_PRIOR_BETA * ln(1f + i.toFloat())
            scores[i] = rankPrior + neuralLogits[i]
        }

        val boxedOrder = Array(window) { it }
        boxedOrder.sortWith { a, b ->
            val aFullSpan = candLengths[a] >= topCodePoints
            val bFullSpan = candLengths[b] >= topCodePoints
            if (aFullSpan != bFullSpan && (a == 0 || b == 0 || topCodePoints >= 2)) {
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
            if (winnerLen < topCodePoints || !marginEnough) {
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

    fun onPreeditChanged(newPreedit: String) {
        if (isCurrentSessionSensitive) return
        val cleaned = newPreedit.trim()
        val prevAlpha = PhoneticTypoMatcher.analyzePreedit(lastLivePreedit).normalizedAlpha
        val curAlpha = PhoneticTypoMatcher.analyzePreedit(cleaned).normalizedAlpha
        if (prevAlpha.length >= 2 && curAlpha.length < prevAlpha.length) {
            lastAbortedPreedit = lastLivePreedit
            lastAbortedAtMs = System.currentTimeMillis()
        }
        if (cleaned.isNotEmpty()) {
            lastLivePreedit = cleaned
        }
    }

    fun onCandidateExplicitlyTapped(
        displayPosition: Int,
        chosenText: String,
        displayedTopText: String?
    ) {
        if (isCurrentSessionSensitive) return
        if (displayPosition > 0 && !displayedTopText.isNullOrBlank() && chosenText != displayedTopText) {
            pendingBypassedTopCandidate = displayedTopText
            pendingExplicitChoiceText = chosenText
        } else {
            pendingBypassedTopCandidate = null
            pendingExplicitChoiceText = null
        }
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
        val bypassedTop = if (pendingExplicitChoiceText == committed) pendingBypassedTopCandidate else null

        lastLivePreedit = ""
        lastAbortedPreedit = ""
        lastOnScreenCandidates = emptyList()
        pendingBypassedTopCandidate = null
        pendingExplicitChoiceText = null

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
        model?.wipeAll(preserveCustomLlm = preserveCustomLlm)
        notifyStateChangedOnMain()
    }
}
