/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.ai

import kotlin.math.abs
import kotlin.math.min

/**
 * Ultra-fast (< 15 µs) Reverse Maximum Matching (RMM / 逆向最大匹配) Mandarin tokenizer &
 * Pinyin syllable / fuzzy-phonetic analyzer for on-device IME context extraction.
 *
 * Solves two critical real-world Chinese IME problems:
 *  1. Full-sentence Rime commits (e.g. "我今天晚上去吃火锅") must be segmented into semantic
 *     word units ["我", "今天", "晚上", "去", "吃", "火锅"] so N-grams learn internal transitions
 *     and next-word prediction triggers from the true trailing word rather than failing on an
 *     unseen 9-character blob.
 *  2. Grammatical particles ("了", "的", "过", "着", "个") sitting between verb and object
 *     (e.g. "提交了" + "代码") are recognized so skip-bigram context ("提交" -> "代码") activates.
 */
object ChineseClauseTokenizer {

    private const val MAX_WORD_LEN = 5

    val GRAMMAR_PARTICLES: Set<String> = setOf(
        "了", "的", "地", "得", "着", "过", "个", "把", "被", "给", "在", "去", "来", "一下"
    )

    /**
     * Trailing aspect, quantifier, and modal particles that sit after a content verb
     * (e.g. "我们去吃吧", "去吃点", "吃个", "编译了") without changing the governing verb's
     * semantic expectation.
     */
    val TRAILING_TRANSPARENT_PARTICLES: Set<String> = setOf(
        "了", "的", "着", "过", "个", "点", "些",
        "吧", "呢", "啊", "呀", "嘛", "啦", "哦", "噢", "喔", "呗", "呐", "哇"
    )

    /**
     * Single-character standalone acknowledgements / interjections that form a complete reply
     * on their own (e.g. typing a single "好", "嗯", "行") and should NOT pop up unsolicited
     * next-word recommendations unless strong personal multi-step habit exists.
     */
    val SINGLE_CHAR_COMPLETE_REPLIES: Set<String> = setOf(
        "好", "嗯", "哦", "噢", "喔", "行", "中", "对", "是", "妥", "成",
        "哈", "啊", "呀", "吧", "呢", "吗", "啦", "呗", "嘛", "哇", "唉", "嘿"
    )

    /**
     * Common single-character Mandarin pronouns, core clause verbs, prepositions, adverbs, and
     * grammatical/modal particles that naturally stand alone as 1-char tokens and must NOT be
     * glued onto adjacent OOV proper nouns (e.g. "吃小龙虾吧" -> ["吃", "小龙虾", "吧"]).
     * Descriptive noun prefixes like '小'/'大'/'老'/'新' are intentionally excluded so dish and
     * proper names ("小龙虾", "小笼包", "大盘鸡", "老友粉") coalesce intact!
     */
    private const val STANDALONE_SINGLE_CHARS =
        "我你他她它这那哪谁什怎几多的了地得着过个把被给在去来想看吃喝说做打买拿发找用有" +
            "是没有不未别莫也就还都很太和跟与同或但而却因所如若虽比从到向往对为按让叫使请再又才刚只光先更最" +
            "吧吗呢啊呀嘛哦噢喔哈啦呗呐哇嗯哼唉" +
            "一二三四五六七八九十百千万亿零点些次遍回趟年岁天号月日时分秒人"

