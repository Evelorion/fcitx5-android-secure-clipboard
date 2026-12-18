/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.ai

import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.ai.AiAssistantClient
import org.fcitx.fcitx5.android.data.ai.CustomLlmConfig
import org.fcitx.fcitx5.android.data.ai.SmartLearningEngine
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp

/**
 * "AI 智适应中心" settings & privacy dashboard.
 *
 * Displays non-sensitive aggregated learning metrics (counts & fuzzy categories only — never
 * exposes learned plaintext words), toggles for each AI subsystem, encrypted BYOK configuration,
 * and 1-tap cryptographic memory destruction.
 */
class AiSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().ai) {

    private lateinit var dashboardPref: Preference
    private lateinit var byokConfigPref: Preference
    private lateinit var wipeMemoryPref: Preference

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val ctx = requireContext()

        val statusCat = PreferenceCategory(ctx).apply {
            key = "ai_status_category"
            setTitle(R.string.ai_status_category_title)
            isIconSpaceReserved = false
        }
        screen.addPreference(statusCat)

        dashboardPref = Preference(ctx).apply {
            key = "ai_dashboard_overview"
            isSelectable = false
            isIconSpaceReserved = false
            setTitle(R.string.ai_smart_center)
        }
        statusCat.addPreference(dashboardPref)

        val manageCat = PreferenceCategory(ctx).apply {
            key = "ai_manage_category"
            setTitle(R.string.ai_manage_category_title)
            isIconSpaceReserved = false
        }
        screen.addPreference(manageCat)

        byokConfigPref = Preference(ctx).apply {
            key = "ai_byok_config_dialog"
            isIconSpaceReserved = false
            setTitle(R.string.ai_byok_dialog_title)
            setOnPreferenceClickListener {
                showByokConfigDialog()
                true
            }
        }
        manageCat.addPreference(byokConfigPref)

        wipeMemoryPref = Preference(ctx).apply {
            key = "ai_wipe_all_memory"
            isIconSpaceReserved = false
            setTitle(R.string.ai_wipe_memory)
            setSummary(R.string.ai_wipe_memory_summary)
            setOnPreferenceClickListener {
                confirmWipeMemory()
                true
            }
        }
        manageCat.addPreference(wipeMemoryPref)

        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        if (::dashboardPref.isInitialized) {
            refreshDashboard()
        }
    }

    private fun refreshDashboard() {
        val ctx = context ?: return
        val model = SmartLearningEngine.getModelOrNull()
        val stats = model?.getDashboardStats()
        if (stats == null) {
            dashboardPref.summary = ctx.getString(R.string.ai_dashboard_initializing)
            byokConfigPref.summary = ctx.getString(R.string.ai_byok_not_configured_short)
            return
        }

        val typoLine = if (stats.topTypoInsights.isEmpty()) {
            ctx.getString(R.string.ai_dashboard_typo_empty)
        } else {
            val formatted = stats.topTypoInsights.joinToString("、") { (tag, cnt) -> "$tag (×$cnt)" }
            ctx.getString(R.string.ai_dashboard_typo_list, formatted)
        }

        val lossText = if (stats.totalBackpropSteps == 0) {
            ctx.getString(R.string.ai_dashboard_loss_ready)
        } else {
            "EMA Loss ${"%.3f".format(stats.emaContrastiveLoss)}"
        }

        dashboardPref.summary = ctx.getString(
            R.string.ai_dashboard_summary_template,
            stats.activeVocabVectors,
            stats.personalTrainedWords,
            stats.totalBackpropSteps,
            lossText,
            stats.adaptedAppCount,
            typoLine
        )

        val cfg = model.getCustomLlmConfig()
        byokConfigPref.summary = if (cfg.isConfigured) {
            ctx.getString(R.string.ai_byok_configured_summary, cfg.modelName, cfg.endpointUrl)
        } else {
            ctx.getString(R.string.ai_byok_not_configured_summary)
        }
    }

    private fun showByokConfigDialog() {
        val ctx = context ?: return
        val model = SmartLearningEngine.getModelOrNull() ?: return
        val current = model.getCustomLlmConfig()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val hPad = ctx.dp(22)
            val vPad = ctx.dp(10)
            setPadding(hPad, vPad, hPad, 0)
        }

        val endpointInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.ai_byok_endpoint_hint)
            setText(current.endpointUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val apiKeyInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.ai_byok_apikey_hint)
            setText(current.apiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        val modelInput = EditText(ctx).apply {
            hint = ctx.getString(R.string.ai_byok_model_hint)
            setText(current.modelName)
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }

        container.addView(endpointInput)
        container.addView(
            apiKeyInput,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dp(8) }
        )
        container.addView(
            modelInput,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dp(8) }
        )

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.ai_byok_dialog_title)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val url = endpointInput.text?.toString()?.trim().orEmpty()
                if (url.isNotEmpty() && !AiAssistantClient.isAllowedEndpointUrl(url)) {
                    ctx.toast(R.string.ai_byok_https_required)
                    return@setPositiveButton
                }
                val newCfg = CustomLlmConfig(
                    endpointUrl = url,
                    apiKey = apiKeyInput.text?.toString()?.trim().orEmpty(),
                    modelName = modelInput.text?.toString()?.trim().orEmpty().ifEmpty { "gpt-4o-mini" }
                )
                model.setCustomLlmConfig(newCfg)
                if (newCfg.isConfigured) {
                    AppPrefs.getInstance().ai.aiCustomLlmEnabled.setValue(true)
                }
                refreshDashboard()
                ctx.toast(R.string.ai_byok_saved)
            }
            .setNeutralButton(R.string.ai_byok_clear) { _, _ ->
                model.setCustomLlmConfig(CustomLlmConfig())
                AppPrefs.getInstance().ai.aiCustomLlmEnabled.setValue(false)
                refreshDashboard()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmWipeMemory() {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.ai_wipe_memory)
            .setMessage(R.string.ai_wipe_memory_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                SmartLearningEngine.wipeAllMemory(preserveCustomLlm = true)
                refreshDashboard()
                ctx.toast(R.string.ai_wipe_memory_done)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
