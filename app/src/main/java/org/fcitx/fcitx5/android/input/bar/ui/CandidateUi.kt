/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui

import android.content.Context
import android.view.View
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.after
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent

class CandidateUi(override val ctx: Context, theme: Theme, private val horizontalView: View) : Ui {

    /**
     * Left Gboard-style toolbar shortcut pill shown exclusively during AI Next-Word Prediction
     * mode so the user can jump straight back to the expanded toolbar (Clipboard, AI, Emoji, etc.)
     * in one tap without touching any prediction pill.
     */
    val toolbarButton = ToolButton(ctx, R.drawable.ic_gboard_grid_24, theme).apply {
        setTonalPillBackground(theme.altKeyBackgroundColor, theme.keyPressHighlightColor)
        contentDescription = ctx.getString(R.string.expand_toolbar)
        visibility = View.GONE
    }

    val expandButton = ToolButton(ctx, R.drawable.ic_baseline_expand_more_24, theme).apply {
        id = R.id.expand_candidate_btn
        visibility = View.INVISIBLE
    }

    /**
     * Right `✕` dismiss button shown exclusively during AI Next-Word Prediction mode so the user
     * can close the prediction bar at any time in one tap.
     */
    val closePredictionButton = ToolButton(ctx, R.drawable.ic_gboard_close_24, theme).apply {
        contentDescription = ctx.getString(R.string.ai_dismiss_predictions)
        visibility = View.GONE
    }

    private val rightActionSlot = ctx.frameLayout {
        add(expandButton, lParams(matchParent, matchParent))
        add(closePredictionButton, lParams(matchParent, matchParent))
    }

    override val root = ctx.constraintLayout {
        add(toolbarButton, lParams(dp(40), dp(40)) {
            centerVertically()
            startOfParent()
        })
        add(rightActionSlot, lParams(dp(40), dp(40)) {
            centerVertically()
            endOfParent()
        })
        add(horizontalView, lParams(matchConstraints, matchParent) {
            centerVertically()
            after(toolbarButton)
            before(rightActionSlot)
        })
    }

    fun setPredictionModeUi(active: Boolean) {
        if (active) {
            toolbarButton.visibility = View.VISIBLE
            closePredictionButton.visibility = View.VISIBLE
            expandButton.alpha = 0f
            expandButton.isEnabled = false
        } else {
            toolbarButton.visibility = View.GONE
            closePredictionButton.visibility = View.GONE
            expandButton.alpha = 1f
            expandButton.isEnabled = true
        }
    }
}