    /**
     * Compact core high-frequency Mandarin multi-character word lexicon (~520 core words)
     * supplemented dynamically at runtime by the user's personal learned vocabulary and seed graph.
     */
    val CORE_LEXICON: Set<String> = setOf(
        "一下", "核心", "模块", "端口",
        // Pronouns & determiners
        "我们", "你们", "他们", "她们", "它们", "自己", "大家", "别人", "这个", "那个",
        "这些", "那些", "这里", "那里", "这边", "那边", "哪里", "哪个", "什么", "怎么",
        "怎样", "为什么", "多少", "几个", "这样", "那样", "这么", "那么",
        // Time & frequency
        "今天", "明天", "昨天", "后天", "前天", "现在", "刚才", "马上", "稍等", "已经",
        "正在", "一直", "最近", "以前", "以后", "之后", "之前", "上午", "中午", "下午",
        "晚上", "早上", "凌晨", "周末", "下周", "上周", "今年", "明年", "去年", "时候",
        "时间", "每天", "经常", "偶尔", "突然", "终于", "刚刚", "立刻", "随时",
        // Connectors & adverbs
        "因为", "所以", "虽然", "但是", "不过", "其实", "如果", "或者", "还是", "而且",
        "并且", "然后", "接着", "最后", "首先", "另外", "此外", "顺便", "主要", "可能",
        "应该", "可以", "能够", "需要", "必须", "一定", "肯定", "也许", "大概", "差不多",
        "非常", "特别", "比较", "有点", "稍微", "简直", "完全", "确实", "真的", "真是",
        "不用", "不要", "不能", "不会", "不是", "没有", "没什么", "没关系", "没问题", "不好意思",
        // Common conversational verbs & phrases
        "你好", "谢谢", "麻烦", "辛苦", "收到", "好的", "明白", "知道", "觉得", "感觉",
        "认为", "希望", "喜欢", "准备", "开始", "结束", "完成", "继续", "休息", "睡觉",
        "起床", "吃饭", "回家", "出门", "出发", "路上", "注意", "安全", "小心", "帮忙",
        "看看", "试试", "问问", "说说", "聊聊", "发给", "发送", "转发", "回复", "联系",
        "确认", "检查", "处理", "解决", "安排", "决定", "同意", "支持", "理解", "担心",
        "放心", "客气", "打扰", "久等", "晚安", "早安", "拜拜", "再见", "请问", "方便",
        "能不能", "可不可以", "有没有", "是不是", "好不好", "行不行", "对不对", "怎么样",
        // Daily nouns & objects (expanded dining & lifestyle lexicon)
        "火锅", "烧烤", "烤肉", "奶茶", "咖啡", "外卖", "晚饭", "午饭", "早饭", "早餐",
        "午餐", "晚餐", "夜宵", "宵夜", "汉堡", "披萨", "寿司", "拉面", "米线", "米粉",
        "冒菜", "串串", "麻辣烫", "螺蛳粉", "小龙虾", "小笼包", "牛肉面", "猪脚饭", "黄焖鸡",
        "烤鱼", "炸鸡", "卤味", "炒菜", "盖饭", "盒饭", "水饺", "饺子", "包子", "馄饨",
        "粥铺", "甜品", "蛋糕", "水果", "零食", "饮料", "可乐", "啤酒", "果汁", "豆浆",
        "好吃", "好喝", "好玩", "好看", "好用",
        "电影", "音乐",
        "游戏", "手机", "电脑", "充电", "快递", "地址", "电话", "消息", "微信",
        "朋友", "同事", "老板", "客户", "同学", "老师", "家人", "地方", "位置", "楼下",
        "楼上", "公司", "学校", "医院", "机场", "高铁", "地铁", "打车", "开车", "堵车",
        "天气", "下雨", "感冒", "身体", "心情", "事情", "情况", "意思", "原因", "结果",
        "办法", "方法", "建议", "意见", "想法", "计划", "安排",
        // Tech & coding domain
        "代码", "接口", "编译", "部署", "上线", "测试", "联调", "调试", "报错", "异常",
        "崩溃", "闪退", "修复", "提交", "合并", "分支", "仓库", "拉取", "推送", "回滚",
        "版本", "发布", "构建", "打包", "签名", "密钥", "加密", "解密", "权限", "配置",
        "参数", "变量", "函数", "方法", "模块", "组件", "架构", "算法", "模型", "性能",
        "内存", "延迟", "并发", "线程", "协程", "异步", "缓存", "数据库", "索引", "字段",
        "指针", "终端", "日志", "脚本", "框架", "依赖", "镜像", "容器", "服务", "服务器",
        "网络", "请求", "响应", "返回", "数据", "文件", "目录", "路径", "系统", "输入法",
        "键盘", "词库", "候选", "主题", "配色",
        // Workplace & business domain
        "文档", "链接", "附件", "邮件", "查收", "审阅", "烦请", "同步", "排期", "跟进",
        "纪要", "会议", "开会", "汇报", "方案", "评审", "进度", "项目", "需求", "产品",
        "设计", "研发", "运营", "对齐", "归档", "审批", "申请", "报销", "合同", "发票",
        "抄送", "协助", "配合", "预计", "截止", "总结", "复盘", "目标", "指标", "预算"
    )

