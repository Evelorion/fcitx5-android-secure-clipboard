/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates

import android.content.Context
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.utils.pressHighlightDrawable
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter

class CandidateItemUi(override val ctx: Context, val theme: Theme) : Ui {

    private val text = view(::AutoScaleTextView) {
        scaleMode = AutoScaleTextView.Mode.Proportional
        textSize = 18f // sp (Gboard clean candidate scale)
        isSingleLine = true
        gravity = gravityCenter
        val hPad = (ctx.resources.displayMetrics.density * 11f).toInt()
        setPadding(hPad, 0, hPad, 0)
        setTextColor(theme.candidateTextColor)
    }

    override val root = view(::CustomGestureView) {
        background = pressHighlightDrawable(theme.keyPressHighlightColor)

        /**
         * candidate long press feedback is handled by [org.fcitx.fcitx5.android.input.BaseInputView.showCandidateActionMenu]
         */
        longPressFeedbackEnabled = false

        add(text, lParams(wrapContent, matchParent) {
            gravity = gravityCenter
        })
    }

    fun updateCandidate(
        candidate: CandidateWord,
        highlighted: Boolean = false,
        isPrediction: Boolean = false,
        isPrimaryPrediction: Boolean = false
    ) {
        val fg = if (highlighted) theme.genericActiveForegroundColor else theme.candidateTextColor
        val altFg = theme.candidateCommentColor
        text.setTypeface(
            text.typeface,
            if (highlighted) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
        )
        val hInset = ctx.resources.displayMetrics.density.let { (4 * it).toInt() }
        val vInset = ctx.resources.displayMetrics.density.let { (5 * it).toInt() }
        val pillRadius = ctx.resources.displayMetrics.density * 18f
        root.background = when {
            highlighted -> android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(theme.keyPressHighlightColor),
                org.fcitx.fcitx5.android.input.keyboard.insetRadiusDrawable(
                    hInset, vInset, pillRadius, theme.genericActiveBackgroundColor
                ),
                org.fcitx.fcitx5.android.input.keyboard.insetRadiusDrawable(
                    hInset, vInset, pillRadius, android.graphics.Color.WHITE
                )
            )
            isPrediction -> {
                val chipFill = if (isPrimaryPrediction) {
                    androidx.core.graphics.ColorUtils.setAlphaComponent(
                        theme.genericActiveBackgroundColor, 44
                    )
                } else {
                    androidx.core.graphics.ColorUtils.setAlphaComponent(
                        theme.candidateTextColor, 20
                    )
                }
                android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(theme.keyPressHighlightColor),
                    org.fcitx.fcitx5.android.input.keyboard.insetRadiusDrawable(
                        hInset, vInset, pillRadius, chipFill
                    ),
                    org.fcitx.fcitx5.android.input.keyboard.insetRadiusDrawable(
                        hInset, vInset, pillRadius, android.graphics.Color.WHITE
                    )
                )
            }
            else -> android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(theme.keyPressHighlightColor),
                null,
                org.fcitx.fcitx5.android.input.keyboard.insetRadiusDrawable(
                    hInset, vInset, pillRadius, android.graphics.Color.WHITE
                )
            )
        }
        text.text = buildSpannedString {
            if (isPrimaryPrediction) {
                color(theme.genericActiveBackgroundColor) {
                    append("✦ ")
                }
            }
            color(fg) {
                append(candidate.text)
            }
            if (candidate.comment.isNotBlank()) {
                if (candidate.spaceBetweenComment) {
                    append(" ")
                }
                color(altFg) {
                    append(candidate.comment)
                }
            }
        }
    }
}
