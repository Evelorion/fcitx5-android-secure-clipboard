/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.ai.AiAssistantClient
import org.fcitx.fcitx5.android.data.ai.ChineseClauseTokenizer
import org.fcitx.fcitx5.android.data.ai.ContinualNeuralNetwork
import org.fcitx.fcitx5.android.data.ai.CustomLlmConfig
import org.fcitx.fcitx5.android.data.ai.EncryptedAiMemoryVault
import org.fcitx.fcitx5.android.data.ai.InMemoryAiKeyProvider
import org.fcitx.fcitx5.android.data.ai.SmartLearningModel
import org.fcitx.fcitx5.android.provider.DataProviderSandbox
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class SmartLearningEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun cand(text: String) = CandidateWord("", text, "")

    private fun newModel(folderName: String): SmartLearningModel {
        val vaultFile = File(tempFolder.newFolder(folderName), "ai_memory.enc")
        return SmartLearningModel(EncryptedAiMemoryVault(vaultFile, InMemoryAiKeyProvider()))
    }

    @Test
    fun analyticalBackpropagationMatchesNumericalFiniteDifferenceGradients() {
        val net = ContinualNeuralNetwork(seed = 42)
        val ctx = listOf("今天", "代码", "编译")
        val pkg = "com.github.android"
        val preedit = "tg"
        val cohort = listOf("通过", "提供", "跳过", "失败")

        val (_, analytical) = net.computeExactLossAndAnalyticalGradientsForVerification(
            contextTokens = ctx,
            packageName = pkg,
            preeditAlpha = preedit,
            cohortWords = cohort
        )

        val eps = 5e-4f
        fun verifyParamSlice(name: String, paramArray: FloatArray, indicesToProbe: IntArray) {
            val gradArr = analytical.getValue(name)
            for (idx in indicesToProbe) {
                val orig = paramArray[idx]
                paramArray[idx] = orig + eps
                val (lossPlus, _) = net.computeExactLossAndAnalyticalGradientsForVerification(ctx, pkg, preedit, cohort)
                paramArray[idx] = orig - eps
                val (lossMinus, _) = net.computeExactLossAndAnalyticalGradientsForVerification(ctx, pkg, preedit, cohort)
                paramArray[idx] = orig

                val numericalGrad = (lossPlus - lossMinus) / (2f * eps)
                val analyticalGrad = gradArr[idx]
                val diff = abs(numericalGrad - analyticalGrad)
                assertTrue(
                    "Gradient mismatch on $name[$idx]: analytical=$analyticalGrad vs numerical=$numericalGrad (diff=$diff)",
                    diff < 2.5e-3f
                )
            }
        }

        verifyParamSlice("w1", net.w1, intArrayOf(0, 17, 129, 513, 1024, 4095))
        verifyParamSlice("b1", net.b1, intArrayOf(0, 7, 31, 63))
        verifyParamSlice("w2", net.w2, intArrayOf(0, 19, 257, 1500, 3071))
        verifyParamSlice("b2", net.b2, intArrayOf(0, 11, 24, 47))
        verifyParamSlice("uAttn", net.uAttn, intArrayOf(0, 3, 9, 15))
        verifyParamSlice("wAttn", net.wAttn, intArrayOf(0, 25, 144, 511))
    }

    @Test
    fun singleAcknowledgementHaoProducesZeroNoiseWhileDiningClauseAssociatesTopPersonalFoods() {
        val model = newModel("hao_and_dining_habits")

        // 1. Typing a single "好", "嗯", or "好的" in WeChat / GitHub / Mail MUST NOT spam random pills!
        assertTrue(model.predictNextWords(listOf("好"), "com.tencent.mm").isEmpty())
        assertTrue(model.predictNextWords(listOf("好"), "com.github.android").isEmpty())
        assertTrue(model.predictNextWords(listOf("嗯"), "com.tencent.mm").isEmpty())
        assertTrue(model.predictNextWords(listOf("好的"), "com.tencent.mm").isEmpty())

        // Even if the user commits standalone "好" 15 times, typing "好" must remain quiet
        repeat(15) {
            model.trainOnCommittedClause("好", emptyList(), "com.tencent.mm")
        }
        assertTrue(model.predictNextWords(listOf("好"), "com.tencent.mm").isEmpty())

        // 2. Simulate user's daily typing history:
        //    - Non-food word "架构" typed 25 times (must NEVER leak into dining predictions!)
        //    - Favorite OOV 4-char dish #1 "重庆小面" typed 9 times standalone (e.g. Meituan search / chat)
        //    - Favorite food #2 "小龙虾" typed 4 times standalone
        //    - Brand food "肯德基" typed 3 times in 4-char clause "吃肯德基"
        repeat(25) {
            model.trainOnCommittedClause("架构", emptyList(), "com.github.android")
        }
        repeat(9) {
            model.trainOnCommittedClause("重庆小面", emptyList(), "com.sankuai.meituan")
        }
        repeat(4) {
            model.trainOnCommittedClause("小龙虾", emptyList(), "com.tencent.mm")
        }
        repeat(3) {
            model.trainOnCommittedClause("吃肯德基", emptyList(), "com.tencent.mm")
        }

        // 3. User commits 4-char phrase "我们去吃" -> must predict personal favorite foods led by #1 most-used!
        val predsQuChi = model.predictNextWords(listOf("我们去吃"), "com.tencent.mm", limit = 6)
        assertTrue("Expected non-empty food predictions after '我们去吃', got $predsQuChi", predsQuChi.isNotEmpty())
        assertFalse("Unrelated high-frequency word '架构' must never appear: $predsQuChi", predsQuChi.contains("架构"))
        assertEquals("User's #1 most-used dish should rank first, got $predsQuChi", "重庆小面", predsQuChi[0])
        assertTrue("Expected '小龙虾' in predictions, got $predsQuChi", predsQuChi.contains("小龙虾"))
        assertTrue("Expected '肯德基' in predictions, got $predsQuChi", predsQuChi.contains("肯德基"))
        assertTrue(
            "9x '重庆小面' must rank ahead of 4x '小龙虾', got $predsQuChi",
            predsQuChi.indexOf("重庆小面") < predsQuChi.indexOf("小龙虾")
        )

        // 4. User commits 5-char clause with modal particle "我们去吃吧" -> particle transparency
        //    must STILL associate with "吃" and surface the user's top personal foods!
        val tailAfterBa = model.trainOnCommittedClause("我们去吃吧", emptyList(), "com.tencent.mm", canLearn = false)
        val predsQuChiBa = model.predictNextWords(tailAfterBa, "com.tencent.mm", limit = 6)
        assertTrue("Expected non-empty food predictions after '我们去吃吧', got $predsQuChiBa", predsQuChiBa.isNotEmpty())
        assertFalse("Unrelated '架构' must never appear: $predsQuChiBa", predsQuChiBa.contains("架构"))
        assertFalse("Modal particle '吧' must never be suggested: $predsQuChiBa", predsQuChiBa.contains("吧"))
        assertEquals("User's #1 most-used dish should rank first after '我们去吃吧', got $predsQuChiBa", "重庆小面", predsQuChiBa[0])
        assertTrue("Expected '小龙虾' after '我们去吃吧', got $predsQuChiBa", predsQuChiBa.contains("小龙虾"))
    }

    @Test
    fun zeroShotSemanticContextResolvesBianYiTgToTongGuoOverTiGong() {
        val model = newModel("zero_shot_semantic")
        val tgCandidates = arrayOf(cand("提供"), cand("通过"), cand("跳过"), cand("推广"))

        // 1. Preceding cursor text contains "刚才把核心模块编译了一下" (with particles "了", "一下" in between!)
        val compileCtx = ChineseClauseTokenizer.extractTrailingContextWindow("刚才把核心模块编译了一下")
        assertEquals(listOf("模块", "编译", "了", "一下"), compileCtx)

        val afterCompile = model.rerankCandidates(
            candidates = tgCandidates,
            contextWindow = compileCtx,
            packageName = "com.github.android",
            preeditRaw = "tg"
        )
        assertEquals("通过", afterCompile.words[0].text)
        assertEquals(1, afterCompile.topNativeIndex)

        // 2. Contrast check: preceding cursor text "平台可以免费为你" + "tg" -> keeps "提供" at #0!
        val supplyCtx = ChineseClauseTokenizer.extractTrailingContextWindow("平台可以免费为你")
        val afterSupply = model.rerankCandidates(
            candidates = tgCandidates,
            contextWindow = supplyCtx,
            packageName = "com.tencent.mm",
            preeditRaw = "tg"
        )
        assertEquals("提供", afterSupply.words[0].text)
        assertEquals(0, afterSupply.topNativeIndex)

        // 3. Zero-shot character-compositional generalization on Out-Of-Vocabulary compound "预编译"
        assertFalse("预编译 must be OOV before test", model.isKnownDynamicWord("预编译"))
        val oovCompile = model.rerankCandidates(
            candidates = tgCandidates,
            contextWindow = listOf("预编译"),
            packageName = "com.github.android",
            preeditRaw = "tg"
        )
        assertEquals("通过", oovCompile.words[0].text)
    }

    @Test
    fun continualNeuralBackpropagationLearnsNonLinearAppAndContextDisambiguation() {
        val model = newModel("continual_nonlinear")
        val jtCandidates = arrayOf(cand("集团"), cand("今天"), cand("静态"), cand("监听"))

        // Train non-linear mapping for identical shorthand "jt":
        // - In GitHub (general): "静态"
        // - In GitHub after "端口": "监听"
        // - In WeChat: "今天"
        var firstLoss = 0f
        var lastLoss = 0f
        repeat(5) { step ->
            val l1 = model.neuralNet.trainContinualStep(
                contextTokens = emptyList(),
                chosenWord = "静态",
                packageName = "com.github.android",
                preeditAlpha = "jt",
                onScreenNegatives = listOf("集团", "今天", "监听")
            )
            model.neuralNet.trainContinualStep(
                contextTokens = listOf("端口"),
                chosenWord = "监听",
                packageName = "com.github.android",
                preeditAlpha = "jt",
                onScreenNegatives = listOf("集团", "今天", "静态")
            )
            model.neuralNet.trainContinualStep(
                contextTokens = emptyList(),
                chosenWord = "今天",
                packageName = "com.tencent.mm",
                preeditAlpha = "jt",
                onScreenNegatives = listOf("集团", "静态", "监听")
            )
            if (step == 0) firstLoss = l1
            lastLoss = l1
        }
        assertTrue("Expected neural cross-entropy loss to decrease ($firstLoss -> $lastLoss)", lastLoss < firstLoss)

        val resGithubStatic = model.rerankCandidates(jtCandidates, emptyList(), "com.github.android", "j t")
        assertEquals("静态", resGithubStatic.words[0].text)
        assertEquals(2, resGithubStatic.topNativeIndex)

        val resGithubPort = model.rerankCandidates(jtCandidates, listOf("端口"), "com.github.android", "j t")
        assertEquals("监听", resGithubPort.words[0].text)
        assertEquals(3, resGithubPort.topNativeIndex)

        val resWechat = model.rerankCandidates(jtCandidates, emptyList(), "com.tencent.mm", "j t")
        assertEquals("今天", resWechat.words[0].text)
        assertEquals(1, resWechat.topNativeIndex)
    }

    @Test
    fun contrastiveHardNegativeBackpropAdaptsPreferenceAndProtectsFullSentences() {
        val model = newModel("contrastive_bypass")
        val cands = arrayOf(cand("借口"), cand("接口"), cand("皆可"))

        // Train "借口" 4 times in WeChat
        repeat(4) {
            model.trainOnCommittedClause(
                committedRaw = "借口",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "jiekou",
                onScreenCandidates = listOf("借口", "接口", "皆可")
            )
        }
        assertEquals(
            "借口",
            model.rerankCandidates(cands, emptyList(), "com.tencent.mm", "jiekou").words[0].text
        )

        // User explicitly bypasses #0 "借口" and taps #1 "接口" 3 times -> margin contrastive backprop flips #0
        repeat(3) {
            model.trainOnCommittedClause(
                committedRaw = "接口",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "jiekou",
                onScreenCandidates = listOf("借口", "接口", "皆可"),
                bypassedTopWord = "借口"
            )
        }
        val flipped = model.rerankCandidates(cands, emptyList(), "com.tencent.mm", "jiekou")
        assertEquals("接口", flipped.words[0].text)
        assertEquals(1, flipped.topNativeIndex)
        assertArrayEquals(intArrayOf(1, 0, 2), flipped.nativeIndices)

        // Full-sentence safety guard: 4-char "测试接口" at #0 is never truncated by 2-char "接口"
        val fullSent = model.rerankCandidates(
            candidates = arrayOf(cand("测试接口"), cand("接口"), cand("测试")),
            contextWindow = emptyList(),
            packageName = "com.tencent.mm",
            preeditRaw = "ce shi jie kou"
        )
        assertEquals("测试接口", fullSent.words[0].text)
        assertEquals(0, fullSent.topNativeIndex)
    }

    @Test
    fun phoneticSubwordNeuralEncoderLearnsPersonalFuzzyPinyinViaBackprop() {
        val model = newModel("phonetic_neural")

        // User types fuzzy "yijin", backspaces to "yijing", and commits "已经" twice
        repeat(3) {
            model.trainOnCommittedClause(
                committedRaw = "已经",
                contextWindow = listOf("现在"),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "yijing",
                abortedTypoPreeditRaw = "yijin",
                onScreenCandidates = listOf("衣襟", "已经", "一斤"),
                enableTypoAdaptive = true
            )
        }

        // Next time user types "yi jin" (missing 'g'), phonetic subword embeddings rank "已经" #0!
        val rescued = model.rerankCandidates(
            candidates = arrayOf(cand("衣襟"), cand("已经"), cand("一斤")),
            contextWindow = listOf("现在"),
            packageName = "com.tencent.mm",
            preeditRaw = "yi jin"
        )
        assertEquals("已经", rescued.words[0].text)
        assertEquals(1, rescued.topNativeIndex)
        assertTrue(model.getDashboardStats().topTypoInsights.any { it.first == "in↔ing" })
    }

    @Test
    fun fullSentenceCommitTrainsNeuralSequenceAndGeneratesNextWords() {
        val model = newModel("neural_generation")

        // Day-1 zero-shot neural next-word prediction from pre-initialized semantic manifold
        val dayOnePreds = model.predictNextWords(listOf("不好意思"), "com.tencent.mm")
        assertTrue("Expected Day-1 neural prediction '打扰了', got $dayOnePreds", dayOnePreds.contains("打扰了"))

        // Continual learning on full-sentence commit with custom personal phrase "螺蛳粉"
        repeat(4) {
            val tail = model.trainOnCommittedClause(
                committedRaw = "我今天晚上想吃螺蛳粉",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm"
            )
            assertTrue(tail.isNotEmpty())
        }
        val learnedPreds = model.predictNextWords(listOf("今天", "晚上", "想", "吃"), "com.tencent.mm")
        assertEquals("螺蛳粉", learnedPreds.firstOrNull())
    }

    @Test
    fun int8QuantizedEncryptedVaultPersistsNeuralWeightsWithoutCleartextAndWipeRotatesKey() {
        val vaultFile = File(tempFolder.newFolder("neural_vault"), "ai_memory.enc")
        val keyProvider = InMemoryAiKeyProvider()
        val model = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))

        repeat(4) {
            model.trainOnCommittedClause(
                committedRaw = "量子纠缠",
                contextWindow = listOf("验证"),
                packageName = "com.github.android",
                committedPreeditRaw = "lzjc"
            )
        }
        model.setCustomLlmConfig(
            CustomLlmConfig(
                endpointUrl = "https://api.example.com/v1/chat/completions",
                apiKey = "sk-neural-secret-2026",
                modelName = "deepseek-chat"
            )
        )
        assertTrue(model.saveToVaultIfDirty(force = true))
        assertTrue(vaultFile.isFile)
        // Int8 + GZIP encrypted checkpoint should stay compact (< 300 KB)
        assertTrue("Expected compact Int8 checkpoint, got ${vaultFile.length()} bytes", vaultFile.length() < 300_000L)

        // Verify zero cleartext leakage on disk
        val rawAscii = vaultFile.readBytes().toString(Charsets.UTF_8)
        assertFalse(rawAscii.contains("量子纠缠"))
        assertFalse(rawAscii.contains("sk-neural-secret-2026"))

        // Restore into a brand-new neural model and verify Int8 dequantized weights preserve learned habit!
        val restored = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))
        assertTrue(restored.loadFromVault())
        assertEquals("sk-neural-secret-2026", restored.getCustomLlmConfig().apiKey)
        val preds = restored.predictNextWords(listOf("验证"), "com.github.android")
        assertTrue("Restored Int8 neural network should predict '量子纠缠', got $preds", preds.contains("量子纠缠"))

        // Wipe destroys vault & rotates hardware key so stolen ciphertext is permanently unreadable
        val stolenBytes = vaultFile.readBytes()
        restored.wipeAll(preserveCustomLlm = false)
        assertFalse(vaultFile.exists())
        vaultFile.writeBytes(stolenBytes)
        assertNull(EncryptedAiMemoryVault(vaultFile, keyProvider).loadNeuralCheckpointInto(ContinualNeuralNetwork()))
    }

    @Test
    fun providerSandboxAndSensitiveTokenGatesHold() {
        val baseDir = tempFolder.newFolder("ext_files")
        val aiVault = File(baseDir, "ai_memory.enc").apply { writeText("cipher") }
        val sandbox = DataProviderSandbox(baseDir)
        assertTrue(sandbox.isRestrictedDisplayName("ai_memory.enc"))
        assertFalse(sandbox.isVisibleEntry(aiVault))

        val model = newModel("privacy_gate")
        val stepsBefore = model.getDashboardStats().totalBackpropSteps
        model.trainOnCommittedClause("839201", emptyList(), "com.tencent.mm")
        model.trainOnCommittedClause("Pass1234", emptyList(), "com.tencent.mm")
        model.trainOnCommittedClause("user@test.com", emptyList(), "com.tencent.mm")
        assertEquals(stepsBefore, model.getDashboardStats().totalBackpropSteps)
    }

    @Test
    fun neuralForwardAndBackwardLatencyAndVocabEvictionBenchmark() {
        val model = newModel("neural_bench")

        // 1. Insert 3,400 unique words to verify hard LRU vocab cap (MAX_VOCAB = 3072)
        for (i in 0 until 3_400) {
            val c1 = (0x4E00 + (i / 64)).toChar()
            val c2 = (0x4E00 + (i % 64)).toChar()
            model.neuralNet.trainContinualStep(
                contextTokens = listOf("编译"),
                chosenWord = "$c1$c2",
                packageName = "com.github.android",
                preeditAlpha = "cs",
                negativeSampleCount = 2
            )
        }
        assertTrue(
            "Vocab must stay strictly bounded <= ${ContinualNeuralNetwork.MAX_VOCAB}",
            model.neuralNet.vocabSize() <= ContinualNeuralNetwork.MAX_VOCAB
        )

        val cands16 = Array(16) { idx -> cand("${(0x4E10 + idx).toChar()}${(0x4E20 + idx).toChar()}") }
        val ctx = listOf("刚才", "模块", "编译", "了")

        // Warmup JIT
        repeat(300) {
            model.rerankCandidates(cands16, ctx, "com.github.android", "tg")
            model.neuralNet.trainContinualStep(ctx, "通过", "com.github.android", "tg", listOf("提供"), negativeSampleCount = 4)
        }

        val fwdNs = LongArray(1_000)
        for (i in fwdNs.indices) {
            val t0 = System.nanoTime()
            model.rerankCandidates(cands16, ctx, "com.github.android", "tg")
            fwdNs[i] = System.nanoTime() - t0
        }
        fwdNs.sort()

        val bwdNs = LongArray(500)
        for (i in bwdNs.indices) {
            val t0 = System.nanoTime()
            model.neuralNet.trainContinualStep(ctx, "通过", "com.github.android", "tg", listOf("提供", "跳过"), negativeSampleCount = 4)
            bwdNs[i] = System.nanoTime() - t0
        }
        bwdNs.sort()

        val fwdAvgUs = fwdNs.average() / 1_000.0
        val fwdP99Us = fwdNs[(fwdNs.size * 0.99).toInt()] / 1_000.0
        val bwdAvgUs = bwdNs.average() / 1_000.0
        val bwdP99Us = bwdNs[(bwdNs.size * 0.99).toInt()] / 1_000.0
        println(
            "ContinualNeuralNetwork Benchmark: Forward(16 cands) avg=${"%.2f".format(fwdAvgUs)} µs (P99=${"%.2f".format(fwdP99Us)} µs) | " +
                "Backward(AdaGrad+Attn+MLP) avg=${"%.2f".format(bwdAvgUs)} µs (P99=${"%.2f".format(bwdP99Us)} µs)"
        )

        assertTrue("Neural forward avg must be < 300 µs, was $fwdAvgUs µs", fwdAvgUs < 300.0)
        assertTrue("Neural backward avg must be < 600 µs, was $bwdAvgUs µs", bwdAvgUs < 600.0)
    }

    @Test
    fun lifelong5000StepPlasticityAntiOssificationAndNormStabilityTest() {
        val model = newModel("lifelong_plasticity")
        val net = model.neuralNet
        val words = arrayOf("编译", "通过", "接口", "文档", "提交", "代码", "测试", "部署", "今天", "晚上")

        // Simulate 5,000 continual online backprop steps (months of intensive typing on a single word set!)
        for (step in 0 until 5_000) {
            val prev = words[step % words.size]
            val target = words[(step + 1) % words.size]
            val loss = net.trainContinualStep(
                contextTokens = listOf(prev),
                chosenWord = target,
                packageName = "com.github.android",
                preeditAlpha = "cs",
                onScreenNegatives = listOf("提供", "借口"),
                negativeSampleCount = 3
            )
            assertFalse("Loss became NaN/Infinite at step $step", loss.isNaN() || loss.isInfinite())
        }

        // 1. Verify all weight matrices remained strictly finite & bounded (zero norm explosion!)
        for (v in net.w1) assertFalse(v.isNaN() || v.isInfinite() || abs(v) > 5f)
        for (v in net.w2) assertFalse(v.isNaN() || v.isInfinite() || abs(v) > 5f)
        for (v in net.uAttn) assertFalse(v.isNaN() || v.isInfinite() || abs(v) > 4f)

        // 2. Anti-Ossification Check: even AFTER 5,000 steps on the exact same app & context,
        // the leaky/bounded second-moment optimizer MUST still adapt to a brand-new preference within 3 steps!
        repeat(3) {
            net.trainContinualStep(
                contextTokens = listOf("编译"),
                chosenWord = "秒过",
                packageName = "com.github.android",
                preeditAlpha = "mg",
                onScreenNegatives = listOf("没过", "跳过"),
                bypassedTopWord = "没过"
            )
        }
        val postLifelongRerank = model.rerankCandidates(
            candidates = arrayOf(cand("没过"), cand("秒过"), cand("跳过")),
            contextWindow = listOf("编译"),
            packageName = "com.github.android",
            preeditRaw = "mg"
        )
        assertEquals("秒过", postLifelongRerank.words[0].text)
        assertEquals(1, postLifelongRerank.topNativeIndex)
    }

    @Test
    fun offlineAssistantTransformsAndEndpointSecurityRulesWork() {
        val formatted = AiAssistantClient.panguFormat("今天在Android17上测试Rime输入法v1.8,速度很快!")
        assertEquals("今天在 Android17 上测试 Rime 输入法 v1.8，速度很快！", formatted)

        val masked = AiAssistantClient.maskPrivacyPii(
            "手机13812345678，邮箱alice.dev@gmail.com，内网192.168.31.45"
        )
        assertEquals("手机138****5678，邮箱a***@gmail.com，内网192.168.*.*", masked)

        assertTrue(AiAssistantClient.isAllowedEndpointUrl("https://api.deepseek.com/v1/chat/completions"))
        assertTrue(AiAssistantClient.isAllowedEndpointUrl("http://127.0.0.1:11434/v1/chat/completions"))
        assertFalse(AiAssistantClient.isAllowedEndpointUrl("http://api.deepseek.com/v1/chat/completions"))
    }

    @Test
    fun appUpdatePersistenceRecoversFromTruncatedVaultProtectsTransientKeystoreAndMergesAcrossSeedUpgrades() {
        val dir = tempFolder.newFolder("app_update_persistence")
        val vaultFile = File(dir, EncryptedAiMemoryVault.VAULT_FILE_NAME)
        val bakFile = File(dir, EncryptedAiMemoryVault.VAULT_BACKUP_FILE_NAME)
        val keyProvider = InMemoryAiKeyProvider()

        // 1. User trains personal words & fuzzy habits on old APK version, flushing twice so both
        //    primary ai_memory.enc and ai_memory.enc.bak exist on disk
        val modelV1 = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))
        repeat(6) {
            modelV1.trainOnCommittedClause("重庆小面", emptyList(), "com.sankuai.meituan")
        }
        assertTrue(modelV1.saveToVaultIfDirty(force = true))
        repeat(4) {
            modelV1.trainOnCommittedClause(
                committedRaw = "量子算子",
                contextWindow = listOf("验证"),
                packageName = "com.github.android",
                committedPreeditRaw = "yijing",
                abortedTypoPreeditRaw = "yijin"
            )
        }
        assertTrue(modelV1.saveToVaultIfDirty(force = true))
        assertTrue(vaultFile.isFile && bakFile.isFile)

        // 2. Simulate SIGKILL mid-write during APK update (primary ai_memory.enc truncated to 5 bytes):
        //    updated app MUST automatically recover from ai_memory.enc.bak and self-heal primary!
        vaultFile.writeBytes(byteArrayOf(0x46, 0x35, 0x00, 0x01, 0x02))
        val modelAfterKill = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))
        assertTrue("Expected automatic recovery from .bak vault", modelAfterKill.loadFromVault())
        assertTrue("Expected '重庆小面' preserved after .bak recovery", modelAfterKill.isKnownDynamicWord("重庆小面"))
        // Re-persist latest state so primary contains both "重庆小面" and "量子算子"
        repeat(4) {
            modelAfterKill.trainOnCommittedClause("量子算子", listOf("验证"), "com.github.android")
        }
        assertTrue(modelAfterKill.saveToVaultIfDirty(force = true))

        // 3. Simulate transient Android Keystore busy/unavailable at cold boot right after APK update:
        //    typing new words while protected MUST NEVER clobber existing ai_memory.enc, and once
        //    Keystore recovers, saving MUST non-destructively merge old + new habits!
        keyProvider.simulateTransientUnavailable = true
        val modelTransient = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))
        assertFalse(modelTransient.loadFromVault())
        repeat(5) {
            modelTransient.trainOnCommittedClause("潮汕牛肉锅", emptyList(), "com.tencent.mm")
        }
        assertFalse(
            "Must refuse to overwrite existing on-disk vault while Keystore is transiently unavailable",
            modelTransient.saveToVaultIfDirty(force = true)
        )

        // Keystore becomes ready again -> save recovers disk vault and merges "潮汕牛肉锅" on top!
        keyProvider.simulateTransientUnavailable = false
        assertTrue(modelTransient.saveToVaultIfDirty(force = true))

        val modelMergedVerify = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))
        assertTrue(modelMergedVerify.loadFromVault())
        assertTrue(modelMergedVerify.isKnownDynamicWord("重庆小面"))
        assertTrue(modelMergedVerify.isKnownDynamicWord("量子算子"))
        assertTrue(modelMergedVerify.isKnownDynamicWord("潮汕牛肉锅"))
        val diningPreds = modelMergedVerify.predictNextWords(listOf("我们去吃吧"), "com.tencent.mm")
        assertTrue("Merged dining predictions should include both old & new personal dishes: $diningPreds",
            diningPreds.contains("重庆小面") && diningPreds.contains("潮汕牛肉锅"))
        val codePreds = modelMergedVerify.predictNextWords(listOf("验证"), "com.github.android")
        assertTrue("Merged coding predictions should retain '量子算子': $codePreds", codePreds.contains("量子算子"))

        // 4. Verify portable PBKDF2-HMAC-SHA256 (210k) + AES-256-GCM .fcai backup across clean reinstall / new phone!
        val backupBytes = modelMergedVerify.exportPortableBackup("StrongPass#2026".toCharArray())
        assertTrue(backupBytes != null && backupBytes.size > 64)
        val rawStr = backupBytes!!.toString(Charsets.UTF_8)
        assertFalse(rawStr.contains("重庆小面"))
        assertFalse(rawStr.contains("潮汕牛肉锅"))

        val newPhoneModel = newModel("new_phone_reinstall")
        repeat(4) {
            newPhoneModel.trainOnCommittedClause("桂林卤粉", emptyList(), "com.tencent.mm")
        }
        // Wrong passphrase must fail cleanly without harming existing newPhoneModel habits
        assertFalse(newPhoneModel.importPortableBackup(backupBytes, "WrongPass999".toCharArray()))
        assertTrue(newPhoneModel.isKnownDynamicWord("桂林卤粉"))

        // Correct passphrase merges backup habits with newPhoneModel's existing "桂林卤粉"!
        assertTrue(newPhoneModel.importPortableBackup(backupBytes, "StrongPass#2026".toCharArray(), mergeIntoExisting = true))
        assertTrue(newPhoneModel.isKnownDynamicWord("桂林卤粉"))
        assertTrue(newPhoneModel.isKnownDynamicWord("重庆小面"))
        assertTrue(newPhoneModel.isKnownDynamicWord("潮汕牛肉锅"))
        assertTrue(newPhoneModel.isKnownDynamicWord("量子算子"))
    }

    @Test
    fun fullPinyinCommitsAutomaticallyTransferToJianpinEvenForDeepBottomCandidates() {
        val dir = tempFolder.newFolder("full_pinyin_to_jianpin")
        val vaultFile = File(dir, EncryptedAiMemoryVault.VAULT_FILE_NAME)
        val keyProvider = InMemoryAiKeyProvider()
        val model = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))

        // 1. User types Full Pinyin several times (normal Spacebar/#0 commits, zero Jianpin typed yet!):
        //    - Space-delimited Rime preedit: "chong qing xiao mian" -> "重庆小面" (4x)
        //    - Unsegmented Full Pinyin: "luosifen" -> "螺蛳粉" (3x)
        //    - Compound multi-lexicon phrase: "chong qing huo guo" -> "重庆火锅" (3x)
        //    - Inside a full 8-char sentence: "今天去吃潮汕牛肉" ("jin tian qu chi chao shan niu rou") (3x)
        repeat(4) {
            model.trainOnCommittedClause(
                committedRaw = "重庆小面",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "chong qing xiao mian"
            )
        }
        repeat(3) {
            model.trainOnCommittedClause(
                committedRaw = "螺蛳粉",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "luosifen"
            )
        }
        repeat(3) {
            model.trainOnCommittedClause(
                committedRaw = "重庆火锅",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "chong qing huo guo"
            )
        }
        repeat(3) {
            model.trainOnCommittedClause(
                committedRaw = "今天去吃潮汕牛肉",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "jin tian qu chi chao shan niu rou"
            )
        }

        // 2. Now user types ONLY Jianpin "cqxm" where Rime places 2-char partial "重庆" at #0,
        //    other 4-char phrases in #1..#37, and "重庆小面" buried at the bottom (#38 out of 45)!
        val cqxmList = Array(45) { idx ->
            when (idx) {
                0 -> cand("重庆")
                1 -> cand("长期项目")
                2 -> cand("产权项目")
                38 -> cand("重庆小面")
                else -> cand("候选词${(0x4E00 + idx).toChar()}")
            }
        }
        val rerankedCqxm = model.rerankCandidates(cqxmList, emptyList(), "com.tencent.mm", "c q x m")
        assertEquals("Full-Pinyin learned '重庆小面' must vault to #0 on Jianpin 'cqxm'", "重庆小面", rerankedCqxm.words[0].text)
        assertEquals(38, rerankedCqxm.topNativeIndex)
        // Verify bijection: zero duplicate or missing candidates across all 45 slots
        assertEquals(45, rerankedCqxm.nativeIndices.toSet().size)

        // Retroflex-digraph Jianpin ("chqxm") must ALSO promote "重庆小面" to #0!
        val rerankedChqxm = model.rerankCandidates(cqxmList, emptyList(), "com.tencent.mm", "ch'q'x'm")
        assertEquals("重庆小面", rerankedChqxm.words[0].text)
        assertEquals(38, rerankedChqxm.topNativeIndex)

        // 3. Unsegmented Full-Pinyin "luosifen" -> Jianpin "lsf" (buried at #42 out of 48)
        val lsfList = Array(48) { idx ->
            when (idx) {
                0 -> cand("老师傅")
                1 -> cand("老地方")
                42 -> cand("螺蛳粉")
                else -> cand("粉词${(0x4E50 + idx).toChar()}")
            }
        }
        val rerankedLsf = model.rerankCandidates(lsfList, emptyList(), "com.tencent.mm", "lsf")
        assertEquals("螺蛳粉", rerankedLsf.words[0].text)
        assertEquals(42, rerankedLsf.topNativeIndex)

        // 4. Compound phrase "重庆火锅" (previously split into ["重庆","火锅"]) -> Jianpin "cqhg" (at #33)
        val cqhgList = Array(40) { idx ->
            when (idx) {
                0 -> cand("重庆")
                1 -> cand("长期合规")
                33 -> cand("重庆火锅")
                else -> cand("锅词${(0x4EA0 + idx).toChar()}")
            }
        }
        val rerankedCqhg = model.rerankCandidates(cqhgList, emptyList(), "com.tencent.mm", "cqhg")
        assertEquals("重庆火锅", rerankedCqhg.words[0].text)
        assertEquals(33, rerankedCqhg.topNativeIndex)

        // 5. Token learned inside a full 8-char sentence ("今天去吃潮汕牛肉") -> Jianpin "csnr" (at #30)
        val csnrList = Array(36) { idx ->
            when (idx) {
                0 -> cand("测试内容")
                1 -> cand("参数内容")
                30 -> cand("潮汕牛肉")
                else -> cand("肉词${(0x4F00 + idx).toChar()}")
            }
        }
        val rerankedCsnr = model.rerankCandidates(csnrList, emptyList(), "com.tencent.mm", "csnr")
        assertEquals("潮汕牛肉", rerankedCsnr.words[0].text)
        assertEquals(30, rerankedCsnr.topNativeIndex)

        // 6. Save & reload encrypted NNV2 vault -> Full-Pinyin -> Jianpin memory survives app restarts!
        assertTrue(model.saveToVaultIfDirty(force = true))
        val reloaded = SmartLearningModel(EncryptedAiMemoryVault(vaultFile, keyProvider))
        assertTrue(reloaded.loadFromVault())
        val afterReload = reloaded.rerankCandidates(cqxmList, emptyList(), "com.tencent.mm", "cqxm")
        assertEquals("重庆小面", afterReload.words[0].text)
        assertEquals(38, afterReload.topNativeIndex)
    }

    @Test
    fun deepBottomCandidateExplicitSelectionPromotesInTwoTapsAndTriggersDeepRecall() {
        val model = newModel("deep_bottom_selection")

        // 1. 140 single-character homophones for "yi", with user's character "熠" buried at index #115!
        val yiCandidates140 = Array(140) { idx ->
            when (idx) {
                0 -> cand("一")
                1 -> cand("以")
                2 -> cand("已")
                115 -> cand("熠")
                else -> cand("${(0x5100 + idx).toChar()}")
            }
        }
        val firstBatch64 = yiCandidates140.copyOfRange(0, 64)
        assertFalse(model.neuralNet.hasUnseenLearnedCandidateForPreedit("yi", firstBatch64))

        // Tap #1 from deep expanded grid (rank #115, bypassing #0 "一"):
        model.trainOnCommittedClause(
            committedRaw = "熠",
            contextWindow = emptyList(),
            packageName = "com.tencent.mm",
            committedPreeditRaw = "yi",
            onScreenCandidates = listOf("一", "以", "已"),
            bypassedTopWord = "一",
            explicitSelectionDepth = 115
        )
        // Targeted Deep Recall MUST detect that "熠" is missing from Rime's initial 64-candidate batch!
        assertTrue(
            "Deep recall must trigger when learned '熠' is buried beyond initial 64 batch",
            model.neuralNet.hasUnseenLearnedCandidateForPreedit("yi", firstBatch64)
        )
        val afterOneTap = model.rerankCandidates(yiCandidates140, emptyList(), "com.tencent.mm", "yi")
        val posAfterOneTap = afterOneTap.words.indexOfFirst { it.text == "熠" }
        assertTrue(
            "1 deep tap at #115 should immediately lift '熠' onto top horizontal bar (<= 2), got $posAfterOneTap",
            posAfterOneTap in 0..2
        )

        // Tap #2: "熠" MUST lock cleanly into #0!
        model.trainOnCommittedClause(
            committedRaw = "熠",
            contextWindow = emptyList(),
            packageName = "com.tencent.mm",
            committedPreeditRaw = "yi",
            onScreenCandidates = listOf("一", "以", "已"),
            bypassedTopWord = "一",
            explicitSelectionDepth = maxOf(1, posAfterOneTap)
        )
        val afterTwoTaps = model.rerankCandidates(yiCandidates140, emptyList(), "com.tencent.mm", "yi")
        assertEquals("2 explicit taps must promote #115 candidate straight to #0", "熠", afterTwoTaps.words[0].text)
        assertEquals(115, afterTwoTaps.topNativeIndex)
        assertEquals(140, afterTwoTaps.nativeIndices.toSet().size)

        // 2. Ambiguous single-syllable "xian" where Rime's #0 is 2-char "西安", and user explicitly taps
        //    1-char "显" at #28 twice -> must overtake 2-char "西安" without polluting 2-letter Jianpin "xa"!
        val xianCandidates = Array(35) { idx ->
            when (idx) {
                0 -> cand("西安")
                1 -> cand("先")
                2 -> cand("现")
                28 -> cand("显")
                else -> cand("${(0x5200 + idx).toChar()}")
            }
        }
        repeat(2) {
            model.trainOnCommittedClause(
                committedRaw = "显",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "xi an",
                onScreenCandidates = listOf("西安", "先", "现"),
                bypassedTopWord = "西安",
                explicitSelectionDepth = 28
            )
        }
        val rerankedXian = model.rerankCandidates(xianCandidates, emptyList(), "com.tencent.mm", "xi an")
        assertEquals("Explicitly tapped 1-char '显' must overtake 2-char '西安' on 'xian'", "显", rerankedXian.words[0].text)
        assertEquals(28, rerankedXian.topNativeIndex)

        // 3. Multi-segment Rime preedit with leading converted CJK prefix ("去吃chong qing xiao mian" -> "去吃重庆小面"):
        repeat(2) {
            model.trainOnCommittedClause(
                committedRaw = "去吃重庆小面",
                contextWindow = emptyList(),
                packageName = "com.tencent.mm",
                committedPreeditRaw = "去吃chong qing xiao mian",
                bypassedTopWord = "长期项目",
                explicitSelectionDepth = 35
            )
        }
        val segmentedCommitJianpin = Array(40) { idx ->
            when (idx) {
                0 -> cand("长期项目")
                35 -> cand("重庆小面")
                else -> cand("面词${(0x5300 + idx).toChar()}")
            }
        }
        val rescuedFromMultiSeg = model.rerankCandidates(segmentedCommitJianpin, emptyList(), "com.tencent.mm", "cqxm")
        assertEquals("重庆小面", rescuedFromMultiSeg.words[0].text)
        assertEquals(35, rescuedFromMultiSeg.topNativeIndex)
    }
}
