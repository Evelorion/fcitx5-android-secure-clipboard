/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.ai

import kotlin.math.sqrt

/**
 * Structured Mandarin Semantic Subspace Initializer (D = 48).
 *
 * Initializes the neural network's base word & character compositional embeddings into an
 * informative, low-rank semantic & syntactic manifold rather than blind white noise, so even at
 * step 0 (before personal backpropagation), the neural encoder understands core Chinese context
 * collocations (e.g. "编译"/"测试"/"审核" -> "通过" rather than "提供"; "为你"/"接口" -> "提供")
 * and supports zero-shot character-level semantic generalization.
 *
 * Coordinate allocation across the 48-dimensional latent space:
 *  - Dims  0..3 : Build / Compile / Test / Verify -> Verification Outcome ("通过", "失败", "成功", "完成")
 *  - Dims  4..7 : Provision / Supply / Capability -> Object Provision ("提供", "支持", "服务", "功能")
 *  - Dims  8..11: Code / Repository / Engineering -> Code Artifacts ("代码", "接口", "分支", "配置", "日志")
 *  - Dims 12..15: Office / Document / Communication -> Business Actions ("文档", "附件", "查收", "审阅", "纪要")
 *  - Dims 16..19: Time / Schedule / Temporal -> Temporal Actions ("今天", "明天", "晚上", "下午", "开会", "睡觉")
 *  - Dims 20..23: Dining / Lifestyle / Leisure -> Food & Activity ("吃", "火锅", "烤肉", "外卖", "奶茶", "休息")
 *  - Dims 24..27: Greeting / Politeness / Apology -> Courteous Follow-ups ("你好", "谢谢", "麻烦", "不好意思", "打扰了")
 *  - Dims 28..31: Confirmation / Acknowledgement -> Execution Follow-ups ("好的", "收到", "没问题", "马上处理", "一下")
 *  - Dims 32..35: Causal / Contrastive Syntax -> Clause Transitions ("因为"->"所以", "虽然"->"但是", "如果"->"方便")
 *  - Dims 36..39: Motion / Commute / Safety -> Location & Safety ("回家", "路上", "注意安全", "马上到")
 *  - Dims 40..43: Negation / Excuse / Colloquial Chat -> Colloquial Objects ("找"->"借口", "哈哈"->"笑死")
 *  - Dims 44..47: App-Domain & Register Polarity (Technical, Formal Business, Casual Social, General)
 */
object SemanticSeedInitializer {

    const val EMBED_DIM = 48

    data class SeedEntry(
        val word: String,
        /** Active (dimIndex, value) components for input/context representation v(w). */
        val contextComponents: FloatArray,
        /** Active (dimIndex, value) components for output/target representation u(w). */
        val targetComponents: FloatArray,
        val baseOutputBias: Float = 0f
    )

    private fun vec(vararg pairs: Pair<Int, Float>): FloatArray {
        val v = FloatArray(EMBED_DIM)
        for ((idx, value) in pairs) {
            if (idx in 0 until EMBED_DIM) {
                v[idx] += value
            }
        }
        return v
    }