    /**
     * Segments a contiguous CJK/Latin text into semantic tokens using Reverse Maximum Matching (RMM).
     * Runs in O(N) time with zero regex allocations.
     */
    fun segment(
        text: String,
        dynamicKnownWords: ((String) -> Boolean)? = null
    ): List<String> {
        if (text.isEmpty()) return emptyList()
        // Extract contiguous CJK or pure alphabetic spans
        val resultReversed = ArrayList<String>(8)
        var cursor = text.length
        while (cursor > 0) {
            val ch = text[cursor - 1]
            when {
                ch.code in 0x4E00..0x9FFF -> {
                    // Find start of this CJK run
                    var runStart = cursor - 1
                    while (runStart > 0 && text[runStart - 1].code in 0x4E00..0x9FFF) {
                        runStart--
                    }
                    // RMM inside [runStart, cursor)
                    var pos = cursor
                    while (pos > runStart) {
                        val maxLen = min(MAX_WORD_LEN, pos - runStart)
                        var matchedLen = 1
                        for (len in maxLen downTo 2) {
                            val candidate = text.substring(pos - len, pos)
                            if (candidate in CORE_LEXICON ||
                                (dynamicKnownWords != null && dynamicKnownWords(candidate))
                            ) {
                                matchedLen = len
                                break
                            }
                        }
                        resultReversed.add(text.substring(pos - matchedLen, pos))
                        pos -= matchedLen
                    }
                    cursor = runStart
                }
                ch in 'a'..'z' || ch in 'A'..'Z' -> {
                    var runStart = cursor - 1
                    while (runStart > 0 && (text[runStart - 1] in 'a'..'z' || text[runStart - 1] in 'A'..'Z')) {
                        runStart--
                    }
                    val word = text.substring(runStart, cursor)
                    if (word.length in 2..16) {
                        resultReversed.add(word)
                    }
                    cursor = runStart
                }
                else -> {
                    cursor--
                }
            }
        }
        resultReversed.reverse()
        if (resultReversed.size <= 1) return resultReversed

        // Coalesce consecutive unknown single-character CJK runs (2..4 chars) that contain no
        // standalone grammatical/verb single chars into a discovered OOV compound word
        // (e.g. ["螺", "蛳", "粉"] -> "螺蛳粉", ["量", "子"] -> "量子").
        val merged = ArrayList<String>(resultReversed.size)
        var i = 0
        while (i < resultReversed.size) {
            val tok = resultReversed[i]
            if (isMergeableOovSingleChar(tok, dynamicKnownWords)) {
                val sb = StringBuilder(tok)
                var j = i + 1
                while (j < resultReversed.size && (j - i) < MAX_WORD_LEN &&
                    isMergeableOovSingleChar(resultReversed[j], dynamicKnownWords)
                ) {
                    sb.append(resultReversed[j])
                    j++
                }
                merged.add(sb.toString())
                i = j
            } else {
                merged.add(tok)
                i++
            }
        }
        return merged
    }

    private fun isMergeableOovSingleChar(
        tok: String,
        dynamicKnownWords: ((String) -> Boolean)?
    ): Boolean {
        if (tok.length != 1) return false
        val c = tok[0]
        if (c.code !in 0x4E00..0x9FFF) return false
        if (STANDALONE_SINGLE_CHARS.indexOf(c) >= 0) return false
        if (dynamicKnownWords != null && dynamicKnownWords(tok)) return false
        return true
    }

    private const val TWO_CHAR_ACTION_PREFIXES = "去来想要爱在再不没别多少先还就也常"
    private const val TWO_CHAR_CORE_VERBS = "吃喝看玩买做打写发找聊睡点尝试学用"
    private const val TWO_CHAR_TRAILING_PARTICLES = "了着过个点些吧吗呢啊呀嘛啦哦噢喔呗"

    /**
     * Segments a committed word or clause for live context & continual training.
     *  - Preserves atomic 1-char & 2-char lexical nouns ("老王", "编译") while splitting 2-char
     *    verb+action or verb+particle phrases ("去吃" -> ["去", "吃"], "吃吧" -> ["吃", "吧"],
     *    "吃点" -> ["吃", "点"]) so the governing action verb is exposed.
     *  - Segments all 3+ char commits ("我们去吃", "我们去吃吧", "吃螺蛳粉", "去吃海底捞") while
     *    coalescing unknown proper nouns/dishes ("螺蛳粉", "小龙虾", "肯德基") intact.
     */
    fun segmentCommittedClause(
        text: String,
        dynamicKnownWords: ((String) -> Boolean)? = null
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val cp = trimmed.codePointCount(0, trimmed.length)
        if (cp <= 1) return listOf(trimmed)
        if (cp == 2 && trimmed.length == 2) {
            if (trimmed in CORE_LEXICON || (dynamicKnownWords != null && dynamicKnownWords(trimmed))) {
                return listOf(trimmed)
            }
            val c0 = trimmed[0]
            val c1 = trimmed[1]
            if ((TWO_CHAR_ACTION_PREFIXES.indexOf(c0) >= 0 && TWO_CHAR_CORE_VERBS.indexOf(c1) >= 0) ||
                (TWO_CHAR_CORE_VERBS.indexOf(c0) >= 0 && TWO_CHAR_TRAILING_PARTICLES.indexOf(c1) >= 0)
            ) {
                return listOf(c0.toString(), c1.toString())
            }
            return listOf(trimmed)
        }
        val segs = segment(trimmed, dynamicKnownWords)
        return segs.ifEmpty { listOf(trimmed) }
    }

