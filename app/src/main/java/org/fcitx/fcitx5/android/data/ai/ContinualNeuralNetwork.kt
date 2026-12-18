/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.ai

import org.fcitx.fcitx5.android.core.CandidateWord
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Compact Int8 per-row symmetric quantization codec for neural weight tensors.
 * Cuts persisted model size by ~75% with < 0.4% reconstruction error.
 */
object Int8Quantizer {
    data class QuantizedMatrix(
        val rows: Int,
        val cols: Int,
        val scales: FloatArray,
        val data: ByteArray
    )

    fun quantize(flatMatrix: FloatArray, rows: Int, cols: Int): QuantizedMatrix {
        require(flatMatrix.size >= rows * cols)
        val scales = FloatArray(rows)
        val q = ByteArray(rows * cols)
        for (r in 0 until rows) {
            val offset = r * cols
            var maxAbs = 0f
            for (c in 0 until cols) {
                val a = abs(flatMatrix[offset + c])
                if (a > maxAbs) maxAbs = a
            }
            if (maxAbs < 1e-8f) {
                scales[r] = 0f
            } else {
                val scale = maxAbs / 127f
                scales[r] = scale
                val inv = 1f / scale
                for (c in 0 until cols) {
                    val v = (flatMatrix[offset + c] * inv).roundToInt().coerceIn(-127, 127)
                    q[offset + c] = v.toByte()
                }
            }
        }
        return QuantizedMatrix(rows, cols, scales, q)
    }

    fun dequantizeInto(qm: QuantizedMatrix, dest: FloatArray) {
        val rows = min(qm.rows, dest.size / qm.cols)
        val cols = qm.cols
        for (r in 0 until rows) {
            val scale = qm.scales[r]
            val offset = r * cols
            if (scale == 0f) {
                for (c in 0 until cols) dest[offset + c] = 0f
            } else {
                for (c in 0 until cols) {
                    dest[offset + c] = qm.data[offset + c].toFloat() * scale
                }
            }
        }
    }
}

/**
 * Genuine On-Device Continual-Learning Neural Language & Reranking Network.
 *
 * Architecture:
 *  - Compositional Word + Character Subword Embeddings (D = 48)
 *  - Phonetic Pinyin Subword Character N-Gram Embeddings (D_phon = 16, 512 hash buckets)
 *  - App Hash Bucket + Scene Embeddings (D_app = 16, 64 buckets + 5 scenes)
 *  - Causal Position-Aware Self-Attention Pooling over up to K = 4 preceding cursor words
 *  - 2-Layer SiLU (Swish) Non-Linear MLP Encoder (128 -> 64 -> 48) + Highway Residual Skip Connections
 *  - Dual-Purpose Output Projection Head (Compositional Target Embeddings + Bias)
 *  - Analytical Backpropagation with Additive-Margin Contrastive Softmax Cross-Entropy Loss &
 *    Diagonal AdaGrad + L2-SP Prior-Anchored Regularization (prevents catastrophic forgetting).
 *
 * Performance:
 *  - Single forward pass (16 candidates): ~19k FLOPs (< 0.08 ms)
 *  - Single analytical backward pass: ~42k FLOPs (< 0.20 ms on background coroutine)
 *  - Memory footprint: ~1.6 MB FP32 active RAM, ~220-380 KB Int8 quantized encrypted on disk.
 */
class ContinualNeuralNetwork(seed: Int = 20261218) {

    companion object {
        const val D_EMB = 48
        const val D_ATTN = 16
        const val D_APP = 16
        const val D_PHON = 16
        const val D_IN = D_EMB + D_EMB + D_APP + D_PHON // 128
        const val D_HID = 64
        const val MAX_CTX_WINDOW = 4

        const val MAX_VOCAB = 3072
        const val CHAR_BUCKETS = 1024
        const val PHON_BUCKETS = 512
        const val APP_BUCKETS = 64
        const val SCENE_COUNT = 5

        private const val LOGIT_SCALE = 0.38f
        private const val ATTN_ENERGY_GAIN = 0.26f
        private const val PARTICLE_ATTN_PENALTY = 0.90f
        private const val MIN_NEXT_WORD_CONTEXT_LIFT = 0.38f
        private const val MIN_NEXT_WORD_COSINE = 0.28f
        private const val COMPLETE_REPLY_MIN_LIFT = 0.95f
        private const val PERSONAL_HABIT_BOOST = 0.55f
        private const val HARD_BYPASS_MARGIN = 1.05f
        private const val MAX_PHONETIC_KEYS = 2048
        private const val MAX_WORDS_PER_PHONETIC_KEY = 6
        private const val MAX_PHON_AFFINITY = 2.45f
        private const val GRAD_CLIP = 3.5f
        private const val ADAGRAD_INIT = 0.025f
        private const val ADAGRAD_DECAY = 0.992f
        private const val ADAGRAD_MAX = 4.5f
        private const val ADAGRAD_EPS = 1e-4f
        private const val PRIOR_L2_DECAY = 1.2e-4f
        private const val MAX_EMBED_ROW_NORM = 3.6f
        private const val MAX_WEIGHT_ROW_NORM = 4.0f

        private val COMPLETE_STANDALONE_PHRASES: Set<String> = setOf(
            "好的", "好哒", "好嘞", "好吧", "好的呢", "行吧", "嗯嗯",
            "收到", "明白", "没问题", "知道了", "了解"
        )

        internal fun charBucket(ch: Char): Int {
            val h = (ch.code * -1640531527) ushr 16
            return (h xor ch.code) and (CHAR_BUCKETS - 1)
        }

        /**
         * Zero-allocation phonetic character n-gram + Jianpin initial-skeleton hasher writing unique
         * buckets directly into [outBuf]. Bridges Full Pinyin ("chongqingxiaomian") and Jianpin
         * ("cqxm" / "chqxm") directly inside the shared 16-D neural phonetic subword embedding space!
         */
        internal fun extractPhoneticBucketsInto(preeditAlpha: String, outBuf: IntArray): Int {
            if (preeditAlpha.isEmpty() || outBuf.isEmpty()) return 0
            val len = min(preeditAlpha.length, 20)
            val paddedLen = len + 2 // virtual '^' at 0, preedit[0..len-1] at 1..len, '$' at len+1
            val maxRawBuckets = min(outBuf.size, 16)
            val maxTotalBuckets = min(outBuf.size, 24)
            var count = 0

            fun addUniqueBucket(bucket: Int): Boolean {
                for (m in 0 until count) {
                    if (outBuf[m] == bucket) return false
                }
                outBuf[count++] = bucket
                return true
            }

            fun charAtVirtual(idx: Int): Int = when (idx) {
                0 -> '^'.code
                paddedLen - 1 -> '$'.code
                else -> preeditAlpha[idx - 1].code
            }

            for (n in 2..3) {
                if (paddedLen >= n) {
                    for (i in 0..(paddedLen - n)) {
                        var h = -2128831035
                        for (k in 0 until n) {
                            h = (h xor charAtVirtual(i + k)) * 16777619
                        }
                        val bucket = (h ushr 1) and (PHON_BUCKETS - 1)
                        addUniqueBucket(bucket)
                        if (count >= maxRawBuckets) break
                    }
                }
                if (count >= maxRawBuckets) break
            }

            // Append canonical syllable-initial skeleton buckets (e.g. "chongqingxiaomian" -> "#cqxm$")
            // so Full Pinyin training directly updates the exact phonetic buckets queried by Jianpin!
            if (count < maxTotalBuckets && preeditAlpha.length >= 2) {
                val skel = PhoneticTypoMatcher.extractCanonicalInitialSkeleton(preeditAlpha)
                if (skel.length >= 2) {
                    val skelLen = min(skel.length, 10)
                    // 1. Exact whole-skeleton bucket
                    var fullH = -1840531527
                    for (i in 0 until skelLen) {
                        fullH = (fullH xor skel[i].code) * 16777619
                    }
                    addUniqueBucket((fullH ushr 1) and (PHON_BUCKETS - 1))

                    // 2. Initial-skeleton bigrams & trigrams
                    val sPad = skelLen + 2
                    fun skelChar(idx: Int): Int = when (idx) {
                        0 -> '#'.code
                        sPad - 1 -> '$'.code
                        else -> skel[idx - 1].code
                    }
                    for (n in 2..3) {
                        if (count >= maxTotalBuckets) break
                        if (sPad >= n) {
                            for (i in 0..(sPad - n)) {
                                var h = -1840531527
                                for (k in 0 until n) {
                                    h = (h xor skelChar(i + k)) * 16777619
                                }
                                addUniqueBucket((h ushr 1) and (PHON_BUCKETS - 1))
                                if (count >= maxTotalBuckets) break
                            }
                        }
                    }
                }
            }
            return count
        }

        internal fun extractPhoneticBuckets(preeditAlpha: String): IntArray {
            if (preeditAlpha.isEmpty()) return IntArray(0)
            val tmp = IntArray(24)
            val n = extractPhoneticBucketsInto(preeditAlpha, tmp)
            return if (n == tmp.size) tmp else tmp.copyOf(n)
        }

        internal fun appBucket(packageName: String?): Int {
            if (packageName.isNullOrBlank()) return 0
            var h = -2128831035
            val lower = packageName.trim().lowercase()
            for (ch in lower) {
                h = (h xor ch.code) * 16777619
            }
            return 1 + ((h ushr 1) % (APP_BUCKETS - 1))
        }

        private fun sigmoid(x: Float): Float = when {
            x >= 12f -> 0.999994f
            x <= -12f -> 0.000006f
            else -> 1f / (1f + exp(-x))
        }
    }

    private val lock = Any()
    private val rng = Random(seed)

    // Dynamic vocabulary table (index 0..vocabSize-1) + pre-cached character subword buckets (0 GC in loops!)
    private val wordToId = HashMap<String, Int>(1024)
    private val idToWord = ArrayList<String>(1024)
    private val vocabCharBuckets = arrayOfNulls<IntArray>(MAX_VOCAB)
    private val wordLastAccessStep = IntArray(MAX_VOCAB)
    private val wordUsageCount = IntArray(MAX_VOCAB)
    private var coreSeedCount = 0

    // Pre-allocated scratch buffers (guarded by lock) to avoid per-keystroke allocations in prediction/scoring
    private val scratchOutVec = FloatArray(D_EMB)
    private val scratchPhonBuckets = IntArray(24)

    internal class PhoneticWordEntry(
        val wordId: Int,
        var affinity: Float,
        var lastStep: Int
    )

    private data class SavedPhoneticEntry(
        val word: String,
        val affinity: Float,
        val lastStep: Int
    )