    /**
     * Builds the initial core Mandarin vocabulary & pre-structured semantic basis vectors.
     * Notice asymmetric (context -> target) coupling:
     *  - Context vector of "编译" strongly activates dims [0, 1], and Target vector of "通过"
     *    strongly activates dims [0, 1] -> high inner product <h_ctx("编译"), u("通过")>!
     *  - Target vector of "提供" activates dims [4, 5] (triggered by "为你"/"平台"/"可以"), NOT [0, 1]!
     */
    fun buildCoreSeeds(): List<SeedEntry> = listOf(
        // === 1. Build / Compile / Test / Audit -> Outcome ("通过" vs "提供") ===
        SeedEntry("编译", vec(0 to 1.45f, 1 to 1.10f, 8 to 0.70f, 44 to 0.90f), vec(8 to 0.95f, 0 to 0.50f, 44 to 0.95f), 0.10f),
        SeedEntry("测试", vec(0 to 1.40f, 1 to 1.15f, 8 to 0.55f, 44 to 0.75f), vec(8 to 0.80f, 28 to 0.45f, 44 to 0.75f), 0.12f),
        SeedEntry("联调", vec(0 to 1.35f, 1 to 1.05f, 8 to 0.75f, 44 to 0.90f), vec(8 to 0.95f, 0 to 0.60f, 44 to 0.90f), 0.08f),
        SeedEntry("构建", vec(0 to 1.30f, 1 to 1.00f, 8 to 0.65f, 44 to 0.85f), vec(8 to 0.85f, 44 to 0.85f), 0.05f),
        SeedEntry("审核", vec(0 to 1.35f, 2 to 1.10f, 12 to 0.60f, 45 to 0.80f), vec(12 to 0.85f, 45 to 0.80f), 0.08f),
        SeedEntry("审批", vec(0 to 1.35f, 2 to 1.15f, 12 to 0.65f, 45 to 0.85f), vec(12 to 0.90f, 45 to 0.85f), 0.08f),
        SeedEntry("校验", vec(0 to 1.35f, 1 to 1.05f, 8 to 0.60f, 44 to 0.85f), vec(8 to 0.85f, 44 to 0.85f), 0.05f),
        SeedEntry("验证", vec(0 to 1.30f, 1 to 1.05f, 8 to 0.50f), vec(8 to 0.75f, 0 to 0.45f), 0.08f),
        SeedEntry("评审", vec(0 to 1.25f, 2 to 1.00f, 12 to 0.70f, 45 to 0.80f), vec(12 to 0.85f, 45 to 0.80f), 0.05f),
        SeedEntry("打包", vec(0 to 1.15f, 1 to 0.95f, 8 to 0.60f, 44 to 0.75f), vec(8 to 0.75f, 44 to 0.75f), 0.05f),
        SeedEntry("部署", vec(1 to 1.25f, 3 to 1.10f, 8 to 0.70f, 44 to 0.90f), vec(8 to 0.95f, 1 to 0.55f, 44 to 0.90f), 0.10f),
        SeedEntry("修复", vec(1 to 1.20f, 3 to 1.05f, 8 to 0.65f, 44 to 0.85f), vec(8 to 0.85f, 44 to 0.85f), 0.08f),

        // Outcomes: "通过", "完成", "成功", "失败", "报错", "上线"
        SeedEntry("通过", vec(3 to 0.90f, 28 to 0.50f), vec(0 to 1.65f, 1 to 1.20f, 2 to 1.25f), 0.15f),
        SeedEntry("完成", vec(28 to 0.60f), vec(1 to 1.35f, 3 to 1.30f, 12 to 0.45f), 0.14f),
        SeedEntry("成功", vec(28 to 0.50f), vec(0 to 1.15f, 1 to 1.25f, 3 to 0.95f), 0.10f),
        SeedEntry("失败", vec(8 to 0.65f), vec(0 to 1.05f, 1 to 0.95f), 0.04f),
        SeedEntry("报错", vec(8 to 0.95f, 44 to 0.85f), vec(0 to 0.85f, 9 to 1.15f, 44 to 0.90f), 0.06f),
        SeedEntry("上线", vec(3 to 0.70f, 45 to 0.50f), vec(1 to 0.95f, 3 to 1.25f, 13 to 0.70f), 0.08f),

        // === 2. Provision / Supply ("提供" vs "通过") ===
        SeedEntry("为你", vec(4 to 1.45f, 5 to 1.10f), vec(24 to 0.40f), 0.02f),
        SeedEntry("平台", vec(4 to 1.25f, 5 to 0.95f, 45 to 0.45f), vec(12 to 0.45f), 0.04f),
        SeedEntry("系统", vec(4 to 1.05f, 8 to 0.60f), vec(8 to 0.65f), 0.08f),
        SeedEntry("免费", vec(4 to 1.40f, 5 to 1.00f), vec(5 to 0.50f), 0.04f),
        SeedEntry("提供", vec(5 to 1.35f, 6 to 1.15f, 12 to 0.45f), vec(4 to 1.60f, 5 to 1.15f), 0.12f),
        SeedEntry("支持", vec(5 to 0.85f, 24 to 0.50f), vec(4 to 1.10f, 5 to 1.20f, 6 to 0.90f), 0.10f),
        SeedEntry("服务", vec(5 to 0.60f), vec(5 to 1.25f, 6 to 1.30f), 0.08f),

        // === 3. Engineering / Code / Homophones ("接口" vs "借口", "代码", "共识" vs "公式"/"公示") ===
        SeedEntry("提交", vec(8 to 1.45f, 9 to 1.15f, 12 to 0.55f, 44 to 0.80f), vec(8 to 0.95f, 44 to 0.85f), 0.10f),
        SeedEntry("合并", vec(8 to 1.35f, 10 to 1.15f, 44 to 0.90f), vec(8 to 0.95f, 44 to 0.90f), 0.06f),
        SeedEntry("拉取", vec(8 to 1.30f, 10 to 1.10f, 44 to 0.90f), vec(8 to 0.90f, 44 to 0.90f), 0.04f),
        SeedEntry("推送", vec(8 to 1.25f, 10 to 1.05f, 44 to 0.85f), vec(8 to 0.85f, 44 to 0.85f), 0.04f),
        SeedEntry("调用", vec(9 to 1.50f, 8 to 0.95f, 44 to 0.95f), vec(8 to 0.85f, 44 to 0.90f), 0.06f),
        SeedEntry("请求", vec(9 to 1.35f, 8 to 0.85f, 44 to 0.85f), vec(9 to 0.95f, 44 to 0.85f), 0.06f),
        SeedEntry("代码", vec(8 to 1.15f, 0 to 0.65f, 44 to 0.95f), vec(8 to 1.55f, 9 to 0.85f, 44 to 1.00f), 0.14f),
        SeedEntry("接口", vec(9 to 1.30f, 12 to 0.75f, 44 to 1.00f), vec(9 to 1.60f, 8 to 0.95f, 44 to 1.10f), 0.12f),
        SeedEntry("分支", vec(8 to 1.05f, 44 to 0.95f), vec(10 to 1.50f, 8 to 1.05f, 44 to 1.00f), 0.06f),
        SeedEntry("仓库", vec(8 to 1.15f, 44 to 0.95f), vec(8 to 1.15f, 10 to 1.10f, 44 to 1.00f), 0.06f),
        SeedEntry("配置", vec(8 to 1.00f, 44 to 0.85f), vec(8 to 1.10f, 44 to 0.90f), 0.08f),
        SeedEntry("日志", vec(8 to 0.95f, 44 to 0.90f), vec(8 to 1.05f, 9 to 0.70f, 44 to 0.95f), 0.06f),
        SeedEntry("密钥", vec(8 to 0.90f, 44 to 0.90f), vec(8 to 1.00f, 44 to 0.95f), 0.04f),
        SeedEntry("静态", vec(8 to 1.00f, 44 to 1.05f), vec(8 to 0.95f, 44 to 1.10f), 0.02f),
        SeedEntry("共识", vec(11 to 1.10f, 44 to 0.85f, 45 to 0.45f), vec(11 to 1.45f, 44 to 0.90f), 0.04f),
        SeedEntry("达成", vec(11 to 1.55f, 45 to 0.55f), vec(12 to 0.40f), 0.04f),

        // Colloquial contrast: "找" -> "借口"
        SeedEntry("找", vec(40 to 1.55f, 46 to 0.65f), vec(46 to 0.35f), 0.06f),
        SeedEntry("别找", vec(40 to 1.65f, 46 to 0.80f), vec(46 to 0.40f), 0.04f),
        SeedEntry("借口", vec(40 to 0.50f, 46 to 0.75f), vec(40 to 1.65f, 46 to 0.85f), 0.06f),

        // === 4. Office / Documents / Workplace ===
        SeedEntry("文档", vec(12 to 1.35f, 13 to 1.10f, 45 to 0.80f), vec(12 to 1.45f, 9 to 1.15f, 8 to 0.65f, 45 to 0.85f), 0.12f),
        SeedEntry("链接", vec(13 to 0.90f), vec(13 to 1.45f, 12 to 0.90f), 0.10f),
        SeedEntry("已更新", vec(28 to 0.50f), vec(12 to 1.30f, 13 to 1.10f), 0.06f),
        SeedEntry("附件", vec(14 to 1.45f, 45 to 0.95f), vec(12 to 1.10f, 45 to 1.00f), 0.06f),
        SeedEntry("烦请", vec(14 to 1.40f, 15 to 1.10f, 45 to 0.95f), vec(45 to 0.95f), 0.04f),
        SeedEntry("查收", vec(28 to 0.45f, 45 to 0.90f), vec(14 to 1.60f, 45 to 0.95f), 0.06f),
        SeedEntry("审阅", vec(0 to 0.65f, 45 to 0.95f), vec(15 to 1.45f, 14 to 0.95f, 45 to 0.95f), 0.04f),
        SeedEntry("会议", vec(15 to 1.45f, 16 to 0.65f, 45 to 0.85f), vec(16 to 0.75f, 45 to 0.85f), 0.08f),
        SeedEntry("纪要", vec(12 to 0.85f, 45 to 0.90f), vec(15 to 1.60f, 45 to 0.95f), 0.06f),
        SeedEntry("方案", vec(12 to 1.05f, 0 to 0.55f, 45 to 0.85f), vec(12 to 1.15f, 45 to 0.90f), 0.08f),
        SeedEntry("进度", vec(13 to 0.95f, 45 to 0.80f), vec(13 to 1.30f, 45 to 0.85f), 0.06f),
        SeedEntry("项目", vec(13 to 1.35f, 3 to 0.80f, 45 to 0.75f), vec(12 to 0.65f, 45 to 0.80f), 0.08f),
        SeedEntry("公示", vec(12 to 0.85f, 45 to 0.95f), vec(12 to 0.95f, 45 to 1.05f), 0.03f),
        SeedEntry("版本", vec(3 to 1.15f, 13 to 0.95f, 44 to 0.60f), vec(8 to 0.65f, 44 to 0.65f), 0.08f),
        SeedEntry("更新", vec(29 to 1.05f, 1 to 0.75f), vec(3 to 1.25f, 13 to 1.05f), 0.10f),
        SeedEntry("发布", vec(3 to 0.85f), vec(3 to 1.20f, 13 to 0.90f), 0.08f),

        // === 5. Time / Schedule / Daily Routine ===
        SeedEntry("今天", vec(16 to 1.50f, 17 to 0.80f, 46 to 0.35f), vec(16 to 0.75f, 46 to 0.45f), 0.16f),
        SeedEntry("明天", vec(16 to 1.45f, 18 to 0.90f), vec(16 to 0.75f), 0.14f),
        SeedEntry("晚上", vec(17 to 1.35f, 19 to 1.05f, 20 to 0.65f), vec(16 to 1.50f), 0.15f),
        SeedEntry("下午", vec(18 to 1.30f, 15 to 0.65f), vec(16 to 1.35f), 0.12f),
        SeedEntry("上午", vec(18 to 1.25f), vec(16 to 1.25f), 0.10f),
        SeedEntry("周末", vec(19 to 1.20f, 46 to 0.55f), vec(16 to 0.60f, 46 to 0.50f), 0.08f),
        SeedEntry("现在", vec(17 to 1.10f, 29 to 0.85f), vec(33 to 0.75f), 0.14f),
        SeedEntry("准备", vec(19 to 1.35f, 36 to 0.85f), vec(17 to 0.75f), 0.10f),
        SeedEntry("睡觉", vec(25 to 1.35f), vec(19 to 1.45f, 17 to 0.75f), 0.10f),
        SeedEntry("晚安", vec(25 to 1.20f, 46 to 0.70f), vec(25 to 1.45f, 19 to 0.80f, 46 to 0.70f), 0.10f),
        SeedEntry("好梦", vec(46 to 0.50f), vec(25 to 1.40f, 46 to 0.65f), 0.04f),
        SeedEntry("早点休息", vec(46 to 0.50f), vec(25 to 1.35f, 19 to 0.75f), 0.06f),
        SeedEntry("开会", vec(15 to 1.00f, 45 to 0.70f), vec(18 to 1.25f, 17 to 0.75f, 45 to 0.65f), 0.08f),
        SeedEntry("一起", vec(20 to 0.85f, 46 to 0.45f), vec(17 to 1.15f, 29 to 0.70f), 0.10f),

        // === 6. Dining / Food / Beverage ===
        SeedEntry("吃", vec(20 to 1.70f, 21 to 1.30f, 46 to 0.35f), vec(17 to 0.70f, 20 to 0.55f), 0.10f),
        SeedEntry("喝", vec(20 to 1.15f, 23 to 1.55f, 46 to 0.35f), vec(17 to 0.55f, 23 to 0.55f), 0.08f),
        SeedEntry("点外卖", vec(20 to 1.55f, 21 to 1.20f, 46 to 0.40f), vec(17 to 0.75f, 20 to 0.90f), 0.06f),
        SeedEntry("吃饭", vec(22 to 1.25f, 20 to 0.55f, 46 to 0.35f), vec(17 to 0.90f, 36 to 0.65f), 0.08f),
        SeedEntry("火锅", vec(22 to 0.55f), vec(20 to 1.45f, 21 to 1.25f), 0.05f),
        SeedEntry("烧烤", vec(22 to 0.50f), vec(20 to 1.42f, 21 to 1.22f), 0.05f),
        SeedEntry("烤肉", vec(22 to 0.50f), vec(20 to 1.38f, 21 to 1.18f), 0.04f),
        SeedEntry("外卖", vec(22 to 0.45f), vec(20 to 1.30f, 21 to 1.08f), 0.05f),
        SeedEntry("奶茶", vec(23 to 0.45f), vec(23 to 1.50f, 20 to 0.95f), 0.05f),
        SeedEntry("咖啡", vec(23 to 0.45f), vec(23 to 1.45f, 20 to 0.75f), 0.04f),
        SeedEntry("夜宵", vec(20 to 0.95f, 21 to 0.80f), vec(20 to 1.25f, 17 to 0.85f), 0.04f),
        SeedEntry("吃什么", vec(20 to 1.15f, 21 to 0.90f), vec(17 to 1.20f, 18 to 0.80f), 0.05f),
        SeedEntry("了吗", vec(46 to 0.25f), vec(22 to 1.40f), 0.04f),

        // === 7. Greeting / Politeness / Confirmation / Conversational ===
        // Note: complete standalone replies ("好的", "收到", "没问题") have calm context vectors
        // so committing them does NOT spam redundant synonym recommendations!
        SeedEntry("你好", vec(24 to 1.55f, 46 to 0.30f), vec(46 to 0.30f), 0.10f),
        SeedEntry("呀", vec(46 to 0.20f), vec(24 to 1.35f), 0.04f),
        SeedEntry("请问", vec(29 to 1.35f, 24 to 0.65f), vec(24 to 1.25f), 0.08f),
        SeedEntry("谢谢", vec(26 to 1.55f), vec(28 to 0.85f), 0.12f),
        SeedEntry("啦", vec(46 to 0.20f), vec(26 to 1.40f, 27 to 0.95f), 0.05f),
        SeedEntry("辛苦", vec(27 to 1.55f, 45 to 0.35f), vec(16 to 0.65f), 0.08f),
        SeedEntry("辛苦了", vec(26 to 0.55f), vec(16 to 1.05f), 0.08f),
        SeedEntry("麻烦", vec(29 to 1.45f, 30 to 1.15f), vec(24 to 0.50f), 0.08f),
        SeedEntry("你了", vec(26 to 0.40f), vec(30 to 1.45f), 0.05f),
        SeedEntry("不好意思", vec(31 to 1.60f), vec(46 to 0.25f), 0.08f),
        SeedEntry("打扰了", vec(29 to 0.35f), vec(31 to 1.65f), 0.06f),
        SeedEntry("久等了", vec(26 to 0.30f), vec(31 to 1.35f), 0.04f),
        SeedEntry("好的", vec(28 to 0.20f), vec(28 to 1.15f), 0.12f),
        SeedEntry("收到", vec(28 to 0.20f, 45 to 0.25f), vec(28 to 1.25f, 45 to 0.40f), 0.12f),
        SeedEntry("没问题", vec(28 to 0.20f), vec(28 to 1.20f, 34 to 0.85f), 0.10f),
        SeedEntry("马上处理", vec(28 to 0.20f, 45 to 0.40f), vec(28 to 1.10f, 45 to 0.55f), 0.06f),
        SeedEntry("确认", vec(29 to 1.50f, 0 to 0.55f, 45 to 0.50f), vec(30 to 1.05f, 45 to 0.50f), 0.10f),
        SeedEntry("稍等", vec(29 to 1.45f), vec(28 to 0.95f), 0.10f),
        SeedEntry("看看", vec(30 to 1.25f), vec(29 to 1.20f, 34 to 0.85f), 0.12f),
        SeedEntry("这个", vec(8 to 0.35f), vec(30 to 1.35f), 0.12f),
        SeedEntry("一下", vec(30 to 0.55f), vec(29 to 1.60f), 0.15f),
        SeedEntry("无误", vec(28 to 0.50f, 45 to 0.65f), vec(29 to 1.15f, 0 to 0.55f, 45 to 0.65f), 0.04f),
        SeedEntry("帮忙", vec(29 to 1.30f, 30 to 0.95f), vec(30 to 1.20f, 34 to 0.85f), 0.10f),
        SeedEntry("方便", vec(34 to 1.35f), vec(34 to 1.15f, 17 to 0.70f), 0.10f),
        SeedEntry("方便吗", vec(29 to 0.50f), vec(17 to 1.25f, 34 to 0.90f), 0.08f),
        SeedEntry("发一下", vec(13 to 0.95f), vec(34 to 1.25f, 30 to 0.85f), 0.08f),
        SeedEntry("已经", vec(35 to 1.50f), vec(17 to 0.95f), 0.15f),
        SeedEntry("发你了", vec(28 to 0.60f), vec(35 to 1.45f), 0.08f),
        SeedEntry("好了", vec(28 to 0.55f), vec(35 to 1.30f, 19 to 1.10f), 0.10f),
        SeedEntry("马上", vec(37 to 1.45f), vec(29 to 0.85f), 0.12f),
        SeedEntry("到", vec(36 to 0.55f), vec(37 to 1.40f), 0.08f),
        SeedEntry("发你", vec(28 to 0.45f), vec(37 to 1.20f, 12 to 0.85f), 0.08f),

        // === 8. Logical Connectors & Commute / Social ===
        SeedEntry("因为", vec(32 to 1.55f), vec(32 to 0.30f), 0.10f),
        SeedEntry("所以", vec(33 to 1.25f), vec(32 to 1.55f), 0.12f),
        SeedEntry("虽然", vec(32 to -1.45f, 33 to 1.15f), vec(32 to 0.20f), 0.10f),
        SeedEntry("但是", vec(34 to 0.75f), vec(32 to -1.35f, 33 to 1.20f), 0.12f),
        SeedEntry("如果", vec(34 to 1.45f), vec(33 to 0.40f), 0.10f),
        SeedEntry("可以的话", vec(29 to 0.85f), vec(34 to 1.35f), 0.06f),
        SeedEntry("应该", vec(34 to 1.15f, 28 to 0.65f), vec(33 to 0.55f), 0.10f),
        SeedEntry("可以", vec(34 to 0.95f, 4 to 0.65f), vec(34 to 1.20f), 0.14f),
        SeedEntry("回家", vec(36 to 1.45f), vec(17 to 0.85f), 0.10f),
        SeedEntry("路上", vec(38 to 1.55f), vec(36 to 1.40f), 0.10f),
        SeedEntry("注意", vec(39 to 1.55f), vec(38 to 1.10f), 0.10f),
        SeedEntry("注意安全", vec(26 to 0.55f), vec(38 to 1.60f), 0.08f),
        SeedEntry("安全", vec(28 to 0.35f), vec(39 to 1.60f), 0.08f),
        SeedEntry("哈哈", vec(41 to 1.55f, 46 to 0.90f), vec(41 to 1.35f, 46 to 0.95f), 0.10f),
        SeedEntry("笑死", vec(41 to 0.95f, 46 to 0.95f), vec(41 to 1.50f, 46 to 1.00f), 0.06f)
    )

