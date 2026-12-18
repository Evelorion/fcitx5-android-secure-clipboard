/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.ai

import android.content.ClipData
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.ai.AiAssistantClient
import org.fcitx.fcitx5.android.data.ai.AiTransformAction
import org.fcitx.fcitx5.android.data.ai.AiTransformResult
import org.fcitx.fcitx5.android.data.ai.CustomLlmConfig
import org.fcitx.fcitx5.android.data.ai.SmartLearningEngine
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.clipboardManager
import org.fcitx.fcitx5.android.utils.toast
import org.fcitx.fcitx5.android.utils.withBatchEdit
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.verticalLayout
import splitties.views.dsl.core.wrapContent

/**
 * On-demand keyboard AI Assistant panel (zero background RAM/CPU when closed).
 *
 * Provides instant offline typography/privacy tools (< 1 ms) and optional user-configured
 * BYOK OpenAI-compatible polish, translation, and smart-reply actions.
 */
class AiAssistantWindow : InputWindow.ExtendedInputWindow<AiAssistantWindow>() {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    override val title: String by lazy {
        context.getString(R.string.ai_assistant_title)
    }

    private var activeJob: Job? = null
    private var sourceText: String = ""
    private var outputText: String = ""
    private var hasSelectionSource: Boolean = false
    private var isFromClipboardSource: Boolean = false
    private var beforeCursorCapturedLen: Int = 0
    private var afterCursorCapturedLen: Int = 0
    private var selectedAction: AiTransformAction? = null

    private val actionChips = mutableMapOf<AiTransformAction, TextView>()
    private lateinit var badgeView: TextView
    private lateinit var previewTextView: TextView
    private lateinit var configButton: TextView
    private lateinit var clipboardSourceButton: TextView
    private lateinit var copyButton: TextView
    private lateinit var applyButton: TextView

    override fun onCreateBarExtension(): View = context.horizontalLayout {
        gravity = Gravity.CENTER_VERTICAL
        val settingsBtn = ToolButton(context, R.drawable.ic_baseline_settings_24, theme).apply {
            contentDescription = context.getString(R.string.ai_smart_center)
            setOnClickListener {
                AppUtil.launchMainToAiSettings(context)
            }
        }
        add(settingsBtn, lParams(dp(40), dp(40)))
    }