    /**
     * Extracts up to [maxTokens] trailing semantic context words right before the cursor.
     * Stops cleanly at sentence-ending punctuation so stale previous sentences do not bleed across.
     */
    fun extractTrailingContextWindow(
        precedingText: CharSequence?,
        maxTokens: Int = 4,
        dynamicKnownWords: ((String) -> Boolean)? = null
    ): List<String> {
        if (precedingText.isNullOrEmpty() || maxTokens <= 0) return emptyList()
        var end = precedingText.length
        while (end > 0 && precedingText[end - 1].isWhitespace()) end--
        if (end == 0) return emptyList()
        if (precedingText[end - 1] in "。！？!?；;\n") return emptyList()

        var start = end
        val scanLimit = maxOf(0, end - 24)
        while (start > scanLimit) {
            val c = precedingText[start - 1]
            if (c in "，,。！？!?；;：:\n\r\t()（）【】[]\"'“”") break
            start--
        }
        if (start >= end) return emptyList()
        val clause = precedingText.subSequence(start, end).toString()
        val tokens = segment(clause, dynamicKnownWords)
        return if (tokens.size <= maxTokens) {
            tokens
        } else {
            tokens.subList(tokens.size - maxTokens, tokens.size)
        }
    }

    /**
     * Extracts up to 2 trailing context words (prev2, prev1) right before the cursor.
     */
    fun extractTrailingContext(
        precedingText: CharSequence?,
        dynamicKnownWords: ((String) -> Boolean)? = null
    ): Pair<String?, String?> {
        val win = extractTrailingContextWindow(precedingText, maxTokens = 2, dynamicKnownWords)
        return when {
            win.isEmpty() -> null to null
            win.size == 1 -> null to win[0]
            else -> win[0] to win[1]
        }
    }
}

/**
 * Pinyin preedit normalizer, syllable span estimator, and personal fuzzy-phonetic / adjacent-key
 * variant generator.
 */
object PhoneticTypoMatcher {

    data class FuzzyRule(
        val longForm: String,
        val shortForm: String,
        val isInitial: Boolean
    ) {
        val tag: String get() = "$shortForm↔$longForm"
    }

    val FUZZY_RULES: List<FuzzyRule> = listOf(
        FuzzyRule("zh", "z", isInitial = true),
        FuzzyRule("ch", "c", isInitial = true),
        FuzzyRule("sh", "s", isInitial = true),
        FuzzyRule("l", "n", isInitial = true),
        FuzzyRule("l", "r", isInitial = true),
        FuzzyRule("h", "f", isInitial = true),
        FuzzyRule("iang", "ian", isInitial = false),
        FuzzyRule("uang", "uan", isInitial = false),
        FuzzyRule("ing", "in", isInitial = false),
        FuzzyRule("eng", "en", isInitial = false),
        FuzzyRule("ang", "an", isInitial = false)
    )

    private val QWERTY_NEIGHBORS: Map<Char, String> = mapOf(
        'q' to "wa", 'w' to "qeas", 'e' to "wrds", 'r' to "etfd", 't' to "rygf",
        'y' to "tuhg", 'u' to "yijh", 'i' to "uokj", 'o' to "iplk", 'p' to "ol",
        'a' to "qwsz", 's' to "awedxz", 'd' to "serfcx", 'f' to "drtgvc", 'g' to "ftyhbv",
        'h' to "gyujnb", 'j' to "huikmn", 'k' to "jiolm", 'l' to "kop",
        'z' to "asx", 'x' to "zsdc", 'c' to "xdfv", 'v' to "cfgb", 'b' to "vghn",
        'n' to "bhjm", 'm' to "njk"
    )

    data class PreeditAnalysis(
        val normalizedAlpha: String,
        val estimatedSyllables: Int,
        val hasCommittedCjkPrefix: Boolean,
        val committedCjkPrefix: String = "",
        val syllables: List<String> = emptyList(),
        val jianpinInitials: String = "",
        val retroflexJianpinInitials: String = "",
        val hasFullVowelSyllable: Boolean = false,
        val minCompleteSyllables: Int = 0
    )

