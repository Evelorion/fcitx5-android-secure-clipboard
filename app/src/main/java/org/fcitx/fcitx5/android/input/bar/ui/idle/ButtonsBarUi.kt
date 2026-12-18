/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui.idle

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

class ButtonsBarUi(override val ctx: Context, private val theme: Theme) : Ui {

    private val buttonRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    override val root = HorizontalScrollView(ctx).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(ctx.dp(18))
        addView(buttonRow, lParams(wrapContent, matchParent))
    }

    private fun toolButton(@DrawableRes icon: Int) = ToolButton(ctx, icon, theme).also {
        val minWidth = ctx.dp(52)
        val height = ctx.dp(40)
        // Each button never shrinks below 52dp x 40dp (keeping full icon size & comfortable tap target);
        // if fewer buttons are visible, weight=1f + isFillViewport=true distributes extra space evenly,
        // and if more buttons are visible, HorizontalScrollView enables smooth horizontal scrolling.
        buttonRow.addView(it, LinearLayout.LayoutParams(minWidth, height, 1f))
    }

    val emojiButton = toolButton(R.drawable.ic_baseline_tag_faces_24).apply {
        contentDescription = ctx.getString(R.string.emoji)
    }

    val aiButton = toolButton(R.drawable.ic_ai_sparkle_24).apply {
        contentDescription = ctx.getString(R.string.ai_assistant_title)
    }

    val clipboardButton = toolButton(R.drawable.ic_clipboard).apply {
        contentDescription = ctx.getString(R.string.clipboard)
    }

    /**
     * Secure capture of the current text selection. Hidden by default; [KawaiiBarComponent]
     * shows it only when the secure clipboard mode is enabled and the default input method is
     * active, and dims it when the focused editor does not allow the action.
     */
    val shieldButton = toolButton(R.drawable.ic_shield_24).apply {
        contentDescription = ctx.getString(R.string.secure_capture_shield)
        visibility = View.GONE
    }

    val cursorMoveButton = toolButton(R.drawable.ic_cursor_move).apply {
        contentDescription = ctx.getString(R.string.text_editing)
    }

    val undoButton = toolButton(R.drawable.ic_baseline_undo_24).apply {
        contentDescription = ctx.getString(R.string.undo)
    }

    val redoButton = toolButton(R.drawable.ic_baseline_redo_24).apply {
        contentDescription = ctx.getString(R.string.redo)
    }

    val moreButton = toolButton(R.drawable.ic_baseline_more_horiz_24).apply {
        contentDescription = ctx.getString(R.string.status_area)
    }

}