    private fun pillDrawable(fillColor: Int, radiusDp: Float = 16f, strokeColor: Int = 0): RippleDrawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(radiusDp.toInt()).toFloat()
            setColor(fillColor)
            if (strokeColor != 0) {
                setStroke(maxOf(1, context.dp(1)), strokeColor)
            }
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(radiusDp.toInt()).toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(theme.keyPressHighlightColor),
            content,
            mask
        )
    }

    override fun onCreateView(): View = context.verticalLayout {
        setPadding(dp(12), dp(6), dp(12), dp(10))

        // 1. Action Chips Horizontal Scroll
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val actions = listOf(
            AiTransformAction.PANGU_FORMAT to R.string.ai_action_pangu,
            AiTransformAction.MASK_PRIVACY_PII to R.string.ai_action_mask_pii,
            AiTransformAction.POLITE_POLISH to R.string.ai_action_polite,
            AiTransformAction.FORMAL_BUSINESS to R.string.ai_action_formal,
            AiTransformAction.CONCISE to R.string.ai_action_concise,
            AiTransformAction.TRANSLATE_ZH_EN to R.string.ai_action_translate,
            AiTransformAction.SMART_REPLY to R.string.ai_action_smart_reply
        )
        actions.forEachIndexed { idx, (action, labelRes) ->
            val chip = TextView(context).apply {
                val prefix = if (action.isOffline) "✦ " else "✨ "
                text = prefix + context.getString(labelRes)
                textSize = 13f
                isSingleLine = true
                gravity = Gravity.CENTER
                setPadding(dp(13), dp(7), dp(13), dp(7))
                setOnClickListener {
                    InputFeedbacks.hapticFeedback(this)
                    triggerAction(action)
                }
            }
            actionChips[action] = chip
            chipRow.addView(
                chip,
                LinearLayout.LayoutParams(wrapContent, wrapContent).apply {
                    if (idx > 0) marginStart = dp(7)
                }
            )
        }
        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        }
        add(chipScroll, lParams(matchParent, wrapContent))

        // 2. Preview Card
        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor(theme.keyBackgroundColor)
            setStroke(
                maxOf(1, dp(1)),
                ColorUtils.setAlphaComponent(theme.dividerColor, 90)
            )
        }
        val cardContainer = verticalLayout {
            background = cardBg
            setPadding(dp(14), dp(10), dp(14), dp(10))

            badgeView = TextView(context).apply {
                textSize = 11f
                setTextColor(theme.candidateCommentColor)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            add(badgeView, lParams(matchParent, wrapContent))

            val textScroll = ScrollView(context).apply {
                isVerticalScrollBarEnabled = true
                previewTextView = TextView(context).apply {
                    textSize = 14.5f
                    setLineSpacing(0f, 1.22f)
                    setTextColor(theme.keyTextColor)
                    setPadding(0, dp(4), 0, dp(4))
                }
                addView(previewTextView)
            }
            add(textScroll, LinearLayout.LayoutParams(matchParent, 0, 1f))

            configButton = TextView(context).apply {
                text = context.getString(R.string.ai_configure_endpoint)
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(theme.genericActiveForegroundColor)
                background = pillDrawable(theme.genericActiveBackgroundColor, 14f)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                visibility = View.GONE
                setOnClickListener {
                    AppUtil.launchMainToAiSettings(context)
                }
            }
            add(
                configButton,
                LinearLayout.LayoutParams(wrapContent, wrapContent).apply {
                    topMargin = dp(6)
                    gravity = Gravity.END
                }
            )
        }
        add(
            cardContainer,
            LinearLayout.LayoutParams(matchParent, 0, 1f).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
        )

        // 3. Bottom Action Row (Read Clipboard, Copy & Replace/Insert)
        val bottomRow = horizontalLayout {
            gravity = Gravity.CENTER_VERTICAL

            clipboardSourceButton = TextView(context).apply {
                text = context.getString(R.string.ai_read_clipboard)
                textSize = 12.5f
                gravity = Gravity.CENTER
                setTextColor(theme.altKeyTextColor)
                background = pillDrawable(theme.altKeyBackgroundColor, 18f)
                setPadding(dp(14), dp(9), dp(14), dp(9))
                setOnClickListener {
                    loadFromClipboardSafely()
                }
            }
            add(clipboardSourceButton, lParams(wrapContent, wrapContent))

            add(View(context), LinearLayout.LayoutParams(0, dp(1), 1f))

            copyButton = TextView(context).apply {
                text = context.getString(R.string.ai_assistant_copy)
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(theme.altKeyTextColor)
                background = pillDrawable(theme.altKeyBackgroundColor, 18f)
                setPadding(dp(18), dp(9), dp(18), dp(9))
                setOnClickListener {
                    if (outputText.isNotBlank()) {
                        InputFeedbacks.hapticFeedback(this)
                        context.clipboardManager.setPrimaryClip(
                            ClipData.newPlainText("ai_result", outputText)
                        )
                        context.toast(R.string.ai_assistant_copied)
                    }
                }
            }
            add(copyButton, lParams(wrapContent, wrapContent))

            applyButton = TextView(context).apply {
                text = context.getString(R.string.ai_assistant_apply)
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(theme.genericActiveForegroundColor)
                background = pillDrawable(theme.genericActiveBackgroundColor, 18f)
                setPadding(dp(22), dp(9), dp(22), dp(9))
                setOnClickListener {
                    applyResultToEditor()
                }
            }
            add(
                applyButton,
                LinearLayout.LayoutParams(wrapContent, wrapContent).apply {
                    marginStart = dp(10)
                }
            )
        }
        add(bottomRow, lParams(matchParent, wrapContent))

        refreshChipStyles()
    }

    private fun refreshChipStyles() {
        val subtleBorder = ColorUtils.setAlphaComponent(theme.keyTextColor, 28)
        actionChips.forEach { (action, tv) ->
            val isSelected = action == selectedAction
            if (isSelected) {
                tv.setTextColor(theme.genericActiveForegroundColor)
                tv.typeface = Typeface.DEFAULT_BOLD
                tv.background = pillDrawable(theme.genericActiveBackgroundColor, 16f)
            } else {
                tv.setTextColor(theme.keyTextColor)
                tv.typeface = Typeface.DEFAULT
                tv.background = pillDrawable(theme.altKeyBackgroundColor, 16f, subtleBorder)
            }
        }
    }

    private fun updateActionButtonsEnabled(enabled: Boolean) {
        val alpha = if (enabled) 1f else 0.42f
        copyButton.isEnabled = enabled
        copyButton.alpha = alpha
        applyButton.isEnabled = enabled
        applyButton.alpha = alpha
    }

    private fun captureEditorText() {
        sourceText = ""
        outputText = ""
        hasSelectionSource = false
        isFromClipboardSource = false
        beforeCursorCapturedLen = 0
        afterCursorCapturedLen = 0
        selectedAction = null
        configButton.visibility = View.GONE

        if (SmartLearningEngine.isCurrentSessionSensitive) {
            badgeView.text = context.getString(R.string.ai_assistant_offline_badge)
            previewTextView.text = context.getString(R.string.save_selected_text_password)
            clipboardSourceButton.isEnabled = false
            clipboardSourceButton.alpha = 0.42f
            updateActionButtonsEnabled(false)
            refreshChipStyles()
            return
        }
        clipboardSourceButton.isEnabled = true
        clipboardSourceButton.alpha = 1f

        val ic = service.currentInputConnection
        val selected = runCatching { ic?.getSelectedText(0)?.toString() }.getOrNull()
        if (!selected.isNullOrEmpty()) {
            sourceText = selected
            hasSelectionSource = true
        } else {
            val before = runCatching { ic?.getTextBeforeCursor(300, 0)?.toString() }.getOrNull().orEmpty()
            val after = runCatching { ic?.getTextAfterCursor(120, 0)?.toString() }.getOrNull().orEmpty()
            if (before.isNotEmpty() || after.isNotEmpty()) {
                sourceText = before + after
                beforeCursorCapturedLen = before.length
                afterCursorCapturedLen = after.length
            }
        }

        val llmCfg = SmartLearningEngine.getModelOrNull()?.getCustomLlmConfig() ?: CustomLlmConfig()
        val byokOn = AppPrefs.getInstance().ai.aiCustomLlmEnabled.getValue() && llmCfg.isConfigured
        badgeView.text = if (byokOn) {
            "${context.getString(R.string.ai_assistant_offline_badge)} · ${llmCfg.modelName}"
        } else {
            context.getString(R.string.ai_assistant_offline_badge)
        }

        if (sourceText.isBlank()) {
            previewTextView.text = context.getString(R.string.ai_assistant_empty_input)
            updateActionButtonsEnabled(false)
        } else {
            previewTextView.text = sourceText
            updateActionButtonsEnabled(false)
        }
        refreshChipStyles()
    }

    private fun triggerAction(action: AiTransformAction) {
        if (sourceText.isBlank()) {
            context.toast(R.string.ai_assistant_empty_input)
            return
        }
        activeJob?.cancel()
        selectedAction = action
        configButton.visibility = View.GONE
        refreshChipStyles()

        val aiPrefs = AppPrefs.getInstance().ai
        val llmCfg = SmartLearningEngine.getModelOrNull()?.getCustomLlmConfig() ?: CustomLlmConfig()
        badgeView.text = if (action.isOffline) {
            context.getString(R.string.ai_assistant_offline_badge)
        } else {
            "${context.getString(R.string.ai_assistant_byok_badge)} · ${llmCfg.modelName}"
        }

        if (!action.isOffline) {
            previewTextView.text = context.getString(R.string.ai_assistant_generating)
            updateActionButtonsEnabled(false)
        }

        activeJob = service.lifecycleScope.launch {
            val res = AiAssistantClient.execute(
                action = action,
                inputText = sourceText,
                customConfig = llmCfg,
                customLlmEnabled = aiPrefs.aiCustomLlmEnabled.getValue()
            )
            when (res) {
                is AiTransformResult.Success -> {
                    outputText = res.output
                    previewTextView.text = res.output
                    updateActionButtonsEnabled(res.output.isNotBlank())
                }
                is AiTransformResult.NeedEndpointConfig -> {
                    outputText = ""
                    previewTextView.text = context.getString(R.string.ai_assistant_need_config)
                    configButton.visibility = View.VISIBLE
                    updateActionButtonsEnabled(false)
                }
                is AiTransformResult.Failure -> {
                    outputText = ""
                    previewTextView.text = res.reason
                    updateActionButtonsEnabled(false)
                }
            }
        }
    }

    private fun loadFromClipboardSafely() {
        if (SmartLearningEngine.isCurrentSessionSensitive) return
        InputFeedbacks.hapticFeedback(clipboardSourceButton)
        // Respect Secure Clipboard encryption: never auto-decrypt locked secure records without user paste auth
        val sysClip = runCatching {
            context.clipboardManager.primaryClip?.getItemAt(0)?.text?.toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val fallbackClip = ClipboardManager.lastEntry
            ?.takeIf { !it.secure }
            ?.text
            ?.takeIf { it.isNotBlank() }
        val clip = (sysClip ?: fallbackClip)?.take(1500)
        if (clip.isNullOrBlank()) {
            context.toast(R.string.ai_assistant_empty_input)
            return
        }
        activeJob?.cancel()
        sourceText = clip
        outputText = ""
        isFromClipboardSource = true
        hasSelectionSource = false
        beforeCursorCapturedLen = 0
        afterCursorCapturedLen = 0
        selectedAction = null
        configButton.visibility = View.GONE
        previewTextView.text = sourceText
        updateActionButtonsEnabled(false)
        refreshChipStyles()
    }

    private fun applyResultToEditor() {
        val result = outputText
        if (result.isBlank()) return
        val ic = service.currentInputConnection ?: return
        InputFeedbacks.hapticFeedback(applyButton)
        val liveSelected = runCatching { ic.getSelectedText(0) }.getOrNull()
        ic.withBatchEdit {
            if (liveSelected.isNullOrEmpty() && !isFromClipboardSource && !hasSelectionSource) {
                val safeBefore = if (beforeCursorCapturedLen > 0) {
                    runCatching { ic.getTextBeforeCursor(beforeCursorCapturedLen, 0)?.length }.getOrNull() ?: 0
                } else {
                    0
                }
                val safeAfter = if (afterCursorCapturedLen > 0) {
                    runCatching { ic.getTextAfterCursor(afterCursorCapturedLen, 0)?.length }.getOrNull() ?: 0
                } else {
                    0
                }
                if (safeBefore > 0 || safeAfter > 0) {
                    ic.deleteSurroundingText(safeBefore, safeAfter)
                }
            }
            ic.commitText(result, 1)
        }
        windowManager.attachWindow(KeyboardWindow)
    }

    override fun onAttached() {
        captureEditorText()
    }

    override fun onDetached() {
        activeJob?.cancel()
        activeJob = null
    }
}