    private val VALID_MANDARIN_SYLLABLES: Set<String> by lazy {
        val set = HashSet<String>(512)
        // Zero-initial syllables
        val zeroInitials = arrayOf(
            "a", "o", "e", "er", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng",
            "yi", "ya", "ye", "yao", "you", "yan", "yin", "yang", "ying", "yong",
            "yu", "yue", "yuan", "yun", "yv", "yve", "yvan", "yvn", "yo",
            "wu", "wa", "wo", "wai", "wei", "wan", "wen", "wang", "weng"
        )
        set.addAll(zeroInitials)

        val generalFinals = arrayOf(
            "a", "o", "e", "i", "u", "v",
            "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
            "ia", "ie", "iao", "iu", "iou", "ian", "in", "iang", "ing", "iong",
            "ua", "uo", "uai", "ui", "uei", "uan", "un", "uen", "uang", "ueng",
            "ue", "ve", "van", "vn"
        )
        val initials = arrayOf(
            "b", "p", "m", "f",
            "d", "t", "n", "l",
            "g", "k", "h",
            "j", "q", "x",
            "zh", "ch", "sh", "r",
            "z", "c", "s"
        )
        for (init in initials) {
            for (fin in generalFinals) {
                val valid = when (init) {
                    "b", "p" -> fin in setOf(
                        "a", "o", "i", "u", "ai", "ei", "ao", "an", "en", "ang", "eng",
                        "ie", "iao", "ian", "in", "ing"
                    )
                    "m" -> fin in setOf(
                        "a", "o", "e", "i", "u", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng",
                        "ie", "iao", "iu", "iou", "ian", "in", "ing"
                    )
                    "f" -> fin in setOf("a", "o", "u", "ei", "ou", "an", "en", "ang", "eng", "iao")
                    "d", "t" -> fin in setOf(
                        "a", "e", "i", "u", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
                        "ia", "ie", "iao", "iu", "iou", "ian", "ing", "uo", "ui", "uei", "uan", "un", "uen"
                    )
                    "n", "l" -> fin in setOf(
                        "a", "o", "e", "i", "u", "v", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
                        "ia", "ie", "iao", "iu", "iou", "ian", "in", "iang", "ing",
                        "uo", "uan", "un", "uen", "ue", "ve"
                    )
                    "g", "k", "h" -> fin in setOf(
                        "a", "e", "u", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
                        "ua", "uo", "uai", "ui", "uei", "uan", "un", "uen", "uang"
                    )
                    "j", "q", "x" -> fin in setOf(
                        "i", "u", "v", "ia", "ie", "iao", "iu", "iou", "ian", "in", "iang", "ing", "iong",
                        "uan", "un", "uen", "ue", "ve", "van", "vn"
                    )
                    "zh", "ch", "sh" -> fin in setOf(
                        "a", "e", "i", "u", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
                        "ua", "uo", "uai", "ui", "uei", "uan", "un", "uen", "uang"
                    )
                    "r" -> fin in setOf(
                        "e", "i", "u", "ao", "ou", "an", "en", "ang", "eng", "ong",
                        "ua", "uo", "ui", "uei", "uan", "un", "uen"
                    )
                    "z", "c", "s" -> fin in setOf(
                        "a", "e", "i", "u", "ai", "ei", "ao", "ou", "an", "en", "ang", "eng", "ong",
                        "uo", "ui", "uei", "uan", "un", "uen"
                    )
                    else -> false
                }
                if (valid) set.add(init + fin)
            }
        }
        set.add("pou")
        set.add("biang")
        set.add("duang")
        set
    }

    fun isValidMandarinSyllable(token: String): Boolean =
        token.isNotEmpty() && token in VALID_MANDARIN_SYLLABLES

