/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import androidx.annotation.ColorInt
import kotlin.math.max
import kotlin.math.roundToInt

@ColorInt
fun scaleColorAlpha(@ColorInt color: Int, opacityPercent: Int): Int {
    if (opacityPercent >= 100) return color
    val factor = (opacityPercent.coerceIn(0, 100)) / 100f
    val newAlpha = (Color.alpha(color) * factor).roundToInt().coerceIn(0, 255)
    return (color and 0x00FFFFFF) or (newAlpha shl 24)
}

fun radiusDrawable(
    r: Float,
    @ColorInt color: Int = Color.WHITE
): Drawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = r
}

fun insetRadiusDrawable(
    hInset: Int,
    vInset: Int,
    r: Float = 0f,
    @ColorInt color: Int = Color.WHITE
): Drawable = InsetDrawable(
    radiusDrawable(r, color),
    hInset, vInset, hInset, vInset
)

fun insetOvalDrawable(
    hInset: Int,
    vInset: Int,
    @ColorInt color: Int = Color.WHITE
): Drawable = InsetDrawable(
    GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    },
    hInset, vInset, hInset, vInset
)

fun shadowedKeyBackgroundDrawable(
    @ColorInt bkgColor: Int,
    @ColorInt shadowColor: Int,
    radius: Float,
    shadowWidth: Int,
    hMargin: Int,
    vMargin: Int
): Drawable = styledKeyBackgroundDrawable(
    bkgColor = bkgColor,
    shadowOrBorderColor = shadowColor,
    radius = radius,
    shadowDepthPx = shadowWidth,
    strokeWidthPx = 0,
    hMargin = hMargin,
    vMargin = vMargin
)

fun borderedKeyBackgroundDrawable(
    @ColorInt bkgColor: Int,
    @ColorInt shadowColor: Int,
    radius: Float,
    strokeWidth: Int,
    hMargin: Int,
    vMargin: Int
): Drawable = styledKeyBackgroundDrawable(
    bkgColor = bkgColor,
    shadowOrBorderColor = shadowColor,
    radius = radius,
    shadowDepthPx = 0,
    strokeWidthPx = strokeWidth,
    hMargin = hMargin,
    vMargin = vMargin
)

fun styledKeyBackgroundDrawable(
    @ColorInt bkgColor: Int,
    @ColorInt shadowOrBorderColor: Int,
    radius: Float,
    shadowDepthPx: Int,
    strokeWidthPx: Int,
    hMargin: Int,
    vMargin: Int
): Drawable {
    val keyFace = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(bkgColor)
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, shadowOrBorderColor)
        }
    }
    return if (shadowDepthPx > 0 && Color.alpha(shadowOrBorderColor) > 0) {
        val shadowLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(shadowOrBorderColor)
        }
        LayerDrawable(arrayOf(shadowLayer, keyFace)).apply {
            val bottomInset = max(0, vMargin - shadowDepthPx)
            setLayerInset(0, hMargin, vMargin + shadowDepthPx / 2, hMargin, bottomInset)
            setLayerInset(1, hMargin, vMargin, hMargin, vMargin)
        }
    } else {
        LayerDrawable(arrayOf(keyFace)).apply {
            setLayerInset(0, hMargin, vMargin, hMargin, vMargin)
        }
    }
}