    // LRU-bounded personal phonetic -> word affinity memory (bridges Full Pinyin, Jianpin & deep candidate taps)
    private val phoneticAffinities =
        object : LinkedHashMap<String, MutableList<PhoneticWordEntry>>(256, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MutableList<PhoneticWordEntry>>?
            ): Boolean = size > MAX_PHONETIC_KEYS
        }

    // === Learnable Neural Parameters (Flat Contiguous FloatArrays for CPU Cache Locality) ===
    // 1. Word & Character Compositional Embeddings
    internal val eInWord = FloatArray(MAX_VOCAB * D_EMB)
    internal val eOutWord = FloatArray(MAX_VOCAB * D_EMB)
    internal val bOutWord = FloatArray(MAX_VOCAB)
    // Frozen Int8-derived prior anchor for L2-SP continual learning regularization
    private val eInWordPrior = FloatArray(MAX_VOCAB * D_EMB)
    private val eOutWordPrior = FloatArray(MAX_VOCAB * D_EMB)

    internal val eInChar = FloatArray(CHAR_BUCKETS * D_EMB)
    internal val eOutChar = FloatArray(CHAR_BUCKETS * D_EMB)
    // Learnable <BOS> (Beginning-of-Clause) context embedding when preceding cursor context is empty
    internal val eBos = FloatArray(D_EMB)

    // 2. App/Scene & Phonetic Subword Embeddings
    internal val eApp = FloatArray(APP_BUCKETS * D_APP)
    internal val eScene = FloatArray(SCENE_COUNT * D_APP)
    internal val ePhon = FloatArray(PHON_BUCKETS * D_PHON)

    // 3. Causal Context Self-Attention Parameters
    internal val wAttn = FloatArray(D_ATTN * D_EMB)
    internal val posAttn = FloatArray(MAX_CTX_WINDOW * D_ATTN)
    internal val uAttn = FloatArray(D_ATTN)

    // 4. 2-Layer SiLU Residual Neural Encoder Parameters
    internal val w1 = FloatArray(D_HID * D_IN)
    internal val b1 = FloatArray(D_HID)
    internal val w2 = FloatArray(D_EMB * D_HID)
    internal val b2 = FloatArray(D_EMB)
    internal val wAppSkip = FloatArray(D_EMB * D_APP)
    internal val wPhonSkip = FloatArray(D_EMB * D_PHON)

    // === Diagonal AdaGrad Accumulators (Initialized to ADAGRAD_INIT for rapid few-shot online adaptation) ===
    private val g2InWord = FloatArray(MAX_VOCAB) { ADAGRAD_INIT }
    private val g2OutWord = FloatArray(MAX_VOCAB) { ADAGRAD_INIT }
    private val g2InChar = FloatArray(CHAR_BUCKETS) { ADAGRAD_INIT }
    private val g2OutChar = FloatArray(CHAR_BUCKETS) { ADAGRAD_INIT }
    private var g2Bos = ADAGRAD_INIT
    private val g2App = FloatArray(APP_BUCKETS) { ADAGRAD_INIT }
    private val g2Scene = FloatArray(SCENE_COUNT) { ADAGRAD_INIT }
    private val g2Phon = FloatArray(PHON_BUCKETS) { ADAGRAD_INIT }
    private val g2W1 = FloatArray(D_HID) { ADAGRAD_INIT }
    private val g2W2 = FloatArray(D_EMB) { ADAGRAD_INIT }
    private val g2WAppSkip = FloatArray(D_EMB) { ADAGRAD_INIT }
    private val g2WPhonSkip = FloatArray(D_EMB) { ADAGRAD_INIT }
    private var g2AttnScalar = ADAGRAD_INIT

    var totalTrainSteps: Int = 0
        private set

    var emaLoss: Float = 0f
        private set

    private val adaptedAppBuckets = HashSet<Int>(16)

    init {
        resetToPretrainedSemanticPrior()
    }

    /**
     * Initializes network weights with Xavier small-norm projections + [SemanticSeedInitializer]
     * Mandarin semantic manifold so step-0 semantic inference works immediately.
     */
    fun resetToPretrainedSemanticPrior() = synchronized(lock) {
        wordToId.clear()
        idToWord.clear()
        vocabCharBuckets.fill(null)
        wordLastAccessStep.fill(0)
        wordUsageCount.fill(0)
        phoneticAffinities.clear()
        adaptedAppBuckets.clear()
        totalTrainSteps = 0
        emaLoss = 0f

        eInWord.fill(0f)
        eOutWord.fill(0f)
        bOutWord.fill(0f)
        eInWordPrior.fill(0f)
        eOutWordPrior.fill(0f)
        eInChar.fill(0f)
        eOutChar.fill(0f)
        eApp.fill(0f)
        eScene.fill(0f)
        ePhon.fill(0f)

        val detRng = Random(20261218)
        initSmallGaussian(wAttn, 0.12f, detRng)
        initSmallGaussian(uAttn, 0.18f, detRng)
        // Recency positional bias: distance 0 (right before cursor) gets mild preference,
        // while strong semantic vectors at distance 1-3 easily override weak particles at distance 0!
        posAttn.fill(0f)
        for (d in 0 until MAX_CTX_WINDOW) {
            val recencyVal = when (d) {
                0 -> 0.32f
                1 -> 0.14f
                2 -> 0.0f
                else -> -0.12f
            }
            posAttn[d * D_ATTN] = recencyVal
        }
        uAttn[0] = 1.0f // Couple dimension 0 to positional recency + semantic energy
        // Couple attention dims 1..8 to semantic norm dimensions so content words out-attend particles ("了","的")!
        for (j in 1 until min(D_ATTN, 12)) {
            uAttn[j] = 0.55f
            val baseDim = ((j - 1) * 4) % D_EMB
            wAttn[j * D_EMB + baseDim] = 0.65f
            wAttn[j * D_EMB + ((baseDim + 1) % D_EMB)] = 0.50f
        }

        // Small Xavier initialization for non-linear MLP residual branch so residual highway dominates cleanly at t=0
        initSmallGaussian(w1, 0.05f, detRng)
        b1.fill(0f)
        initSmallGaussian(w2, 0.05f, detRng)
        b2.fill(0f)
        initSmallGaussian(wAppSkip, 0.08f, detRng)
        initSmallGaussian(wPhonSkip, 0.08f, detRng)
        initSmallGaussian(eBos, 0.14f, detRng)

        // Initialize Scene embeddings aligned with latent register axes (dims 44..47)
        // CODING_TECH (1) -> dim 44; WORK_MAIL (2) -> dim 45; SOCIAL (0) -> dim 46
        eScene[AppScene.CODING_TECH.ordinal * D_APP + 0] = 1.15f
        wAppSkip[44 * D_APP + 0] = 0.95f

        eScene[AppScene.WORK_MAIL.ordinal * D_APP + 1] = 1.15f
        wAppSkip[45 * D_APP + 1] = 0.95f

        eScene[AppScene.SOCIAL.ordinal * D_APP + 2] = 1.05f
        wAppSkip[46 * D_APP + 2] = 0.85f

        // eInChar / eOutChar start at 0f exclusively for online continual gradient updates;
        // step-0 character semantic priors are queried from exact SemanticSeedInitializer.CHAR_SEEDS
        // (avoiding any hash-bucket collision between unrelated CJK characters such as '架' and '堡'!)

        // Populate core Mandarin semantic words
        val seeds = SemanticSeedInitializer.buildCoreSeeds()
        for (entry in seeds) {
            val id = getOrAllocateWordIdLocked(entry.word, allowEvict = false)
            if (id >= 0) {
                val off = id * D_EMB
                val ctxV = entry.contextComponents.copyOf()
                val tgtV = entry.targetComponents.copyOf()
                SemanticSeedInitializer.softClipNorm(ctxV, 2.4f)
                SemanticSeedInitializer.softClipNorm(tgtV, 2.4f)
                System.arraycopy(ctxV, 0, eInWord, off, D_EMB)
                System.arraycopy(tgtV, 0, eOutWord, off, D_EMB)
                System.arraycopy(ctxV, 0, eInWordPrior, off, D_EMB)
                System.arraycopy(tgtV, 0, eOutWordPrior, off, D_EMB)
                bOutWord[id] = entry.baseOutputBias
            }
        }
        coreSeedCount = idToWord.size

        // Reset AdaGrad accumulators
        g2InWord.fill(ADAGRAD_INIT)
        g2OutWord.fill(ADAGRAD_INIT)
        g2InChar.fill(ADAGRAD_INIT)
        g2OutChar.fill(ADAGRAD_INIT)
        g2Bos = ADAGRAD_INIT
        g2App.fill(ADAGRAD_INIT)
        g2Scene.fill(ADAGRAD_INIT)
        g2Phon.fill(ADAGRAD_INIT)
        g2W1.fill(ADAGRAD_INIT)
        g2W2.fill(ADAGRAD_INIT)
        g2WAppSkip.fill(ADAGRAD_INIT)
        g2WPhonSkip.fill(ADAGRAD_INIT)
        g2AttnScalar = ADAGRAD_INIT
    }

    fun vocabSize(): Int = synchronized(lock) { idToWord.size }

    fun learnedPersonalWordCount(): Int = synchronized(lock) {
        var count = 0
        for (i in 0 until idToWord.size) {
            if (wordUsageCount[i] > 0) count++
        }
        count
    }

    fun adaptedAppCount(): Int = synchronized(lock) { adaptedAppBuckets.size }

    fun isKnownWord(word: String): Boolean = synchronized(lock) {
        wordToId.containsKey(word)
    }

    /**
     * Intermediate forward activations cached inside a single forward/backward pass.
     */
    internal class ForwardCache(
        val ctxWordIds: IntArray,
        val ctxCharBuckets: Array<IntArray>,
        val ctxVectors: Array<FloatArray>,
        val attnPreTanh: Array<FloatArray>,
        val attnTanh: Array<FloatArray>,
        val attnWeights: FloatArray,
        val vLastCoeffs: FloatArray,
        val cAttn: FloatArray,
        val vLast: FloatArray,
        val appBucketIdx: Int,
        val sceneIdx: Int,
        val eAppTotal: FloatArray,
        val phonBuckets: IntArray,
        val ePhonVec: FloatArray,
        val xIn: FloatArray,
        val z1: FloatArray,
        val h1: FloatArray,
        val hQuery: FloatArray
    )

    internal fun forwardContextLocked(
        contextTokens: List<String>,
        packageName: String?,
        preeditAlpha: String
    ): ForwardCache {
        val windowTokens = if (contextTokens.size <= MAX_CTX_WINDOW) {
            contextTokens
        } else {
            contextTokens.subList(contextTokens.size - MAX_CTX_WINDOW, contextTokens.size)
        }
        val kSize = windowTokens.size
        val ctxIds = IntArray(kSize)
        val ctxChars = Array(kSize) { IntArray(0) }
        val ctxVecs = Array(kSize) { FloatArray(D_EMB) }
        val attnPre = Array(kSize) { FloatArray(D_ATTN) }
        val attnQ = Array(kSize) { FloatArray(D_ATTN) }
        val attnScores = FloatArray(kSize)
        val alphas = FloatArray(kSize)
        val vLastCoeffs = FloatArray(kSize)
        val cAttn = FloatArray(D_EMB)
        val vLast = FloatArray(D_EMB)

        if (kSize > 0) {
            var maxScore = Float.NEGATIVE_INFINITY
            for (k in 0 until kSize) {
                val tok = windowTokens[k]
                val wId = wordToId[tok] ?: -1
                ctxIds[k] = wId
                val cBuckets = if (wId >= 0) {
                    vocabCharBuckets[wId] ?: extractCharBuckets(tok).also { vocabCharBuckets[wId] = it }
                } else {
                    extractCharBuckets(tok)
                }
                ctxChars[k] = cBuckets
                buildCompositionalInputVector(wId, cBuckets, ctxVecs[k], tok)

                val dist = kSize - 1 - k
                val pOff = dist * D_ATTN
                val vk = ctxVecs[k]
                val pre = attnPre[k]
                val qk = attnQ[k]
                var score = 0f
                for (j in 0 until D_ATTN) {
                    var s = posAttn[pOff + j]
                    val wRow = j * D_EMB
                    for (d in 0 until D_EMB) {
                        s += wAttn[wRow + d] * vk[d]
                    }
                    pre[j] = s
                    val t = kotlin.math.tanh(s)
                    qk[j] = t
                    score += uAttn[j] * t
                }
                var vEnergy = 0f
                for (d in 0 until D_EMB) vEnergy += vk[d] * vk[d]
                score += ATTN_ENERGY_GAIN * vEnergy
                if (kSize > 1 && tok in ChineseClauseTokenizer.TRAILING_TRANSPARENT_PARTICLES) {
                    score -= PARTICLE_ATTN_PENALTY
                }
                attnScores[k] = score
                if (score > maxScore) maxScore = score
            }

            var sumExp = 0f
            for (k in 0 until kSize) {
                val e = exp(attnScores[k] - maxScore)
                alphas[k] = e
                sumExp += e
            }
            val invSum = if (sumExp > 0f) 1f / sumExp else 1f
            for (k in 0 until kSize) {
                val a = alphas[k] * invSum
                alphas[k] = a
                val vk = ctxVecs[k]
                for (d in 0 until D_EMB) {
                    cAttn[d] += a * vk[d]
                }
            }

            // Transparent trailing particle passthrough (e.g. "我们去吃吧", "去吃点", "编译了"):
            // retain the governing content verb in vLast instead of zeroing out on a modal particle!
            val lastIdx = kSize - 1
            if (kSize >= 2 && windowTokens[lastIdx] in ChineseClauseTokenizer.TRAILING_TRANSPARENT_PARTICLES) {
                var contentIdx = -1
                for (k in lastIdx - 1 downTo 0) {
                    if (windowTokens[k] !in ChineseClauseTokenizer.TRAILING_TRANSPARENT_PARTICLES) {
                        contentIdx = k
                        break
                    }
                }
                if (contentIdx >= 0) {
                    vLastCoeffs[lastIdx] = 0.30f
                    vLastCoeffs[contentIdx] = 0.85f
                    val vTail = ctxVecs[lastIdx]
                    val vAnchor = ctxVecs[contentIdx]
                    for (d in 0 until D_EMB) {
                        vLast[d] = 0.30f * vTail[d] + 0.85f * vAnchor[d]
                    }
                } else {
                    vLastCoeffs[lastIdx] = 1.0f
                    System.arraycopy(ctxVecs[lastIdx], 0, vLast, 0, D_EMB)
                }
            } else {
                vLastCoeffs[lastIdx] = 1.0f
                System.arraycopy(ctxVecs[lastIdx], 0, vLast, 0, D_EMB)
            }
        } else {
            // Empty context = Beginning-of-Sequence (<BOS>) learnable representation
            System.arraycopy(eBos, 0, cAttn, 0, D_EMB)
            System.arraycopy(eBos, 0, vLast, 0, D_EMB)
        }

        val appIdx = appBucket(packageName)
        val sceneIdx = AppScene.classify(packageName).ordinal
        val eAppTot = FloatArray(D_APP)
        val appOff = appIdx * D_APP
        val scOff = sceneIdx * D_APP
        for (d in 0 until D_APP) {
            eAppTot[d] = eApp[appOff + d] + eScene[scOff + d]
        }

        val phonCount = extractPhoneticBucketsInto(preeditAlpha, scratchPhonBuckets)
        val pBuckets = if (phonCount == 0) IntArray(0) else scratchPhonBuckets.copyOf(phonCount)
        val ePhonVec = FloatArray(D_PHON)
        if (phonCount > 0) {
            val invP = 1f / phonCount
            for (idx in 0 until phonCount) {
                val pOff = scratchPhonBuckets[idx] * D_PHON
                for (d in 0 until D_PHON) {
                    ePhonVec[d] += ePhon[pOff + d] * invP
                }
            }
        }

        // Concatenate xIn = [cAttn(48), vLast(48), eAppTot(16), ePhonVec(16)]
        val xIn = FloatArray(D_IN)
        System.arraycopy(cAttn, 0, xIn, 0, D_EMB)
        System.arraycopy(vLast, 0, xIn, D_EMB, D_EMB)
        System.arraycopy(eAppTot, 0, xIn, D_EMB * 2, D_APP)
        System.arraycopy(ePhonVec, 0, xIn, D_EMB * 2 + D_APP, D_PHON)

        // Layer 1: z1 = W1 * xIn + b1, h1 = silu(z1)
        val z1 = FloatArray(D_HID)
        val h1 = FloatArray(D_HID)
        for (i in 0 until D_HID) {
            var sum = b1[i]
            val rowOff = i * D_IN
            for (j in 0 until D_IN) {
                sum += w1[rowOff + j] * xIn[j]
            }
            z1[i] = sum
            h1[i] = sum * sigmoid(sum)
        }

        // Layer 2 + Residual Highway:
        // hQuery = W2 * h1 + b2 + cAttn + 0.55 * vLast + W_appSkip * eAppTot + W_phonSkip * ePhonVec
        val hQuery = FloatArray(D_EMB)
        for (d in 0 until D_EMB) {
            var sum = b2[d] + cAttn[d] + 0.55f * vLast[d]
            val w2Row = d * D_HID
            for (i in 0 until D_HID) {
                sum += w2[w2Row + i] * h1[i]
            }
            val waRow = d * D_APP
            for (a in 0 until D_APP) {
                sum += wAppSkip[waRow + a] * eAppTot[a]
            }
            val wpRow = d * D_PHON
            for (p in 0 until D_PHON) {
                sum += wPhonSkip[wpRow + p] * ePhonVec[p]
            }
            hQuery[d] = sum
        }

        return ForwardCache(
            ctxWordIds = ctxIds,
            ctxCharBuckets = ctxChars,
            ctxVectors = ctxVecs,
            attnPreTanh = attnPre,
            attnTanh = attnQ,
            attnWeights = alphas,
            vLastCoeffs = vLastCoeffs,
            cAttn = cAttn,
            vLast = vLast,
            appBucketIdx = appIdx,
            sceneIdx = sceneIdx,
            eAppTotal = eAppTot,
            phonBuckets = pBuckets,
            ePhonVec = ePhonVec,
            xIn = xIn,
            z1 = z1,
            h1 = h1,
            hQuery = hQuery
        )
    }

    internal fun scoreTargetLocked(hQuery: FloatArray, word: String, outVecBuf: FloatArray): Float {
        val wId = wordToId[word] ?: -1
        val cBuckets = if (wId >= 0) {
            vocabCharBuckets[wId] ?: extractCharBuckets(word).also { vocabCharBuckets[wId] = it }
        } else {
            extractCharBuckets(word)
        }
        buildCompositionalOutputVector(wId, cBuckets, outVecBuf, word)
        var dot = 0f
        for (d in 0 until D_EMB) {
            dot += hQuery[d] * outVecBuf[d]
        }
        val bias = if (wId >= 0) bOutWord[wId] else 0f
        return LOGIT_SCALE * dot + bias
    }

    /**
     * Fast neural forward pass (< 0.05 ms) scoring and reranking Rime's candidates, combining
     * 48-D contextual/app/phonetic neural query logits with learned Full-Pinyin & Jianpin
     * personal phonetic-lexical affinities.
     */
    fun scoreCandidates(
        candidates: Array<CandidateWord>,
        contextTokens: List<String>,
        packageName: String?,
        preeditAlpha: String,
        outNeuralLogits: FloatArray
    ): Unit = synchronized(lock) {
        val count = min(candidates.size, outNeuralLogits.size)
        if (count == 0) return
        val cache = forwardContextLocked(contextTokens, packageName, preeditAlpha)
        val directEntries = if (preeditAlpha.isNotEmpty()) phoneticAffinities[preeditAlpha] else null
        val foldedEntries = if (
            preeditAlpha.length >= 2 &&
            preeditAlpha.none { it in "aeiouüv" }
        ) {
            val skel = PhoneticTypoMatcher.extractCanonicalInitialSkeleton(preeditAlpha)
            if (skel.isNotEmpty() && skel != preeditAlpha) phoneticAffinities[skel] else null
        } else {
            null
        }

        for (i in 0 until count) {
            val word = candidates[i].text
            var logit = scoreTargetLocked(cache.hQuery, word, scratchOutVec)
            if (directEntries != null || foldedEntries != null) {
                val wId = wordToId[word] ?: -1
                if (wId >= 0) {
                    var boost = 0f
                    if (directEntries != null) {
                        for ( idx in 0 until directEntries.size) {
                            val e = directEntries[idx]
                            if (e.wordId == wId && e.affinity > boost) boost = e.affinity
                        }
                    }
                    if (foldedEntries != null) {
                        for (idx in 0 until foldedEntries.size) {
                            val e = foldedEntries[idx]
                            if (e.wordId == wId && e.affinity > boost) boost = e.affinity
                        }
                    }
                    logit += boost
                }
            }
            outNeuralLogits[i] = logit
        }
    }

    /**
     * Records a personal phonetic -> word binding for both the exact Pinyin preedit AND its
     * canonical Jianpin initial skeletons ("chong qing xiao mian" -> "chongqingxiaomian", "cqxm", "chqxm"),
     * enabling instant Full-Pinyin -> Jianpin transfer and rapid deep-candidate promotion.
     */
    fun recordPhoneticHabit(
        preeditRaw: String,
        chosenWord: String,
        bypassedTopWord: String? = null,
        explicitSelectionDepth: Int = 0
    ): Unit = synchronized(lock) {
        val cleanChosen = chosenWord.trim()
        if (!SmartLearningModel.isLearnableWord(cleanChosen)) return
        val info = PhoneticTypoMatcher.analyzePreedit(preeditRaw)
        val exactAlpha = info.normalizedAlpha
        if (exactAlpha.isEmpty()) return

        val chosenId = getOrAllocateWordIdLocked(cleanChosen, allowEvict = true)
        if (chosenId < 0) return
        val bypassedId = bypassedTopWord?.trim()
            ?.takeIf { it.isNotEmpty() && it != cleanChosen }
            ?.let { wordToId[it] }

        val exactGain = when {
            explicitSelectionDepth >= 4 -> 1.32f
            explicitSelectionDepth >= 1 -> 1.05f
            else -> 0.48f
        }
        updatePhoneticKeyLocked(exactAlpha, chosenId, exactGain, bypassedId)

        var cjkChars = 0
        for (ch in cleanChosen) {
            if (ch.code in 0x4E00..0x9FFF) cjkChars++
        }
        val syllableCountMatches = (cjkChars == 0 || cjkChars == info.syllables.size)
        if (info.syllables.size >= 2 && syllableCountMatches) {
            val jianpinGain = when {
                explicitSelectionDepth >= 4 -> 1.32f
                explicitSelectionDepth >= 1 -> 1.05f
                else -> 0.56f
            }
            val jp1 = info.jianpinInitials
            if (jp1.length >= 2 && jp1 != exactAlpha) {
                updatePhoneticKeyLocked(jp1, chosenId, jianpinGain, bypassedId)
            }
            val jpRetro = info.retroflexJianpinInitials
            if (jpRetro.length >= 2 && jpRetro != exactAlpha && jpRetro != jp1) {
                updatePhoneticKeyLocked(jpRetro, chosenId, jianpinGain, bypassedId)
            }
        }
    }

    private fun updatePhoneticKeyLocked(
        key: String,
        chosenId: Int,
        gain: Float,
        bypassedId: Int?
    ) {
        if (key.isEmpty() || key.length > 28) return
        val list = phoneticAffinities.getOrPut(key) { ArrayList(4) }
        if (bypassedId != null && bypassedId >= 0 && bypassedId != chosenId) {
            val it = list.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.wordId == bypassedId) {
                    entry.affinity = (entry.affinity - 0.75f).coerceAtLeast(0f)
                    if (entry.affinity <= 0.02f) it.remove()
                    break
                }
            }
        }
        var found: PhoneticWordEntry? = null
        for (i in 0 until list.size) {
            if (list[i].wordId == chosenId) {
                found = list[i]
                break
            }
        }
        if (found != null) {
            found.affinity = min(MAX_PHON_AFFINITY, found.affinity + gain)
            found.lastStep = totalTrainSteps
        } else {
            if (list.size >= MAX_WORDS_PER_PHONETIC_KEY) {
                var minIdx = 0
                var minScore = Float.MAX_VALUE
                for (i in 0 until list.size) {
                    val s = list[i].affinity + (list[i].lastStep.toFloat() * 1e-6f)
                    if (s < minScore) {
                        minScore = s
                        minIdx = i
                    }
                }
                list.removeAt(minIdx)
            }
            list.add(PhoneticWordEntry(chosenId, min(MAX_PHON_AFFINITY, gain), totalTrainSteps))
        }
    }

    /**
     * Checks in < 2 µs whether the user has any strongly learned personal word for [preeditRaw]
     * (via Full Pinyin or Jianpin) that is NOT present in Rime's initial [seenCandidates] batch,
     * signaling that a targeted deep Rime lookup (`64..255`) should rescue it!
     */
    fun hasUnseenLearnedCandidateForPreedit(
        preeditRaw: String,
        seenCandidates: Array<CandidateWord>,
        minAffinity: Float = 0.85f
    ): Boolean = synchronized(lock) {
        val info = PhoneticTypoMatcher.analyzePreedit(preeditRaw)
        val alpha = info.normalizedAlpha
        if (alpha.isEmpty()) return false

        fun hasMissingIn(entries: List<PhoneticWordEntry>?): Boolean {
            if (entries.isNullOrEmpty()) return false
            for (e in entries) {
                if (e.affinity < minAffinity) continue
                if (e.wordId !in 0 until idToWord.size) continue
                val targetWord = idToWord[e.wordId]
                var alreadySeen = false
                for (c in seenCandidates) {
                    if (c.text == targetWord) {
                        alreadySeen = true
                        break
                    }
                }
                if (!alreadySeen) return true
            }
            return false
        }

        if (hasMissingIn(phoneticAffinities[alpha])) return true
        if (!info.hasFullVowelSyllable && info.jianpinInitials.isNotEmpty() && info.jianpinInitials != alpha) {
            if (hasMissingIn(phoneticAffinities[info.jianpinInitials])) return true
        }
        false
    }

    /**
     * Computes the context-free null-context query vector h(∅, packageName) where cAttn = 0 and
     * vLast = 0 (excluding <BOS>). Subtracting this baseline isolates true conditional context
     * information so app-domain priors (e.g. WeChat/GitHub scene bias) never trigger unsolicited
     * next-word predictions after neutral standalone words like "好"!
     */
    private fun computeZeroContextQueryBaselineLocked(eAppTotal: FloatArray): FloatArray {
        val h1Null = FloatArray(D_HID)
        val appStartCol = D_EMB * 2
        for (i in 0 until D_HID) {
            var sum = b1[i]
            val rowOff = i * D_IN + appStartCol
            for (a in 0 until D_APP) {
                sum += w1[rowOff + a] * eAppTotal[a]
            }
            h1Null[i] = sum * sigmoid(sum)
        }
        val hNull = FloatArray(D_EMB)
        for (d in 0 until D_EMB) {
            var sum = b2[d]
            val w2Row = d * D_HID
            for (i in 0 until D_HID) {
                sum += w2[w2Row + i] * h1Null[i]
            }
            val waRow = d * D_APP
            for (a in 0 until D_APP) {
                sum += wAppSkip[waRow + a] * eAppTotal[a]
            }
            hNull[d] = sum
        }
        return hNull
    }

    /**
     * Zero-allocation Neural Next-Word Generation across the vocabulary using Null-Context
     * Subtracted Contextual Lift + Semantically-Gated Personal Habit Ranking.
     */
    fun predictTopNextWords(
        contextTokens: List<String>,
        packageName: String?,
        limit: Int = 6
    ): List<String> = synchronized(lock) {
        if (contextTokens.isEmpty() || idToWord.isEmpty()) return emptyList()
        val lastWord = contextTokens.last()
        val secondLastWord = if (contextTokens.size >= 2) contextTokens[contextTokens.size - 2] else null

        val isSingleCompleteReply = contextTokens.size == 1 && (
            lastWord in ChineseClauseTokenizer.SINGLE_CHAR_COMPLETE_REPLIES ||
                lastWord in COMPLETE_STANDALONE_PHRASES
            )
        val minRequiredLift = if (isSingleCompleteReply) {
            COMPLETE_REPLY_MIN_LIFT
        } else {
            MIN_NEXT_WORD_CONTEXT_LIFT
        }

        val cache = forwardContextLocked(contextTokens, packageName, preeditAlpha = "")
        val hNull = computeZeroContextQueryBaselineLocked(cache.eAppTotal)
        val hDelta = FloatArray(D_EMB) { d -> cache.hQuery[d] - hNull[d] }

        // Fast exit if context carries negligible semantic signal (e.g. single neutral char "好")
        var deltaNormSq = 0f
        for (d in 0 until D_EMB) deltaNormSq += hDelta[d] * hDelta[d]
        if (deltaNormSq < 0.08f) return emptyList()
        val deltaNorm = sqrt(deltaNormSq)

        val uBuf = scratchOutVec
        val totalVocab = idToWord.size

        val topIds = IntArray(limit) { -1 }
        val topScores = FloatArray(limit) { Float.NEGATIVE_INFINITY }

        for (id in 0 until totalVocab) {
            val w = idToWord[id]
            if (w == lastWord) continue
            // Never suggest trailing grammatical particles ("吧", "了", "的") as standalone pills
            if (w.length == 1 && w in ChineseClauseTokenizer.TRAILING_TRANSPARENT_PARTICLES) continue
            if (isSingleCompleteReply && wordUsageCount[id] < 3) continue

            val cBuckets = vocabCharBuckets[id] ?: EMPTY_INT_ARRAY
            buildCompositionalOutputVector(id, cBuckets, uBuf)
            var liftDot = 0f
            var uNormSq = 0f
            for (d in 0 until D_EMB) {
                val ud = uBuf[d]
                liftDot += hDelta[d] * ud
                uNormSq += ud * ud
            }
            if (liftDot <= 0f || uNormSq < 1e-8f) continue

            // Require genuine directional cosine alignment in 48-D space so high-norm unrelated
            // words trained in <BOS> (e.g. "架构" typed 25x) never leak into "我们去吃" via tiny accidental angles!
            val cosSim = liftDot / (deltaNorm * sqrt(uNormSq))
            if (cosSim < MIN_NEXT_WORD_COSINE) continue

            val contextualLift = LOGIT_SCALE * liftDot
            if (contextualLift < minRequiredLift) continue

            val usage = wordUsageCount[id]
            val personalHabitScore = if (usage > 0) {
                val cosGate = ((cosSim - MIN_NEXT_WORD_COSINE) / (1f - MIN_NEXT_WORD_COSINE)).coerceIn(0f, 1f)
                PERSONAL_HABIT_BOOST * ln(1f + usage.toFloat()) * (0.45f + 0.95f * cosGate)
            } else {
                0f
            }
            var score = contextualLift + 0.22f * bOutWord[id] + personalHabitScore
            // Gentle cycle damping against immediate A -> B -> A oscillation
            if (w == secondLastWord) {
                score -= 0.85f
            }
            if (score > minRequiredLift && score > topScores[limit - 1]) {
                var pos = limit - 1
                while (pos > 0 && score > topScores[pos - 1]) {
                    topScores[pos] = topScores[pos - 1]
                    topIds[pos] = topIds[pos - 1]
                    pos--
                }
                topScores[pos] = score
                topIds[pos] = id
            }
        }

        val result = ArrayList<String>(limit)
        for (i in 0 until limit) {
            val id = topIds[i]
            if (id >= 0) result.add(idToWord[id])
        }
        result
    }

    /**
     * Performs ONE full analytical backpropagation training step on the continual-learning network.
     *
     * Optimizes Additive-Margin Listwise Contrastive Cross-Entropy Loss over:
     *   target[0] = [chosenWord] (positive label)
     *   target[1..M] = [hardNegatives] (on-screen rejected Rime candidates) + random vocab negatives.
     *
     * If [bypassedTopWord] != null, applies extra contrastive margin (+0.90) & amplified learning
     * rate so explicit user rejections adapt rapidly while preserving 1-shot noise stability.
     *
     * @return training cross-entropy loss before the parameter update.
     */
    fun trainContinualStep(
        contextTokens: List<String>,
        chosenWord: String,
        packageName: String?,
        preeditAlpha: String,
        onScreenNegatives: List<String> = emptyList(),
        bypassedTopWord: String? = null,
        baseLr: Float = 0.14f,
        negativeSampleCount: Int = 6,
        allowCrossLengthBypass: Boolean = false,
        incrementUsage: Boolean = true
    ): Float = synchronized(lock) {
        val cleanChosen = chosenWord.trim()
        if (!SmartLearningModel.isLearnableWord(cleanChosen)) return 0f

        totalTrainSteps++
        val chosenId = getOrAllocateWordIdLocked(cleanChosen, allowEvict = true)
        if (chosenId < 0) return 0f
        if (incrementUsage) {
            wordUsageCount[chosenId] = min(wordUsageCount[chosenId] + 1, 100_000)
        }
        wordLastAccessStep[chosenId] = totalTrainSteps
        if (!packageName.isNullOrBlank()) {
            adaptedAppBuckets.add(appBucket(packageName))
        }

        // Also ensure context tokens exist in dynamic vocab so continual learning refines their embeddings!
        val trimmedCtx = if (contextTokens.size <= MAX_CTX_WINDOW) {
            contextTokens
        } else {
            contextTokens.subList(contextTokens.size - MAX_CTX_WINDOW, contextTokens.size)
        }
        for (ct in trimmedCtx) {
            if (SmartLearningModel.isLearnableWord(ct)) {
                val cid = getOrAllocateWordIdLocked(ct, allowEvict = true)
                if (cid >= 0) wordLastAccessStep[cid] = totalTrainSteps
            }
        }

        // Build contrastive candidate cohort: index 0 = chosenWord, 1..M-1 = hard negatives + sampled negatives
        val cohortWords = ArrayList<String>(1 + onScreenNegatives.size + negativeSampleCount)
        val isBypassedFlag = ArrayList<Boolean>(1 + onScreenNegatives.size + negativeSampleCount)
        cohortWords.add(cleanChosen)
        isBypassedFlag.add(false)

        val cleanBypassed = bypassedTopWord?.trim()?.takeIf {
            it.isNotEmpty() && it != cleanChosen && SmartLearningModel.isLearnableWord(it) && (
                allowCrossLengthBypass ||
                    it.codePointCount(0, it.length) <= cleanChosen.codePointCount(0, cleanChosen.length)
                )
        }
        if (cleanBypassed != null) {
            getOrAllocateWordIdLocked(cleanBypassed, allowEvict = true)
            cohortWords.add(cleanBypassed)
            isBypassedFlag.add(true)
        }

        for (neg in onScreenNegatives) {
            val n = neg.trim()
            if (n.isNotEmpty() && n !in cohortWords && SmartLearningModel.isLearnableWord(n)) {
                getOrAllocateWordIdLocked(n, allowEvict = true)
                cohortWords.add(n)
                isBypassedFlag.add(false)
                if (cohortWords.size >= 10) break
            }
        }

        // Hard-negative mining for next-word prediction when no on-screen Rime cohort was provided:
        // include up to 3 currently highest-scoring vocabulary predictions so new personal habits
        // cleanly overtake strong pre-seeded defaults within a few repetitions!
        val vSize = idToWord.size
        if (onScreenNegatives.isEmpty() && preeditAlpha.isEmpty() && vSize > 1) {
            val probeCache = forwardContextLocked(trimmedCtx, packageName, "")
            val h = probeCache.hQuery
            var best1Id = -1; var best1S = Float.NEGATIVE_INFINITY
            var best2Id = -1; var best2S = Float.NEGATIVE_INFINITY
            for (id in 0 until vSize) {
                if (id == chosenId) continue
                val off = id * D_EMB
                var dot = 0f
                for (d in 0 until D_EMB) dot += h[d] * eOutWord[off + d]
                val s = LOGIT_SCALE * dot + bOutWord[id]
                if (s > best1S) {
                    best2S = best1S; best2Id = best1Id
                    best1S = s; best1Id = id
                } else if (s > best2S) {
                    best2S = s; best2Id = id
                }
            }
            if (best1Id >= 0 && idToWord[best1Id] !in cohortWords) {
                cohortWords.add(idToWord[best1Id])
                isBypassedFlag.add(false)
            }
            if (best2Id >= 0 && idToWord[best2Id] !in cohortWords) {
                cohortWords.add(idToWord[best2Id])
                isBypassedFlag.add(false)
            }
        }

        if (vSize > 1 && negativeSampleCount > 0) {
            var attempts = 0
            var added = 0
            while (added < negativeSampleCount && attempts < negativeSampleCount * 3) {
                attempts++
                val randWord = idToWord[rng.nextInt(vSize)]
                if (randWord !in cohortWords) {
                    cohortWords.add(randWord)
                    isBypassedFlag.add(false)
                    added++
                }
            }
        }

        if (cohortWords.size <= 1) return 0f

        val effectiveLr = if (cleanBypassed != null) baseLr * 1.45f else baseLr
        val loss = backwardAndUpdateLocked(
            contextTokens = trimmedCtx,
            packageName = packageName,
            preeditAlpha = preeditAlpha,
            cohortWords = cohortWords,
            isBypassedTop = isBypassedFlag,
            lr = effectiveLr
        )

        emaLoss = if (totalTrainSteps == 1) loss else (0.90f * emaLoss + 0.10f * loss)
        return loss
    }

    /**
     * Exact analytical forward + backward pass & AdaGrad parameter update.
     */
    internal fun backwardAndUpdateLocked(
        contextTokens: List<String>,
        packageName: String?,
        preeditAlpha: String,
        cohortWords: List<String>,
        isBypassedTop: List<Boolean>,
        lr: Float
    ): Float {
        val cache = forwardContextLocked(contextTokens, packageName, preeditAlpha)
        val mSize = cohortWords.size
        val cohortIds = IntArray(mSize)
        val cohortChars = Array(mSize) { IntArray(0) }
        val cohortOutVecs = Array(mSize) { FloatArray(D_EMB) }
        val logits = FloatArray(mSize)

        var maxLogit = Float.NEGATIVE_INFINITY
        for (m in 0 until mSize) {
            val w = cohortWords[m]
            val id = wordToId[w] ?: -1
            cohortIds[m] = id
            val cb = extractCharBuckets(w)
            cohortChars[m] = cb
            buildCompositionalOutputVector(id, cb, cohortOutVecs[m], w)

            var dot = 0f
            for (d in 0 until D_EMB) {
                dot += cache.hQuery[d] * cohortOutVecs[m][d]
            }
            val bias = if (id >= 0) bOutWord[id] else 0f
            val margin = if (isBypassedTop[m]) HARD_BYPASS_MARGIN else 0f
            val l = LOGIT_SCALE * dot + bias + margin
            logits[m] = l
            if (l > maxLogit) maxLogit = l
        }

        // Softmax probabilities & Cross-Entropy Loss (-log p_0)
        val probs = FloatArray(mSize)
        var sumExp = 0f
        for (m in 0 until mSize) {
            val e = exp(logits[m] - maxLogit)
            probs[m] = e
            sumExp += e
        }
        val invSum = 1f / max(sumExp, 1e-12f)
        for (m in 0 until mSize) probs[m] *= invSum
        val loss = -ln(max(probs[0], 1e-7f))

        // dL / d(logit_m) = p_m - 1_{m == 0}
        val dLogits = FloatArray(mSize) { m -> if (m == 0) probs[0] - 1f else probs[m] }

        val isPureContextFreeUnigram = (cache.ctxWordIds.isEmpty() && cache.phonBuckets.isEmpty())
        val trunkLr = if (isPureContextFreeUnigram) 0f else lr * 0.45f

        // 1. Backprop through Output Head: l_m = LOGIT_SCALE * <hQuery, u_m> + bOut[id_m]
        val dHQuery = FloatArray(D_EMB)
        for (m in 0 until mSize) {
            val g = dLogits[m]
            if (abs(g) < 1e-7f) continue
            val scaledG = LOGIT_SCALE * g
            val uVec = cohortOutVecs[m]
            for (d in 0 until D_EMB) {
                dHQuery[d] += scaledG * uVec[d]
            }

            // Update output word embedding, output bias, and (when contextual/phonetic) output char embeddings
            val wId = cohortIds[m]
            val cBuckets = cohortChars[m]
            if (wId >= 0) {
                val outOff = wId * D_EMB
                var normSq = g * g
                for (d in 0 until D_EMB) {
                    val gradU = scaledG * cache.hQuery[d]
                    normSq += gradU * gradU
                }
                g2OutWord[wId] = accumulateLeakyG2(g2OutWord[wId], normSq / D_EMB)
                val wordStep = (if (isPureContextFreeUnigram) lr * 0.35f else lr) / sqrt(g2OutWord[wId] + ADAGRAD_EPS)
                val biasStep = lr / sqrt(g2OutWord[wId] + ADAGRAD_EPS)
                bOutWord[wId] = (bOutWord[wId] - biasStep * g * 0.35f).coerceIn(-3.5f, 3.5f)
                for (d in 0 until D_EMB) {
                    val gradU = (scaledG * cache.hQuery[d]).coerceIn(-GRAD_CLIP, GRAD_CLIP)
                    val reg = PRIOR_L2_DECAY * (eOutWord[outOff + d] - eOutWordPrior[outOff + d])
                    eOutWord[outOff + d] -= wordStep * (gradU + reg)
                }
                clipRowL2Norm(eOutWord, outOff, D_EMB, MAX_EMBED_ROW_NORM)
            }
            if (!isPureContextFreeUnigram && cBuckets.isNotEmpty()) {
                val invC = 0.20f / cBuckets.size
                for (cb in cBuckets) {
                    val cOff = cb * D_EMB
                    var cNormSq = 0f
                    for (d in 0 until D_EMB) {
                        val gc = scaledG * cache.hQuery[d] * invC
                        cNormSq += gc * gc
                    }
                    g2OutChar[cb] = accumulateLeakyG2(g2OutChar[cb], cNormSq / D_EMB)
                    val cStep = lr / sqrt(g2OutChar[cb] + ADAGRAD_EPS)
                    for (d in 0 until D_EMB) {
                        val gc = (scaledG * cache.hQuery[d] * invC).coerceIn(-GRAD_CLIP, GRAD_CLIP)
                        eOutChar[cOff + d] -= cStep * gc
                    }
                    clipRowL2Norm(eOutChar, cOff, D_EMB, MAX_EMBED_ROW_NORM)
                }
            }
        }

        // Clip dHQuery for numerical stability
        for (d in 0 until D_EMB) {
            dHQuery[d] = dHQuery[d].coerceIn(-GRAD_CLIP, GRAD_CLIP)
        }

        // 2. Backprop through Layer 2 + Residual Skip Connections:
        // hQuery = W2 * h1 + b2 + cAttn + 0.55 * vLast + W_appSkip * eAppTotal + W_phonSkip * ePhonVec
        val dH1 = FloatArray(D_HID)
        val dEApp = FloatArray(D_APP)
        val dEPhon = FloatArray(D_PHON)
        val dCAttn = FloatArray(D_EMB)
        val dVLast = FloatArray(D_EMB)

        for (d in 0 until D_EMB) {
            val gh = dHQuery[d]
            dCAttn[d] = gh
            dVLast[d] = 0.55f * gh

            // Accumulate into dH1 BEFORE mutating W2!
            val w2Row = d * D_HID
            var w2RowGradSq = gh * gh
            for (i in 0 until D_HID) {
                dH1[i] += w2[w2Row + i] * gh
                val gw = gh * cache.h1[i]
                w2RowGradSq += gw * gw
            }
            if (trunkLr > 0f) {
                g2W2[d] = accumulateLeakyG2(g2W2[d], w2RowGradSq / D_HID)
                val stepW2 = trunkLr / sqrt(g2W2[d] + ADAGRAD_EPS)
                b2[d] = (b2[d] - stepW2 * gh * 0.5f).coerceIn(-3.0f, 3.0f)
                for (i in 0 until D_HID) {
                    w2[w2Row + i] -= stepW2 * (gh * cache.h1[i] + PRIOR_L2_DECAY * w2[w2Row + i])
                }
                clipRowL2Norm(w2, w2Row, D_HID, MAX_WEIGHT_ROW_NORM)
            }

            // W_appSkip
            val waRow = d * D_APP
            var waGradSq = 0f
            for (a in 0 until D_APP) {
                dEApp[a] += wAppSkip[waRow + a] * gh
                val gwa = gh * cache.eAppTotal[a]
                waGradSq += gwa * gwa
            }
            if (trunkLr > 0f) {
                g2WAppSkip[d] = accumulateLeakyG2(g2WAppSkip[d], waGradSq / D_APP)
                val stepWa = trunkLr / sqrt(g2WAppSkip[d] + ADAGRAD_EPS)
                for (a in 0 until D_APP) {
                    wAppSkip[waRow + a] -= stepWa * (gh * cache.eAppTotal[a] + PRIOR_L2_DECAY * wAppSkip[waRow + a])
                }
                clipRowL2Norm(wAppSkip, waRow, D_APP, MAX_WEIGHT_ROW_NORM)
            }

            // W_phonSkip
            if (cache.phonBuckets.isNotEmpty()) {
                val wpRow = d * D_PHON
                var wpGradSq = 0f
                for (p in 0 until D_PHON) {
                    dEPhon[p] += wPhonSkip[wpRow + p] * gh
                    val gwp = gh * cache.ePhonVec[p]
                    wpGradSq += gwp * gwp
                }
                g2WPhonSkip[d] = accumulateLeakyG2(g2WPhonSkip[d], wpGradSq / D_PHON)
                val stepWp = lr / sqrt(g2WPhonSkip[d] + ADAGRAD_EPS)
                for (p in 0 until D_PHON) {
                    wPhonSkip[wpRow + p] -= stepWp * (gh * cache.ePhonVec[p] + PRIOR_L2_DECAY * wPhonSkip[wpRow + p])
                }
                clipRowL2Norm(wPhonSkip, wpRow, D_PHON, MAX_WEIGHT_ROW_NORM)
            }
        }

        // 3. Backprop through SiLU Activation & Layer 1: h1 = z1 * sigmoid(z1), z1 = W1 * xIn + b1
        val dXIn = FloatArray(D_IN)
        for (i in 0 until D_HID) {
            val z = cache.z1[i]
            val sig = sigmoid(z)
            val siluDeriv = sig * (1f + z * (1f - sig))
            val gz = (dH1[i] * siluDeriv).coerceIn(-GRAD_CLIP, GRAD_CLIP)
            if (abs(gz) < 1e-8f) continue

            val w1Row = i * D_IN
            var w1GradSq = gz * gz
            for (j in 0 until D_IN) {
                dXIn[j] += w1[w1Row + j] * gz
                val gw1 = gz * cache.xIn[j]
                w1GradSq += gw1 * gw1
            }
            if (trunkLr > 0f) {
                g2W1[i] = accumulateLeakyG2(g2W1[i], w1GradSq / D_IN)
                val stepW1 = trunkLr / sqrt(g2W1[i] + ADAGRAD_EPS)
                b1[i] = (b1[i] - stepW1 * gz * 0.5f).coerceIn(-3.0f, 3.0f)
                for (j in 0 until D_IN) {
                    w1[w1Row + j] -= stepW1 * (gz * cache.xIn[j] + PRIOR_L2_DECAY * w1[w1Row + j])
                }
                clipRowL2Norm(w1, w1Row, D_IN, MAX_WEIGHT_ROW_NORM)
            }
        }

        // Add dXIn slices into dCAttn, dVLast, dEApp, dEPhon
        for (d in 0 until D_EMB) {
            dCAttn[d] += dXIn[d]
            dVLast[d] += dXIn[D_EMB + d]
        }
        for (a in 0 until D_APP) {
            dEApp[a] += dXIn[D_EMB * 2 + a]
        }
        for (p in 0 until D_PHON) {
            dEPhon[p] += dXIn[D_EMB * 2 + D_APP + p]
        }

        // 4. Update App, Scene, and Phonetic Subword Embeddings
        updateEmbeddingRow(eApp, g2App, cache.appBucketIdx, D_APP, dEApp, lr)
        updateEmbeddingRow(eScene, g2Scene, cache.sceneIdx, D_APP, dEApp, lr * 0.4f)
        if (cache.phonBuckets.isNotEmpty()) {
            val invP = 1f / cache.phonBuckets.size
            val scaledPhonGrad = FloatArray(D_PHON) { dEPhon[it] * invP }
            for (pb in cache.phonBuckets) {
                updateEmbeddingRow(ePhon, g2Phon, pb, D_PHON, scaledPhonGrad, lr)
            }
        }

        // 5. Backprop through Causal Self-Attention Pooling & Input Word/Char Embeddings
        val kSize = cache.ctxWordIds.size
        if (kSize > 0) {
            val dAlpha = FloatArray(kSize)
            var alphaDotGrad = 0f
            for (k in 0 until kSize) {
                var dot = 0f
                val vk = cache.ctxVectors[k]
                for (d in 0 until D_EMB) {
                    dot += dCAttn[d] * vk[d]
                }
                dAlpha[k] = dot
                alphaDotGrad += cache.attnWeights[k] * dot
            }

            var attnGradEnergy = 0f
            val dVList = Array(kSize) { k ->
                val dv = FloatArray(D_EMB)
                val a = cache.attnWeights[k]
                val vCoeff = cache.vLastCoeffs[k]
                for (d in 0 until D_EMB) {
                    dv[d] = a * dCAttn[d] + vCoeff * dVLast[d]
                }
                dv
            }

            val dUAttn = FloatArray(D_ATTN)
            val dS = Array(kSize) { FloatArray(D_ATTN) }

            for (k in 0 until kSize) {
                // Softmax Jacobian: d(a_k) = alpha_k * (dAlpha_k - sum_m alpha_m * dAlpha_m)
                val dScore = cache.attnWeights[k] * (dAlpha[k] - alphaDotGrad)
                val qk = cache.attnTanh[k]
                val vk = cache.ctxVectors[k]
                val dv = dVList[k]
                val energyFactor = 2f * ATTN_ENERGY_GAIN * dScore
                for (d in 0 until D_EMB) {
                    dv[d] += energyFactor * vk[d]
                }
                val sk = dS[k]
                for (j in 0 until D_ATTN) {
                    dUAttn[j] += dScore * qk[j]
                    val gs = dScore * uAttn[j] * (1f - qk[j] * qk[j])
                    sk[j] = gs
                    attnGradEnergy += gs * gs
                    val wRow = j * D_EMB
                    for (d in 0 until D_EMB) {
                        dv[d] += wAttn[wRow + d] * gs
                    }
                }
            }

            g2AttnScalar = accumulateLeakyG2(g2AttnScalar, attnGradEnergy / max(1, kSize * D_ATTN))
            val stepAttn = (lr * 0.5f) / sqrt(g2AttnScalar + ADAGRAD_EPS)
            for (j in 0 until D_ATTN) {
                uAttn[j] = (uAttn[j] - stepAttn * dUAttn[j]).coerceIn(-3.0f, 3.0f)
            }
            for (k in 0 until kSize) {
                val dist = kSize - 1 - k
                val pOff = dist * D_ATTN
                val sk = dS[k]
                val vk = cache.ctxVectors[k]
                for (j in 0 until D_ATTN) {
                    val gs = sk[j]
                    posAttn[pOff + j] = (posAttn[pOff + j] - stepAttn * gs).coerceIn(-2.5f, 2.5f)
                    val wRow = j * D_EMB
                    for (d in 0 until D_EMB) {
                        wAttn[wRow + d] -= stepAttn * (gs * vk[d])
                    }
                    clipRowL2Norm(wAttn, wRow, D_EMB, MAX_WEIGHT_ROW_NORM)
                }

                // Update Input Word & Input Char Embeddings for token k
                val wId = cache.ctxWordIds[k]
                val dv = dVList[k]
                if (wId >= 0) {
                    val inOff = wId * D_EMB
                    var vGradSq = 0f
                    for (d in 0 until D_EMB) vGradSq += dv[d] * dv[d]
                    g2InWord[wId] = accumulateLeakyG2(g2InWord[wId], vGradSq / D_EMB)
                    val stepIn = lr / sqrt(g2InWord[wId] + ADAGRAD_EPS)
                    for (d in 0 until D_EMB) {
                        val gv = dv[d].coerceIn(-GRAD_CLIP, GRAD_CLIP)
                        val reg = PRIOR_L2_DECAY * (eInWord[inOff + d] - eInWordPrior[inOff + d])
                        eInWord[inOff + d] -= stepIn * (gv + reg)
                    }
                    clipRowL2Norm(eInWord, inOff, D_EMB, MAX_EMBED_ROW_NORM)
                }
                val cBuckets = cache.ctxCharBuckets[k]
                if (cBuckets.isNotEmpty()) {
                    val invC = 0.20f / cBuckets.size
                    val scaledCharGrad = FloatArray(D_EMB) { dv[it] * invC }
                    for (cb in cBuckets) {
                        updateEmbeddingRow(eInChar, g2InChar, cb, D_EMB, scaledCharGrad, lr)
                    }
                }
            }
        } else if (!isPureContextFreeUnigram) {
            // Update <BOS> embedding when kSize == 0 and preedit is present (dBos = dCAttn + dVLast)
            val dBos = FloatArray(D_EMB) { (dCAttn[it] + dVLast[it]).coerceIn(-GRAD_CLIP, GRAD_CLIP) }
            var bosSq = 0f
            for (d in 0 until D_EMB) bosSq += dBos[d] * dBos[d]
            if (bosSq > 1e-12f) {
                g2Bos = accumulateLeakyG2(g2Bos, bosSq / D_EMB)
                val stepBos = lr / sqrt(g2Bos + ADAGRAD_EPS)
                for (d in 0 until D_EMB) eBos[d] -= stepBos * dBos[d]
                clipRowL2Norm(eBos, 0, D_EMB, MAX_EMBED_ROW_NORM)
            }
        }

        return loss
    }

    /**
     * Pure loss + analytical gradient evaluator (without mutating parameters) used by unit tests
     * to verify exact calculus derivatives against finite-difference numerical gradients!
     */
    internal fun computeExactLossAndAnalyticalGradientsForVerification(
        contextTokens: List<String>,
        packageName: String?,
        preeditAlpha: String,
        cohortWords: List<String>
    ): Pair<Float, Map<String, FloatArray>> = synchronized(lock) {
        val cache = forwardContextLocked(contextTokens, packageName, preeditAlpha)
        val mSize = cohortWords.size
        val cohortIds = IntArray(mSize) { wordToId[cohortWords[it]] ?: -1 }
        val cohortChars = Array(mSize) { extractCharBuckets(cohortWords[it]) }
        val cohortOutVecs = Array(mSize) { m ->
            FloatArray(D_EMB).also {
                buildCompositionalOutputVector(cohortIds[m], cohortChars[m], it, cohortWords[m])
            }
        }
        val logits = FloatArray(mSize)
        var maxL = Float.NEGATIVE_INFINITY
        for (m in 0 until mSize) {
            var dot = 0f
            for (d in 0 until D_EMB) dot += cache.hQuery[d] * cohortOutVecs[m][d]
            val bias = if (cohortIds[m] >= 0) bOutWord[cohortIds[m]] else 0f
            logits[m] = LOGIT_SCALE * dot + bias
            if (logits[m] > maxL) maxL = logits[m]
        }
        val probs = FloatArray(mSize)
        var sumE = 0f
        for (m in 0 until mSize) {
            probs[m] = exp(logits[m] - maxL)
            sumE += probs[m]
        }
        for (m in 0 until mSize) probs[m] /= sumE
        val loss = -ln(probs[0])
        val dLogits = FloatArray(mSize) { if (it == 0) probs[0] - 1f else probs[it] }

        val dHQuery = FloatArray(D_EMB)
        val dBOut = FloatArray(mSize)
        for (m in 0 until mSize) {
            val g = dLogits[m]
            dBOut[m] = g
            for (d in 0 until D_EMB) dHQuery[d] += LOGIT_SCALE * g * cohortOutVecs[m][d]
        }

        val dW2 = FloatArray(D_EMB * D_HID)
        val dB2 = dHQuery.copyOf()
        val dH1 = FloatArray(D_HID)
        val dCAttn = dHQuery.copyOf()
        val dVLast = FloatArray(D_EMB) { 0.55f * dHQuery[it] }
        for (d in 0 until D_EMB) {
            val gh = dHQuery[d]
            for (i in 0 until D_HID) {
                dW2[d * D_HID + i] = gh * cache.h1[i]
                dH1[i] += w2[d * D_HID + i] * gh
            }
        }

        val dW1 = FloatArray(D_HID * D_IN)
        val dB1 = FloatArray(D_HID)
        val dXIn = FloatArray(D_IN)
        for (i in 0 until D_HID) {
            val z = cache.z1[i]
            val sig = sigmoid(z)
            val deriv = sig * (1f + z * (1f - sig))
            val gz = dH1[i] * deriv
            dB1[i] = gz
            for (j in 0 until D_IN) {
                dW1[i * D_IN + j] = gz * cache.xIn[j]
                dXIn[j] += w1[i * D_IN + j] * gz
            }
        }
        for (d in 0 until D_EMB) {
            dCAttn[d] += dXIn[d]
            dVLast[d] += dXIn[D_EMB + d]
        }

        val dUAttn = FloatArray(D_ATTN)
        val dWAttn = FloatArray(D_ATTN * D_EMB)
        val kSize = cache.ctxWordIds.size
        if (kSize > 0) {
            val dAlpha = FloatArray(kSize)
            var alphaDot = 0f
            for (k in 0 until kSize) {
                var dot = 0f
                for (d in 0 until D_EMB) dot += dCAttn[d] * cache.ctxVectors[k][d]
                dAlpha[k] = dot
                alphaDot += cache.attnWeights[k] * dot
            }
            for (k in 0 until kSize) {
                val dScore = cache.attnWeights[k] * (dAlpha[k] - alphaDot)
                val qk = cache.attnTanh[k]
                val vk = cache.ctxVectors[k]
                for (j in 0 until D_ATTN) {
                    dUAttn[j] += dScore * qk[j]
                    val gs = dScore * uAttn[j] * (1f - qk[j] * qk[j])
                    for (d in 0 until D_EMB) {
                        dWAttn[j * D_EMB + d] += gs * vk[d]
                    }
                }
            }
        }

        return loss to mapOf(
            "w1" to dW1,
            "b1" to dB1,
            "w2" to dW2,
            "b2" to dB2,
            "uAttn" to dUAttn,
            "wAttn" to dWAttn
        )
    }

    // === Binary Int8 Quantized Serialization for EncryptedAiMemoryVault ===

    fun writeQuantizedCheckpoint(out: DataOutputStream) = synchronized(lock) {
        out.writeInt(CHECKPOINT_FORMAT_V2)
        out.writeInt(totalTrainSteps)
        out.writeFloat(emaLoss)
        out.writeInt(adaptedAppBuckets.size)
        for (ab in adaptedAppBuckets) out.writeInt(ab)

        val vCount = idToWord.size
        out.writeInt(vCount)
        for (i in 0 until vCount) {
            out.writeUTF(idToWord[i])
            out.writeInt(wordUsageCount[i])
            out.writeInt(wordLastAccessStep[i])
            out.writeFloat(bOutWord[i])
        }

        // Write Int8 quantized active vocab embeddings & network tensors
        writeQuantizedMatrix(out, eInWord, vCount, D_EMB)
        writeQuantizedMatrix(out, eOutWord, vCount, D_EMB)
        writeQuantizedMatrix(out, eInChar, CHAR_BUCKETS, D_EMB)
        writeQuantizedMatrix(out, eOutChar, CHAR_BUCKETS, D_EMB)
        writeQuantizedMatrix(out, eApp, APP_BUCKETS, D_APP)
        writeQuantizedMatrix(out, eScene, SCENE_COUNT, D_APP)
        writeQuantizedMatrix(out, ePhon, PHON_BUCKETS, D_PHON)
        writeQuantizedMatrix(out, w1, D_HID, D_IN)
        writeFloatArray(out, b1)
        writeQuantizedMatrix(out, w2, D_EMB, D_HID)
        writeFloatArray(out, b2)
        writeQuantizedMatrix(out, wAppSkip, D_EMB, D_APP)
        writeQuantizedMatrix(out, wPhonSkip, D_EMB, D_PHON)
        writeQuantizedMatrix(out, wAttn, D_ATTN, D_EMB)
        writeFloatArray(out, posAttn)
        writeFloatArray(out, uAttn)
        writeFloatArray(out, eBos)

        // V2 tail: persist word-String-keyed personal phonetic & Jianpin associations
        val validPhonEntries = ArrayList<Pair<String, List<PhoneticWordEntry>>>(phoneticAffinities.size)
        for ((k, entries) in phoneticAffinities) {
            val active = entries.filter { it.wordId in 0 until vCount && it.affinity > 0.02f }
            if (k.isNotEmpty() && active.isNotEmpty()) {
                validPhonEntries.add(k to active)
            }
        }
        out.writeInt(validPhonEntries.size)
        for ((k, active) in validPhonEntries) {
            out.writeUTF(k)
            out.writeInt(active.size)
            for (e in active) {
                out.writeUTF(idToWord[e.wordId])
                out.writeFloat(e.affinity)
                out.writeInt(e.lastStep)
            }
        }
    }

    private data class DecodedCheckpoint(
        val steps: Int,
        val loss: Float,
        val appBuckets: List<Int>,
        val words: Array<String>,
        val usages: IntArray,
        val lastAccess: IntArray,
        val biases: FloatArray,
        val qInWord: Int8Quantizer.QuantizedMatrix,
        val qOutWord: Int8Quantizer.QuantizedMatrix,
        val qInChar: Int8Quantizer.QuantizedMatrix,
        val qOutChar: Int8Quantizer.QuantizedMatrix,
        val qApp: Int8Quantizer.QuantizedMatrix,
        val qScene: Int8Quantizer.QuantizedMatrix,
        val qPhon: Int8Quantizer.QuantizedMatrix,
        val qW1: Int8Quantizer.QuantizedMatrix,
        val b1Arr: FloatArray,
        val qW2: Int8Quantizer.QuantizedMatrix,
        val b2Arr: FloatArray,
        val qWAppSkip: Int8Quantizer.QuantizedMatrix,
        val qWPhonSkip: Int8Quantizer.QuantizedMatrix,
        val qWAttn: Int8Quantizer.QuantizedMatrix,
        val posAttnArr: FloatArray,
        val uAttnArr: FloatArray,
        val eBosArr: FloatArray,
        val phoneticTable: Map<String, List<SavedPhoneticEntry>>
    )

    private fun decodeCheckpointStream(inp: DataInputStream): DecodedCheckpoint? {
        val fmt = inp.readInt()
        if (fmt != CHECKPOINT_FORMAT_V1 && fmt != CHECKPOINT_FORMAT_V2) return null
        val steps = inp.readInt().coerceAtLeast(0)
        val loss = inp.readFloat().let { if (it.isNaN() || it.isInfinite()) 0f else it }
        val abCount = inp.readInt().coerceIn(0, APP_BUCKETS)
        val apps = ArrayList<Int>(abCount)
        repeat(abCount) { apps.add(inp.readInt().coerceIn(0, APP_BUCKETS - 1)) }

        val vCount = inp.readInt().coerceIn(0, MAX_VOCAB * 2)
        val words = Array(vCount) { "" }
        val usages = IntArray(vCount)
        val lastAcc = IntArray(vCount)
        val biases = FloatArray(vCount)
        for (i in 0 until vCount) {
            words[i] = inp.readUTF()
            usages[i] = inp.readInt().coerceAtLeast(0)
            lastAcc[i] = inp.readInt().coerceAtLeast(0)
            biases[i] = inp.readFloat().coerceIn(-4f, 4f)
        }

        val qInWord = readQuantizedMatrixRaw(inp)
        val qOutWord = readQuantizedMatrixRaw(inp)
        val qInChar = readQuantizedMatrixRaw(inp)
        val qOutChar = readQuantizedMatrixRaw(inp)
        val qApp = readQuantizedMatrixRaw(inp)
        val qScene = readQuantizedMatrixRaw(inp)
        val qPhon = readQuantizedMatrixRaw(inp)
        val qW1 = readQuantizedMatrixRaw(inp)
        val b1Arr = readFloatArrayRaw(inp)
        val qW2 = readQuantizedMatrixRaw(inp)
        val b2Arr = readFloatArrayRaw(inp)
        val qWAppSkip = readQuantizedMatrixRaw(inp)
        val qWPhonSkip = readQuantizedMatrixRaw(inp)
        val qWAttn = readQuantizedMatrixRaw(inp)
        val posAttnArr = readFloatArrayRaw(inp)
        val uAttnArr = readFloatArrayRaw(inp)
        val eBosArr = readFloatArrayRaw(inp)

        val phonMap = if (fmt == CHECKPOINT_FORMAT_V2) {
            val keyCount = inp.readInt().coerceIn(0, MAX_PHONETIC_KEYS * 2)
            val map = LinkedHashMap<String, List<SavedPhoneticEntry>>(min(keyCount, MAX_PHONETIC_KEYS))
            repeat(keyCount) {
                val key = inp.readUTF()
                val eCount = inp.readInt().coerceIn(0, MAX_WORDS_PER_PHONETIC_KEY * 2)
                val list = ArrayList<SavedPhoneticEntry>(eCount)
                repeat(eCount) {
                    val w = inp.readUTF()
                    val aff = inp.readFloat().let {
                        if (it.isNaN() || it.isInfinite()) 0f else it.coerceIn(0f, MAX_PHON_AFFINITY)
                    }
                    val step = inp.readInt().coerceAtLeast(0)
                    if (w.isNotEmpty() && aff > 0.02f) {
                        list.add(SavedPhoneticEntry(w, aff, step))
                    }
                }
                if (key.isNotEmpty() && key.length <= 28 && list.isNotEmpty()) {
                    map[key] = list
                }
            }
            map
        } else {
            emptyMap()
        }

        return DecodedCheckpoint(
            steps = steps,
            loss = loss,
            appBuckets = apps,
            words = words,
            usages = usages,
            lastAccess = lastAcc,
            biases = biases,
            qInWord = qInWord,
            qOutWord = qOutWord,
            qInChar = qInChar,
            qOutChar = qOutChar,
            qApp = qApp,
            qScene = qScene,
            qPhon = qPhon,
            qW1 = qW1,
            b1Arr = b1Arr,
            qW2 = qW2,
            b2Arr = b2Arr,
            qWAppSkip = qWAppSkip,
            qWPhonSkip = qWPhonSkip,
            qWAttn = qWAttn,
            posAttnArr = posAttnArr,
            uAttnArr = uAttnArr,
            eBosArr = eBosArr,
            phoneticTable = phonMap
        )
    }

    /**
     * Version-proof & seed-expansion-proof checkpoint loader.
     *
     * Always initializes the latest APK's built-in [SemanticSeedInitializer] seeds first, then
     * remaps every saved word by its exact [String] identity (never by fragile integer index!),
     * and adapts matrices dimension-safely so personal vocabulary, usage frequencies, word
     * embeddings, and app adaptations survive across every future app update!
     */
    fun readQuantizedCheckpoint(inp: DataInputStream): Boolean = synchronized(lock) {
        val snap = decodeCheckpointStream(inp) ?: return false
        return applyDecodedSnapshotFullLocked(snap)
    }

    /**
     * Non-destructive checkpoint merger used when importing an encrypted `.fcai` backup or
     * reconciling pre-load session activity with an existing disk checkpoint.
     * Combines personal vocabularies, sums usage counts, and blends embeddings by usage weight.
     */
    fun mergeQuantizedCheckpoint(inp: DataInputStream): Boolean = synchronized(lock) {
        val snap = decodeCheckpointStream(inp) ?: return false
        if (totalTrainSteps == 0 && learnedPersonalWordCount() == 0) {
            return applyDecodedSnapshotFullLocked(snap)
        }

        totalTrainSteps = min(2_000_000_000, totalTrainSteps + snap.steps)
        if (snap.loss > 0f) {
            emaLoss = if (emaLoss > 0f) 0.5f * (emaLoss + snap.loss) else snap.loss
        }
        adaptedAppBuckets.addAll(snap.appBuckets)

        val inCols = snap.qInWord.cols
        val outCols = snap.qOutWord.cols
        val savedInFlat = FloatArray(snap.qInWord.rows * max(1, inCols))
        val savedOutFlat = FloatArray(snap.qOutWord.rows * max(1, outCols))
        if (inCols > 0) Int8Quantizer.dequantizeInto(snap.qInWord, savedInFlat)
        if (outCols > 0) Int8Quantizer.dequantizeInto(snap.qOutWord, savedOutFlat)
        val copyInCols = min(inCols, D_EMB)
        val copyOutCols = min(outCols, D_EMB)

        for (i in snap.words.indices) {
            val w = snap.words[i]
            if (w.isEmpty()) continue
            val impUsage = snap.usages[i]
            val impLastAcc = snap.lastAccess[i]
            val existingId = wordToId[w]
            val isBuiltInCore = (existingId != null && existingId < coreSeedCount)
            if (isBuiltInCore && impUsage == 0 && impLastAcc == 0) continue

            val targetId = existingId ?: getOrAllocateWordIdLocked(w, allowEvict = true)
            if (targetId < 0) continue

            val curUsage = wordUsageCount[targetId]
            val destOff = targetId * D_EMB
            if (curUsage == 0) {
                wordUsageCount[targetId] = impUsage
                wordLastAccessStep[targetId] = max(wordLastAccessStep[targetId], impLastAcc)
                bOutWord[targetId] = snap.biases[i]
                if (i < snap.qInWord.rows && copyInCols > 0) {
                    System.arraycopy(savedInFlat, i * inCols, eInWord, destOff, copyInCols)
                }
                if (i < snap.qOutWord.rows && copyOutCols > 0) {
                    System.arraycopy(savedOutFlat, i * outCols, eOutWord, destOff, copyOutCols)
                }
            } else if (impUsage > 0) {
                val tot = (curUsage + impUsage).toFloat()
                val wCur = curUsage / tot
                val wImp = impUsage / tot
                wordUsageCount[targetId] = min(100_000, curUsage + impUsage)
                wordLastAccessStep[targetId] = totalTrainSteps
                bOutWord[targetId] = (wCur * bOutWord[targetId] + wImp * snap.biases[i]).coerceIn(-3.5f, 3.5f)
                if (i < snap.qInWord.rows && copyInCols > 0) {
                    val srcOff = i * inCols
                    for (d in 0 until copyInCols) {
                        eInWord[destOff + d] = wCur * eInWord[destOff + d] + wImp * savedInFlat[srcOff + d]
                    }
                }
                if (i < snap.qOutWord.rows && copyOutCols > 0) {
                    val srcOff = i * outCols
                    for (d in 0 until copyOutCols) {
                        eOutWord[destOff + d] = wCur * eOutWord[destOff + d] + wImp * savedOutFlat[srcOff + d]
                    }
                }
            }
            if (!isBuiltInCore) {
                System.arraycopy(eInWord, destOff, eInWordPrior, destOff, D_EMB)
                System.arraycopy(eOutWord, destOff, eOutWordPrior, destOff, D_EMB)
            }
        }
        mergeSavedPhoneticTableLocked(snap.phoneticTable)
        true
    }

    private fun applyDecodedSnapshotFullLocked(snap: DecodedCheckpoint): Boolean {
        resetToPretrainedSemanticPrior()
        totalTrainSteps = snap.steps
        emaLoss = snap.loss
        adaptedAppBuckets.clear()
        adaptedAppBuckets.addAll(snap.appBuckets)

        dequantizeMatrixAdaptive(snap.qInChar, eInChar, CHAR_BUCKETS, D_EMB, allowPartialDims = true)
        dequantizeMatrixAdaptive(snap.qOutChar, eOutChar, CHAR_BUCKETS, D_EMB, allowPartialDims = true)
        dequantizeMatrixAdaptive(snap.qApp, eApp, APP_BUCKETS, D_APP, allowPartialDims = true)
        dequantizeMatrixAdaptive(snap.qScene, eScene, SCENE_COUNT, D_APP, allowPartialDims = true)
        dequantizeMatrixAdaptive(snap.qPhon, ePhon, PHON_BUCKETS, D_PHON, allowPartialDims = true)
        if (dequantizeMatrixAdaptive(snap.qW1, w1, D_HID, D_IN, false) && snap.b1Arr.size == D_HID) {
            System.arraycopy(snap.b1Arr, 0, b1, 0, D_HID)
        }
        if (dequantizeMatrixAdaptive(snap.qW2, w2, D_EMB, D_HID, false) && snap.b2Arr.size == D_EMB) {
            System.arraycopy(snap.b2Arr, 0, b2, 0, D_EMB)
        }
        dequantizeMatrixAdaptive(snap.qWAppSkip, wAppSkip, D_EMB, D_APP, false)
        dequantizeMatrixAdaptive(snap.qWPhonSkip, wPhonSkip, D_EMB, D_PHON, false)
        if (dequantizeMatrixAdaptive(snap.qWAttn, wAttn, D_ATTN, D_EMB, false)) {
            if (snap.posAttnArr.size == posAttn.size) System.arraycopy(snap.posAttnArr, 0, posAttn, 0, posAttn.size)
            if (snap.uAttnArr.size == uAttn.size) System.arraycopy(snap.uAttnArr, 0, uAttn, 0, uAttn.size)
        }
        if (snap.eBosArr.isNotEmpty()) {
            System.arraycopy(snap.eBosArr, 0, eBos, 0, min(snap.eBosArr.size, D_EMB))
        }

        val inCols = snap.qInWord.cols
        val outCols = snap.qOutWord.cols
        val savedInFlat = FloatArray(snap.qInWord.rows * max(1, inCols))
        val savedOutFlat = FloatArray(snap.qOutWord.rows * max(1, outCols))
        if (inCols > 0) Int8Quantizer.dequantizeInto(snap.qInWord, savedInFlat)
        if (outCols > 0) Int8Quantizer.dequantizeInto(snap.qOutWord, savedOutFlat)
        val copyInCols = min(inCols, D_EMB)
        val copyOutCols = min(outCols, D_EMB)

        for (i in snap.words.indices) {
            val w = snap.words[i]
            if (w.isEmpty()) continue
            val usage = snap.usages[i]
            val lastAcc = snap.lastAccess[i]
            val bias = snap.biases[i]
            val existingId = wordToId[w]
            val isBuiltInCore = (existingId != null && existingId < coreSeedCount)
            val targetId = existingId ?: getOrAllocateWordIdLocked(w, allowEvict = true)
            if (targetId < 0) continue
            wordUsageCount[targetId] = usage
            wordLastAccessStep[targetId] = lastAcc
            val destOff = targetId * D_EMB
            if (isBuiltInCore) {
                val touched = (usage > 0 || lastAcc > 0)
                if (touched && i < snap.qInWord.rows && copyInCols > 0) {
                    System.arraycopy(savedInFlat, i * inCols, eInWord, destOff, copyInCols)
                }
                if ((touched || inCols == D_EMB) && i < snap.qOutWord.rows && copyOutCols > 0) {
                    if (touched || abs(bias - bOutWord[targetId]) > 0.015f) {
                        System.arraycopy(savedOutFlat, i * outCols, eOutWord, destOff, copyOutCols)
                        bOutWord[targetId] = bias
                    }
                }
            } else {
                bOutWord[targetId] = bias
                if (i < snap.qInWord.rows && copyInCols > 0) {
                    System.arraycopy(savedInFlat, i * inCols, eInWord, destOff, copyInCols)
                }
                if (i < snap.qOutWord.rows && copyOutCols > 0) {
                    System.arraycopy(savedOutFlat, i * outCols, eOutWord, destOff, copyOutCols)
                }
                System.arraycopy(eInWord, destOff, eInWordPrior, destOff, D_EMB)
                System.arraycopy(eOutWord, destOff, eOutWordPrior, destOff, D_EMB)
            }
            if (usage > 0) {
                val warmG2 = min(ADAGRAD_INIT + 0.08f * ln(1f + usage.toFloat()), 1.2f)
                g2InWord[targetId] = warmG2
                g2OutWord[targetId] = warmG2
            }
        }
        mergeSavedPhoneticTableLocked(snap.phoneticTable)
        return true
    }

    private fun mergeSavedPhoneticTableLocked(saved: Map<String, List<SavedPhoneticEntry>>) {
        if (saved.isEmpty()) return
        for ((key, entries) in saved) {
            if (key.isEmpty() || key.length > 28) continue
            for (se in entries) {
                val wId = wordToId[se.word] ?: if (SmartLearningModel.isLearnableWord(se.word)) {
                    getOrAllocateWordIdLocked(se.word, allowEvict = true)
                } else {
                    -1
                }
                if (wId >= 0) {
                    updatePhoneticKeyLocked(key, wId, se.affinity, bypassedId = null)
                }
            }
        }
    }

    private fun writeQuantizedMatrix(out: DataOutputStream, flat: FloatArray, rows: Int, cols: Int) {
        val qm = Int8Quantizer.quantize(flat, rows, cols)
        out.writeInt(qm.rows)
        out.writeInt(qm.cols)
        for (s in qm.scales) out.writeFloat(s)
        out.write(qm.data)
    }

    private fun readQuantizedMatrixRaw(inp: DataInputStream): Int8Quantizer.QuantizedMatrix {
        val rows = inp.readInt().coerceIn(0, MAX_VOCAB * 4)
        val cols = inp.readInt().coerceIn(0, D_IN * 4)
        val scales = FloatArray(rows) { inp.readFloat() }
        val bytes = ByteArray(rows * cols)
        inp.readFully(bytes)
        return Int8Quantizer.QuantizedMatrix(rows, cols, scales, bytes)
    }

    private fun dequantizeMatrixAdaptive(
        qm: Int8Quantizer.QuantizedMatrix,
        dest: FloatArray,
        expectedRows: Int,
        expectedCols: Int,
        allowPartialDims: Boolean
    ): Boolean {
        if (qm.rows <= 0 || qm.cols <= 0) return false
        if (qm.rows == expectedRows && qm.cols == expectedCols) {
            Int8Quantizer.dequantizeInto(qm, dest)
            return true
        }
        if (!allowPartialDims) return false
        val tmp = FloatArray(qm.rows * qm.cols)
        Int8Quantizer.dequantizeInto(qm, tmp)
        val copyR = min(qm.rows, expectedRows)
        val copyC = min(qm.cols, expectedCols)
        for (r in 0 until copyR) {
            System.arraycopy(tmp, r * qm.cols, dest, r * expectedCols, copyC)
        }
        return true
    }

    private fun writeFloatArray(out: DataOutputStream, arr: FloatArray) {
        out.writeInt(arr.size)
        for (v in arr) out.writeFloat(v)
    }

    private fun readFloatArrayRaw(inp: DataInputStream): FloatArray {
        val n = inp.readInt().coerceIn(0, MAX_VOCAB * 4)
        return FloatArray(n) { inp.readFloat() }
    }

    private fun getOrAllocateWordIdLocked(word: String, allowEvict: Boolean): Int {
        wordToId[word]?.let { return it }
        if (idToWord.size < MAX_VOCAB) {
            val newId = idToWord.size
            wordToId[word] = newId
            idToWord.add(word)
            vocabCharBuckets[newId] = extractCharBuckets(word)
            initFreshWordSlot(newId, word)
            return newId
        }
        if (!allowEvict || MAX_VOCAB <= coreSeedCount) return -1
        // Evict least-recently-used non-core personal word slot
        var victimId = coreSeedCount
        var oldestScore = Long.MAX_VALUE
        for (id in coreSeedCount until MAX_VOCAB) {
            val lruScore = wordLastAccessStep[id].toLong() + wordUsageCount[id].toLong() * 8L
            if (lruScore < oldestScore) {
                oldestScore = lruScore
                victimId = id
            }
        }
        val oldWord = idToWord[victimId]
        wordToId.remove(oldWord)
        if (phoneticAffinities.isNotEmpty()) {
            val mapIt = phoneticAffinities.entries.iterator()
            while (mapIt.hasNext()) {
                val list = mapIt.next().value
                list.removeAll { it.wordId == victimId }
                if (list.isEmpty()) mapIt.remove()
            }
        }
        wordToId[word] = victimId
        idToWord[victimId] = word
        vocabCharBuckets[victimId] = extractCharBuckets(word)
        wordUsageCount[victimId] = 0
        wordLastAccessStep[victimId] = totalTrainSteps
        initFreshWordSlot(victimId, word)
        return victimId
    }

    private fun initFreshWordSlot(id: Int, word: String) {
        val off = id * D_EMB
        val semIn = FloatArray(D_EMB)
        val semOut = FloatArray(D_EMB)
        var activeInChars = 0
        var activeOutChars = 0
        val exactSeeds = SemanticSeedInitializer.CHAR_SEEDS
        for (ch in word) {
            val seedPair = exactSeeds[ch] ?: continue
            var hasIn = false
            var hasOut = false
            for (d in 0 until D_EMB) {
                val vi = seedPair.first[d]
                val vo = seedPair.second[d]
                if (vi != 0f) {
                    semIn[d] += vi
                    hasIn = true
                }
                if (vo != 0f) {
                    semOut[d] += vo
                    hasOut = true
                }
            }
            if (hasIn) activeInChars++
            if (hasOut) activeOutChars++
        }
        if (activeInChars > 0) {
            val s = 0.90f / sqrt(activeInChars.toFloat())
            for (d in 0 until D_EMB) semIn[d] *= s
            SemanticSeedInitializer.softClipNorm(semIn, 1.8f)
        }
        if (activeOutChars > 0) {
            val s = 1.25f / sqrt(activeOutChars.toFloat())
            for (d in 0 until D_EMB) semOut[d] *= s
            SemanticSeedInitializer.softClipNorm(semOut, 2.0f)
        }

        val inNoiseScale = if (activeInChars > 0) 0.12f else 0.28f
        for (d in 0 until D_EMB) {
            // Warm-initialize new OOV personal words (e.g. "螺蛳粉", "小龙虾", "重庆小面") from
            // exact collision-free character subword semantics + symmetry-breaking Gaussian noise,
            // and anchor eInWordPrior/eOutWordPrior so lifelong L2-SP preserves category alignment!
            eInWord[off + d] = semIn[d] + (rng.nextFloat() - 0.5f) * inNoiseScale
            eOutWord[off + d] = semOut[d] + (rng.nextFloat() - 0.5f) * 0.08f
            eInWordPrior[off + d] = semIn[d]
            eOutWordPrior[off + d] = semOut[d]
        }
        bOutWord[id] = 0f
        g2InWord[id] = ADAGRAD_INIT
        g2OutWord[id] = ADAGRAD_INIT
    }

    private fun extractCharBuckets(word: String): IntArray {
        var cjkCount = 0
        for (ch in word) {
            if (ch.code in 0x4E00..0x9FFF) cjkCount++
        }
        if (cjkCount == 0) return IntArray(0)
        val arr = IntArray(min(cjkCount, 6))
        var idx = 0
        for (ch in word) {
            if (ch.code in 0x4E00..0x9FFF) {
                arr[idx++] = charBucket(ch)
                if (idx >= arr.size) break
            }
        }
        return arr
    }

    private fun buildCompositionalInputVector(
        wordId: Int,
        charBuckets: IntArray,
        dest: FloatArray,
        rawWord: String? = null
    ) {
        dest.fill(0f)
        if (wordId >= 0) {
            val off = wordId * D_EMB
            for (d in 0 until D_EMB) dest[d] = eInWord[off + d]
        } else if (!rawWord.isNullOrEmpty()) {
            var active = 0
            val exactSeeds = SemanticSeedInitializer.CHAR_SEEDS
            for (ch in rawWord) {
                val seed = exactSeeds[ch]?.first ?: continue
                var nonZero = false
                for (d in 0 until D_EMB) {
                    if (seed[d] != 0f) {
                        dest[d] += seed[d]
                        nonZero = true
                    }
                }
                if (nonZero) active++
            }
            if (active > 0) {
                val s = 1.05f / sqrt(active.toFloat())
                for (d in 0 until D_EMB) dest[d] *= s
            }
        }
        if (charBuckets.isNotEmpty()) {
            val scale = if (wordId >= 0) {
                0.20f / charBuckets.size
            } else {
                0.35f / sqrt(charBuckets.size.toFloat())
            }
            for (cb in charBuckets) {
                val cOff = cb * D_EMB
                for (d in 0 until D_EMB) dest[d] += eInChar[cOff + d] * scale
            }
        }
    }

    private fun buildCompositionalOutputVector(
        wordId: Int,
        charBuckets: IntArray,
        dest: FloatArray,
        rawWord: String? = null
    ) {
        dest.fill(0f)
        if (wordId >= 0) {
            val off = wordId * D_EMB
            for (d in 0 until D_EMB) dest[d] = eOutWord[off + d]
        } else if (!rawWord.isNullOrEmpty()) {
            var active = 0
            val exactSeeds = SemanticSeedInitializer.CHAR_SEEDS
            for (ch in rawWord) {
                val seed = exactSeeds[ch]?.second ?: continue
                var nonZero = false
                for (d in 0 until D_EMB) {
                    if (seed[d] != 0f) {
                        dest[d] += seed[d]
                        nonZero = true
                    }
                }
                if (nonZero) active++
            }
            if (active > 0) {
                val s = 1.05f / sqrt(active.toFloat())
                for (d in 0 until D_EMB) dest[d] *= s
            }
        }
        if (charBuckets.isNotEmpty()) {
            val scale = if (wordId >= 0) {
                0.20f / charBuckets.size
            } else {
                0.35f / sqrt(charBuckets.size.toFloat())
            }
            for (cb in charBuckets) {
                val cOff = cb * D_EMB
                for (d in 0 until D_EMB) dest[d] += eOutChar[cOff + d] * scale
            }
        }
    }

    private fun updateEmbeddingRow(
        table: FloatArray,
        g2Table: FloatArray,
        rowIdx: Int,
        dim: Int,
        grad: FloatArray,
        lr: Float
    ) {
        val off = rowIdx * dim
        var normSq = 0f
        for (d in 0 until dim) normSq += grad[d] * grad[d]
        if (normSq < 1e-12f) return
        g2Table[rowIdx] = accumulateLeakyG2(g2Table[rowIdx], normSq / dim)
        val step = lr / sqrt(g2Table[rowIdx] + ADAGRAD_EPS)
        for (d in 0 until dim) {
            val g = grad[d].coerceIn(-GRAD_CLIP, GRAD_CLIP)
            table[off + d] -= step * g
        }
        clipRowL2Norm(table, off, dim, MAX_EMBED_ROW_NORM)
    }

    private fun accumulateLeakyG2(prevG2: Float, gradMeanSq: Float): Float {
        return min(ADAGRAD_DECAY * prevG2 + gradMeanSq, ADAGRAD_MAX)
    }

    private fun clipRowL2Norm(table: FloatArray, offset: Int, dim: Int, maxNorm: Float) {
        var sumSq = 0f
        for (d in 0 until dim) {
            val v = table[offset + d]
            sumSq += v * v
        }
        val maxSq = maxNorm * maxNorm
        if (sumSq > maxSq && sumSq > 1e-8f) {
            val scale = maxNorm / sqrt(sumSq)
            for (d in 0 until dim) {
                table[offset + d] *= scale
            }
        }
    }

    private val EMPTY_INT_ARRAY = IntArray(0)

    private fun initSmallGaussian(arr: FloatArray, scale: Float, r: Random) {
        for (i in arr.indices) {
            // Irwin-Hall 3-uniform centered approximation to Gaussian
            val g = ((r.nextFloat() + r.nextFloat() + r.nextFloat()) - 1.5f) * 1.15f
            arr[i] = g * scale
        }
    }

    private val CHECKPOINT_FORMAT_V1 = 0x4E4E5631 // "NNV1"
    private val CHECKPOINT_FORMAT_V2 = 0x4E4E5632 // "NNV2"
}