    /**
     * Exact dynamic-programming Mandarin Pinyin & Jianpin syllable splitter (< 3 µs, zero regex).
     * Handles full pinyin ("chongqingxiaomian" -> ["chong","qing","xiao","mian"]),
     * pure Jianpin ("cqxm" -> ["c","q","x","m"], "chsh" -> ["ch","sh"]),
     * mixed Half-Jianpin ("chongqxm" -> ["chong","q","x","m"]),
     * and tricky boundaries ("jini" -> ["ji","ni"], "xian" -> ["xian"]).
     */
    fun splitUnsegmentedPinyinSyllables(alphaRaw: String): List<String> {
        val alpha = alphaRaw.trim().lowercase()
        if (alpha.isEmpty()) return emptyList()
        if (alpha.length <= 6 && alpha in VALID_MANDARIN_SYLLABLES) return listOf(alpha)

        val n = min(alpha.length, 40)
        // Minimize total cost: valid vowel-bearing Mandarin syllable = 10,
        // retroflex digraph initial ("zh","ch","sh") = 14, single consonant/fallback char = 15.
        val bestCost = IntArray(n + 1) { Int.MAX_VALUE / 2 }
        val nextEnd = IntArray(n + 1) { it + 1 }
        bestCost[n] = 0

        for (i in n - 1 downTo 0) {
            val maxLen = min(6, n - i)
            for (len in maxLen downTo 2) {
                val sub = alpha.substring(i, i + len)
                if (sub in VALID_MANDARIN_SYLLABLES) {
                    // Slight preference for longer syllables when syllable count ties (cost 10)
                    val candCost = 10 + bestCost[i + len]
                    if (candCost < bestCost[i]) {
                        bestCost[i] = candCost
                        nextEnd[i] = i + len
                    }
                }
            }
            val c = alpha[i]
            if (c in "aeiouüv" && c.toString() in VALID_MANDARIN_SYLLABLES) {
                val candCost = 10 + bestCost[i + 1]
                if (candCost < bestCost[i]) {
                    bestCost[i] = candCost
                    nextEnd[i] = i + 1
                }
            }
            if (i + 2 <= n && c in "zcs" && alpha[i + 1] == 'h') {
                val candCost = 14 + bestCost[i + 2]
                if (candCost < bestCost[i]) {
                    bestCost[i] = candCost
                    nextEnd[i] = i + 2
                }
            }
            val singleCost = 15 + bestCost[i + 1]
            if (singleCost < bestCost[i]) {
                bestCost[i] = singleCost
                nextEnd[i] = i + 1
            }
        }

        val out = ArrayList<String>(8)
        var pos = 0
        while (pos < n) {
            val end = nextEnd[pos].coerceIn(pos + 1, n)
            out.add(alpha.substring(pos, end))
            pos = end
        }
        return out
    }

    /**
     * Derives the canonical 1-letter Jianpin skeleton (e.g. "chongqingxiaomian" -> "cqxm",
     * "chqxm" -> "cqxm", "cqxm" -> "cqxm", "yi" -> "") when 2+ syllables exist.
     */
    fun extractCanonicalInitialSkeleton(alphaOrPreedit: String): String {
        if (alphaOrPreedit.length < 2) return ""
        val analysis = analyzePreedit(alphaOrPreedit)
        return analysis.jianpinInitials
    }

    /**
     * Parses Rime's formatted preedit (e.g. "jie kou", "jin'tian", "测试 jie kou", "jt", "chong qing xiao mian").
     */
    fun analyzePreedit(rawPreedit: String): PreeditAnalysis {
        val trimmed = rawPreedit.trim()
        if (trimmed.isEmpty()) return PreeditAnalysis("", 0, false)

        var hasCjk = false
        var cjkCount = 0
        val cjkPrefixBuilder = StringBuilder()
        val alphaBuilder = StringBuilder(trimmed.length)
        val rawSegments = ArrayList<String>(6)
        val segBuilder = StringBuilder(8)
        var seenAlpha = false

        for (ch in trimmed) {
            when {
                ch.code in 0x4E00..0x9FFF -> {
                    hasCjk = true
                    cjkCount++
                    if (!seenAlpha) {
                        cjkPrefixBuilder.append(ch)
                    }
                    if (segBuilder.isNotEmpty()) {
                        rawSegments.add(segBuilder.toString())
                        segBuilder.clear()
                    }
                }
                ch in 'a'..'z' || ch in 'A'..'Z' -> {
                    seenAlpha = true
                    val lc = ch.lowercaseChar()
                    alphaBuilder.append(lc)
                    segBuilder.append(lc)
                }
                ch == ' ' || ch == '\'' || ch == '‸' -> {
                    if (segBuilder.isNotEmpty()) {
                        rawSegments.add(segBuilder.toString())
                        segBuilder.clear()
                    }
                }
            }
        }
        if (segBuilder.isNotEmpty()) {
            rawSegments.add(segBuilder.toString())
        }

        val alpha = alphaBuilder.toString()
        val parsedSyllables = ArrayList<String>(rawSegments.size + 2)
        for (seg in rawSegments) {
            if (seg in VALID_MANDARIN_SYLLABLES ||
                seg.length == 1 ||
                (seg.length == 2 && seg[0] in "zcs" && seg[1] == 'h')
            ) {
                parsedSyllables.add(seg)
            } else {
                parsedSyllables.addAll(splitUnsegmentedPinyinSyllables(seg))
            }
        }

        var hasFullVowel = false
        var hasRetroflex = false
        val init1 = StringBuilder(parsedSyllables.size)
        val initRetro = StringBuilder(parsedSyllables.size * 2)
        for (syl in parsedSyllables) {
            if (syl.isEmpty()) continue
            if (!hasFullVowel && syl.any { it in "aeiouüv" }) {
                hasFullVowel = true
            }
            init1.append(syl[0])
            if (syl.length >= 2 && syl[0] in "zcs" && syl[1] == 'h') {
                hasRetroflex = true
                initRetro.append(syl[0]).append('h')
            } else {
                initRetro.append(syl[0])
            }
        }

        val jianpin1 = if (parsedSyllables.size >= 2) init1.toString() else ""
        val jianpinRetro = if (parsedSyllables.size >= 2 && hasRetroflex) initRetro.toString() else ""
        val estSyllables = cjkCount + parsedSyllables.size
        val minComplete = if (alpha.isEmpty()) {
            cjkCount
        } else {
            cjkCount + splitUnsegmentedPinyinSyllables(alpha).size
        }

        return PreeditAnalysis(
            normalizedAlpha = alpha,
            estimatedSyllables = estSyllables,
            hasCommittedCjkPrefix = hasCjk,
            committedCjkPrefix = cjkPrefixBuilder.toString(),
            syllables = parsedSyllables,
            jianpinInitials = jianpin1,
            retroflexJianpinInitials = jianpinRetro,
            hasFullVowelSyllable = hasFullVowel,
            minCompleteSyllables = minComplete
        )
    }

