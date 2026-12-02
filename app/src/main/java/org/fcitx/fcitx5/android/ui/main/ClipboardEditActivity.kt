/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.databinding.ActivityClipboardEditBinding
import org.fcitx.fcitx5.android.ui.securecapture.SecureUnlockGate
import org.fcitx.fcitx5.android.utils.clipboardManager
import org.fcitx.fcitx5.android.utils.inputMethodManager
import org.fcitx.fcitx5.android.utils.str
import org.fcitx.fcitx5.android.utils.toast

class ClipboardEditActivity : Activity() {

    private val scope: CoroutineScope = MainScope()

    private lateinit var editText: EditText

    private var entryId: Int = -1

    private var authenticating: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ClipboardManager.isSecureMode) {
            // Decrypted text must not leak into screenshots, screen recordings, or recents.
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        window.attributes.gravity = Gravity.TOP
        val binding = ActivityClipboardEditBinding.inflate(layoutInflater).apply {
            editText = clipboardEditText
            clipboardEditCancel.setOnClickListener { finish() }
            clipboardEditOk.setOnClickListener { finishEditing() }
            clipboardEditCopy.setOnClickListener { finishEditing(copy = true) }
            if (ClipboardManager.isSecureMode) {
                // Secure records are ciphertext at rest; writing the edited text back to the
                // system clipboard would bypass the feature, so the copy action is disabled.
                clipboardEditCopy.isEnabled = false
                clipboardEditCopy.alpha = 0.5f
            }
        }
        setContentView(binding.root)
        processIntent(intent)
    }

    private fun finishEditing(copy: Boolean = false) {
        if (authenticating || entryId < 0) return
        val str = editText.str
        scope.launch {
            ClipboardManager.updateText(entryId, str)
            // Defence in depth: the button is disabled in secure mode, and even if it were
            // triggered the decrypted text must never reach the system clipboard.
            if (copy && !ClipboardManager.isSecureMode) {
                clipboardManager.setPrimaryClip(ClipData.newPlainText("", str))
            }
        }
        finish()
    }

    private fun setEntry(entry: ClipboardEntry) {
        entryId = entry.id
        editText.setText(entry.text)
        editText.requestFocus()
        inputMethodManager.showSoftInput(editText, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processIntent(intent)
    }

    private fun processIntent(intent: Intent) {
        if (authenticating) return
        scope.launch {
            val id = intent.run {
                if (getBooleanExtra(LAST_ENTRY, false)) {
                    ClipboardManager.lastEntry?.id ?: -1
                } else {
                    getIntExtra(ENTRY_ID, -1)
                }
            }
            if (id < 0) return@launch
            if (ClipboardManager.isSecureMode) {
                entryId = -1
                editText.text = null
                authenticating = true
                val auth = try {
                    SecureUnlockGate.requireAuthIfEnabled(this@ClipboardEditActivity)
                } finally {
                    authenticating = false
                }
                if (isFinishing || isDestroyed) return@launch
                when (auth) {
                    SecureUnlockGate.AuthCheckResult.Allowed -> Unit
                    SecureUnlockGate.AuthCheckResult.Unavailable -> {
                        toast(R.string.secure_paste_auth_unavailable)
                        finish()
                        return@launch
                    }

                    SecureUnlockGate.AuthCheckResult.Failed -> {
                        toast(R.string.auth_failed)
                        finish()
                        return@launch
                    }
                }
            }
            // get(id) only returns the masked display item in secure mode, so read exactly one
            // record with readEntry(id); the plaintext lives only as long as this activity.
            val entry = ClipboardManager.readEntry(id)
            if (entry == null) {
                finish()
                return@launch
            }
            setEntry(entry)
        }
    }

    override fun onStop() {
        super.onStop()
        if (!authenticating) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    companion object {
        const val ENTRY_ID = "id"
        const val LAST_ENTRY = "last_entry"
    }
}