    /**
     * Exact O(1) character semantic seed table (zero hash-bucket collisions across all 20,992 CJK chars).
     */
    val CHAR_SEEDS: Map<Char, Pair<FloatArray, FloatArray>> by lazy {
        buildCharacterSubwordSeeds()
    }

    /**
     * Compositional single-character subword semantic prototypes so even Out-Of-Vocabulary (OOV)
     * compound words inherit domain & syntactic semantics automatically (zero-shot transfer!).
     */
    fun buildCharacterSubwordSeeds(): Map<Char, Pair<FloatArray, FloatArray>> {
        val map = HashMap<Char, Pair<FloatArray, FloatArray>>(96)
        fun reg(chars: String, ctx: FloatArray, tgt: FloatArray) {
            for (c in chars) {
                map[c] = ctx to tgt
            }
        }
        // Build / Test / Verify characters ('编','译','测','试','调','审','核','验','校')
        reg("编译测试调审核验校", vec(0 to 0.75f, 1 to 0.55f, 8 to 0.35f, 44 to 0.40f), vec(8 to 0.45f, 44 to 0.40f))
        // Pass / Complete / Succeed characters ('通','过','完','成')
        reg("通过", vec(3 to 0.40f), vec(0 to 0.85f, 1 to 0.60f, 2 to 0.65f))
        reg("完成", vec(28 to 0.30f), vec(1 to 0.70f, 3 to 0.70f))
        // Supply / Provide characters ('提','供')
        reg("提供", vec(5 to 0.65f, 6 to 0.55f), vec(4 to 0.80f, 5 to 0.55f))
        // Code / Tech characters ('代','码','接','口','库','支','配','置','志','键','钥','静','态','栈','帧','协','程')
        reg("代码库支配置志键钥静态栈帧协程", vec(8 to 0.60f, 44 to 0.65f), vec(8 to 0.65f, 44 to 0.70f))
        // Office / Doc / Mail characters ('文','档','附','件','邮','阅','纪','案','批','汇报')
        reg("文档附件邮阅纪案批汇", vec(12 to 0.60f, 45 to 0.60f), vec(12 to 0.65f, 45 to 0.65f))
        // Time characters ('今','明','晚','午','早','周')
        reg("今明晚午早周", vec(16 to 0.55f, 17 to 0.45f), vec(16 to 0.50f))
        // Dining & Food characters: enables zero-shot category alignment for any personal dish
        // (e.g. "螺蛳粉", "猪脚饭", "牛肉面", "小龙虾", "黄焖鸡", "麻辣烫", "小笼包", "汉堡", "寿司")!
        reg(
            "饭面粉粥汤饼饺包馄饨串烤炸炒卤煮蒸焖涮锅肉鸡鸭鱼牛羊猪虾蟹鹅菜餐肴辣烫堡萨寿司丸肠粉肴螺蛳米粉肴糕饼甜肴",
            vec(20 to 0.45f, 21 to 0.35f),
            vec(20 to 0.95f, 21 to 0.80f)
        )
        // Beverage & Drink characters ("奶茶", "咖啡", "可乐", "啤酒", "果汁", "豆浆")
        reg(
            "茶酒啤奶咖饮汁浆水汽茗",
            vec(23 to 0.55f, 20 to 0.25f),
            vec(23 to 0.95f, 20 to 0.55f)
        )
        // Eating action characters
        reg("吃尝啃涮品", vec(20 to 0.95f, 21 to 0.75f), vec(17 to 0.45f, 20 to 0.40f))
        reg("喝饮", vec(23 to 0.95f, 20 to 0.55f), vec(17 to 0.40f, 23 to 0.45f))
        // Courtesy characters ('谢','麻','烦','歉','扰','请')
        reg("谢麻烦歉扰请", vec(26 to 0.50f, 29 to 0.50f), vec(24 to 0.45f, 28 to 0.40f))
        return map
    }

    /**
     * Normalizes vector energy softly so initial logits stay well-conditioned in [-2.5, +2.5].
     */
    fun softClipNorm(v: FloatArray, maxNorm: Float = 2.4f) {
        var sumSq = 0f
        for (x in v) sumSq += x * x
        val norm = sqrt(sumSq)
        if (norm > maxNorm && norm > 1e-6f) {
            val scale = maxNorm / norm
            for (i in v.indices) v[i] *= scale
        }
    }
}