    /**
     * Greedy Mandarin pinyin syllable counter for unsegmented lowercase strings (e.g. "jiekou" -> 2, "jt" -> 2).
     */
    fun estimateUnsegmentedPinyinSyllables(alpha: String): Int {
        if (alpha.isEmpty()) return 0
        if (alpha.none { it in "aeiouüv" }) {
            // Pure consonant shorthand / Jianpin like "jt", "bhys", "wsm"
            var count = 0
            var i = 0
            while (i < alpha.length) {
                if (i + 1 < alpha.length && alpha[i] in "zcs" && alpha[i + 1] == 'h') {
                    i += 2
                } else {
                    i += 1
                }
                count++
            }
            return count
        }
        // Count vowel nuclei groups + consonant-only initials
        var syllables = 0
        var i = 0
        val n = alpha.length
        while (i < n) {
            val c = alpha[i]
            if (c in "aeiouüv") {
                syllables++
                // Consume diphthong/triphthong vowel cluster (e.g. "iao", "uai", "iu", "ou", "ie")
                var vowels = 1
                while (i + 1 < n && alpha[i + 1] in "aeiouüv" && vowels < 3) {
                    // Check split like "a'o" vs valid Mandarin compounds
                    i++
                    vowels++
                }
                // Optional nasal coda n / ng (unless followed by a vowel, in which case 'n'/'g' starts next syllable!)
                if (i + 1 < n && alpha[i + 1] == 'n') {
                    if (i + 2 < n && alpha[i + 2] == 'g') {
                        if (i + 3 >= n || alpha[i + 3] !in "aeiouüv") {
                            i += 2
                        }
                    } else if (i + 2 >= n || alpha[i + 2] !in "aeiouüv") {
                        i += 1
                    }
                } else if (i + 1 < n && alpha[i + 1] == 'r' && c == 'e' && (i + 2 >= n || alpha[i + 2] !in "aeiouüv")) {
                    i += 1
                }
            }
            i++
        }
        return maxOf(1, syllables)
    }

