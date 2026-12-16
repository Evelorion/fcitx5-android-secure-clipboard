/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.rime

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.rime.WanxiangModelManager
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.modified.MySwitchPreference
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.toast
import java.util.Locale

class WanxiangSettingsFragment : PaddingPreferenceFragment() {

    private lateinit var enableSwitch: MySwitchPreference
    private lateinit var statusPref: Preference
    private lateinit var importPref: Preference
    private lateinit var deletePref: Preference

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val ctx = context ?: return@registerForActivityResult
            viewLifecycleOwner.lifecycleScope.launch {
                val res = WanxiangModelManager.importFromUriAndEnable(ctx, uri)
                if (res.isSuccess) {
                    ctx.toast(R.string.wanxiang_enabled_toast)
                } else {
                    ctx.toast(
                        getString(
                            R.string.wanxiang_error_toast,
                            res.exceptionOrNull()?.localizedMessage ?: "SHA-256 mismatch"
                        )
                    )
                }
                refreshUi(WanxiangModelManager.state.value)
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addCategory(R.string.wanxiang_grammar_title) {
                isIconSpaceReserved = false

                enableSwitch = MySwitchPreference(ctx).apply {
                    key = "wanxiang_grammar_enable_ui"
                    isPersistent = false
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setTitle(R.string.wanxiang_enable_title)
                    setSummary(R.string.wanxiang_enable_summary)
                    isChecked = WanxiangModelManager.isEnabled()
                    setOnPreferenceChangeListener { _, newValue ->
                        val wantEnable = newValue as Boolean
                        handleToggleRequest(wantEnable)
                        false
                    }
                }
                addPreference(enableSwitch)

                statusPref = Preference(ctx).apply {
                    key = "wanxiang_grammar_status_ui"
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setTitle(R.string.wanxiang_status_title)
                    setOnPreferenceClickListener {
                        when (WanxiangModelManager.state.value) {
                            is WanxiangModelManager.State.Downloading -> {
                                showCancelDownloadDialog()
                            }
                            is WanxiangModelManager.State.Error -> {
                                showDownloadConfirmDialog()
                            }
                            else -> {}
                        }
                        true
                    }
                }
                addPreference(statusPref)
            }

            addCategory(R.string.wanxiang_manage_category) {
                isIconSpaceReserved = false

                importPref = Preference(ctx).apply {
                    key = "wanxiang_grammar_import_ui"
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setTitle(R.string.wanxiang_import_title)
                    setSummary(R.string.wanxiang_import_summary)
                    setOnPreferenceClickListener {
                        if (!WanxiangModelManager.isBusy) {
                            importLauncher.launch(arrayOf("*/*"))
                        }
                        true
                    }
                }
                addPreference(importPref)

                deletePref = Preference(ctx).apply {
                    key = "wanxiang_grammar_delete_ui"
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setTitle(R.string.wanxiang_delete_title)
                    setSummary(R.string.wanxiang_delete_summary)
                    setOnPreferenceClickListener {
                        if (!WanxiangModelManager.isBusy && WanxiangModelManager.isModelDownloaded()) {
                            showDeleteConfirmDialog()
                        }
                        true
                    }
                }
                addPreference(deletePref)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                WanxiangModelManager.state.collect { st ->
                    refreshUi(st)
                }
            }
        }
    }

    private fun handleToggleRequest(wantEnable: Boolean) {
        val ctx = context ?: return
        if (WanxiangModelManager.isBusy) return

        if (wantEnable) {
            if (WanxiangModelManager.isModelDownloaded()) {
                viewLifecycleOwner.lifecycleScope.launch {
                    val res = WanxiangModelManager.setEnabledAndDeploy(true)
                    if (res.isSuccess) {
                        ctx.toast(R.string.wanxiang_enabled_toast)
                    }
                    refreshUi(WanxiangModelManager.state.value)
                }
            } else {
                showDownloadConfirmDialog()
            }
        } else {
            viewLifecycleOwner.lifecycleScope.launch {
                val res = WanxiangModelManager.setEnabledAndDeploy(false)
                if (res.isSuccess) {
                    ctx.toast(R.string.wanxiang_disabled_toast)
                }
                refreshUi(WanxiangModelManager.state.value)
            }
        }
    }

    private fun showDownloadConfirmDialog() {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.wanxiang_download_dialog_title)
            .setMessage(R.string.wanxiang_download_dialog_msg)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                WanxiangModelManager.clearError()
                refreshUi(WanxiangModelManager.state.value)
            }
            .setNeutralButton(R.string.wanxiang_import_short) { _, _ ->
                importLauncher.launch(arrayOf("*/*"))
            }
            .setPositiveButton(R.string.wanxiang_download_now) { _, _ ->
                WanxiangModelManager.startDownloadAndEnable {
                    context?.toast(R.string.wanxiang_enabled_toast)
                }
            }
            .show()
    }

    private fun showCancelDownloadDialog() {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.wanxiang_cancel_download_title)
            .setMessage(R.string.wanxiang_cancel_download_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                WanxiangModelManager.cancelDownload()
                ctx.toast(R.string.wanxiang_download_cancelled)
            }
            .show()
    }

    private fun showDeleteConfirmDialog() {
        val ctx = context ?: return
        AlertDialog.Builder(ctx)
            .setTitle(R.string.wanxiang_delete_title)
            .setMessage(R.string.wanxiang_delete_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    WanxiangModelManager.deleteModelAndDeploy()
                    ctx.toast(R.string.wanxiang_deleted_toast)
                    refreshUi(WanxiangModelManager.state.value)
                }
            }
            .show()
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    private fun refreshUi(st: WanxiangModelManager.State) {
        if (!::enableSwitch.isInitialized) return
        val downloaded = WanxiangModelManager.isModelDownloaded()
        val enabled = WanxiangModelManager.isEnabled()
        val busy = st is WanxiangModelManager.State.Downloading || st is WanxiangModelManager.State.Deploying

        enableSwitch.isEnabled = !busy
        enableSwitch.isChecked = enabled
        importPref.isEnabled = !busy
        deletePref.isEnabled = !busy && downloaded

        statusPref.summary = when (st) {
            is WanxiangModelManager.State.Downloading -> {
                val pct = if (st.totalBytes > 0) ((st.downloadedBytes * 100L) / st.totalBytes).toInt() else 0
                getString(
                    R.string.wanxiang_status_downloading,
                    st.sourceLabel,
                    pct,
                    formatMb(st.downloadedBytes),
                    formatMb(st.totalBytes)
                )
            }
            is WanxiangModelManager.State.Deploying -> getString(R.string.wanxiang_status_deploying)
            is WanxiangModelManager.State.Error -> getString(R.string.wanxiang_status_error, st.message)
            is WanxiangModelManager.State.Idle -> when {
                downloaded && enabled -> getString(R.string.wanxiang_status_active, formatMb(WanxiangModelManager.EXPECTED_BYTES))
                downloaded -> getString(R.string.wanxiang_status_downloaded_off, formatMb(WanxiangModelManager.EXPECTED_BYTES))
                else -> getString(R.string.wanxiang_status_not_downloaded)
            }
        }
    }
}