    /**
     * Classifies a user's self-correction from [abortedAlpha] to [committedAlpha].
     * Returns a canonical tag (e.g. "in↔ing", "z↔zh", "键位 i↔o") or null if unrelated.
     */
    fun classifyCorrection(abortedAlpha: String, committedAlpha: String): String? {
        if (abortedAlpha.length < 2 || committedAlpha.length < 2 || abortedAlpha == committedAlpha) {
            return null
        }
        if (abs(abortedAlpha.length - committedAlpha.length) > 2) return null

        // Ignore pure prefix typing growth unless it is specifically a nasal 'g' drop/addition ("jin" <-> "jing")
        if (abortedAlpha.startsWith(committedAlpha) || committedAlpha.startsWith(abortedAlpha)) {
            val longer = if (abortedAlpha.length > committedAlpha.length) abortedAlpha else committedAlpha
            val shorter = if (abortedAlpha.length > committedAlpha.length) committedAlpha else abortedAlpha
            if (!(longer.length == shorter.length + 1 && longer.endsWith('g') && shorter.endsWith('n'))) {
                return null
            }
        }

        // 1. Check Mandarin fuzzy phonetic pairs with strict initial/final phonological boundaries
        for (rule in FUZZY_RULES) {
            if (isPhonologicalRuleMatch(abortedAlpha, committedAlpha, rule)) {
                return rule.tag
            }
        }

        // 2. Check single-character QWERTY adjacent slip or transposition
        if (abortedAlpha.length == committedAlpha.length) {
            var diff1 = -1
            var diff2 = -1
            var diffs = 0
            for (i in abortedAlpha.indices) {
                if (abortedAlpha[i] != committedAlpha[i]) {
                    diffs++
                    if (diffs == 1) diff1 = i
                    else if (diffs == 2) diff2 = i
                    else return null
                }
            }
            if (diffs == 1) {
                val a = abortedAlpha[diff1]
                val b = committedAlpha[diff1]
                if (QWERTY_NEIGHBORS[a]?.contains(b) == true || QWERTY_NEIGHBORS[b]?.contains(a) == true) {
                    val c1 = minOf(a, b)
                    val c2 = maxOf(a, b)
                    return "键位 $c1↔$c2"
                }
            } else if (diffs == 2 && diff2 == diff1 + 1 &&
                abortedAlpha[diff1] == committedAlpha[diff2] &&
                abortedAlpha[diff2] == committedAlpha[diff1]
            ) {
                return "顺序颠倒纠偏"
            }
        }
        return null
    }

    /**
     * Generates up to 6 personalized fuzzy-pinyin variants for [alpha] using ONLY the fuzzy rules
     * that this specific user has actually exhibited in [activeUserTags], respecting Mandarin
     * syllable initial vs final boundaries.
     */
    fun expandPersonalFuzzyVariants(alpha: String, activeUserTags: Set<String>): List<String> {
        if (alpha.length < 2 || activeUserTags.isEmpty()) return emptyList()
        val variants = ArrayList<String>(6)
        for (rule in FUZZY_RULES) {
            if (rule.tag !in activeUserTags) continue
            collectPhonologicalReplacements(alpha, rule.longForm, rule.shortForm, rule, variants, 6)
            if (variants.size >= 6) break
            collectPhonologicalReplacements(alpha, rule.shortForm, rule.longForm, rule, variants, 6)
            if (variants.size >= 6) break
        }
        return variants
    }

    private fun isValidPhonologicalSite(src: String, idx: Int, matchLen: Int, rule: FuzzyRule): Boolean {
        val afterIdx = idx + matchLen
        val charAfter = if (afterIdx < src.length) src[afterIdx] else '\u0000'
        val charBefore = if (idx > 0) src[idx - 1] else '\u0000'
        return if (rule.isInitial) {
            // An initial must be followed by a vowel (or be Jianpin), and not be the 'h' of zh/ch/sh or 'g' of ng
            val followedByVowel = charAfter in "aeiouüv"
            val notInsideDigraph = !(charBefore in "zcs" && src[idx] == 'h') &&
                !(charBefore in "aeiouüv" && src[idx] == 'n' && !followedByVowel)
            followedByVowel && notInsideDigraph
        } else {
            // A nasal final (-in/-ing/-en/-eng/-an/-ang) must NOT be immediately followed by a vowel
            // (e.g. "jini" = ji + ni, NOT jin + i) and must not be 'ng' when matching shortForm '-n'
            charAfter !in "aeiouüv" && charAfter != 'g'
        }
    }

    private fun isPhonologicalRuleMatch(a: String, b: String, rule: FuzzyRule): Boolean {
        val temp = ArrayList<String>(4)
        collectPhonologicalReplacements(a, rule.longForm, rule.shortForm, rule, temp, 8)
        if (b in temp) return true
        temp.clear()
        collectPhonologicalReplacements(a, rule.shortForm, rule.longForm, rule, temp, 8)
        return b in temp
    }

    private fun collectPhonologicalReplacements(
        src: String,
        from: String,
        to: String,
        rule: FuzzyRule,
        out: MutableList<String>,
        maxSize: Int
    ) {
        var idx = src.indexOf(from)
        while (idx >= 0 && out.size < maxSize) {
            val alreadyLong = to.length > from.length &&
                to.startsWith(from) &&
                idx + to.length <= src.length &&
                src.regionMatches(idx, to, 0, to.length)
            if (!alreadyLong && isValidPhonologicalSite(src, idx, from.length, rule)) {
                val v = src.substring(0, idx) + to + src.substring(idx + from.length)
                if (v != src && v !in out) out.add(v)
            }
            idx = src.indexOf(from, idx + 1)
        }
    }
}
