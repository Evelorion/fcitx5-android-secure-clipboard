/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

@file:OptIn(InternalSplittiesApi::class)

package org.fcitx.fcitx5.android.utils

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import splitties.experimental.InternalSplittiesApi
import splitties.resources.withResolvedThemeAttribute
import splitties.views.dsl.core.Ui

/**
 * Material-3-safe replacement for `splitties.resources.styledColor`: resolves both direct color
 * integer attributes (`TYPE_INT_COLOR_*`) and `ColorStateList` XML selector attributes
 * (`TYPE_STRING` / `0x3`, used extensively by `Theme.Material3.DayNight` for
 * `colorControlNormal`, `textColorPrimary`, `textColorSecondary`, etc.).
 */
@ColorInt
fun Context.styledColor(@AttrRes attrRes: Int): Int {
    val tv = TypedValue()
    if (!theme.resolveAttribute(attrRes, tv, true)) {
        return Color.GRAY
    }
    return if (tv.resourceId != 0) {
        runCatching { ContextCompat.getColor(this, tv.resourceId) }.getOrElse { tv.data }
    } else {
        tv.data
    }
}

@Suppress("NOTHING_TO_INLINE")
@ColorInt
inline fun View.styledColor(@AttrRes attrRes: Int): Int = context.styledColor(attrRes)

@Suppress("NOTHING_TO_INLINE")
@ColorInt
inline fun Ui.styledColor(@AttrRes attrRes: Int): Int = ctx.styledColor(attrRes)

fun Context.styledColorSL(@AttrRes attrRes: Int): ColorStateList {
    val tv = TypedValue()
    if (!theme.resolveAttribute(attrRes, tv, true)) {
        return ColorStateList.valueOf(Color.GRAY)
    }
    if (tv.resourceId != 0) {
        ContextCompat.getColorStateList(this, tv.resourceId)?.let { return it }
    }
    return ColorStateList.valueOf(styledColor(attrRes))
}

@Suppress("NOTHING_TO_INLINE")
inline fun View.styledColorSL(@AttrRes attrRes: Int): ColorStateList = context.styledColorSL(attrRes)

@Suppress("NOTHING_TO_INLINE")
inline fun Ui.styledColorSL(@AttrRes attrRes: Int): ColorStateList = ctx.styledColorSL(attrRes)

fun Context.styledFloat(@AttrRes attrRes: Int): Float = withResolvedThemeAttribute(attrRes) {
    when (type) {
        TypedValue.TYPE_FLOAT -> float
        else -> if (resourceId != 0 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            runCatching { resources.getFloat(resourceId) }.getOrDefault(0.5f)
        } else {
            0.5f
        }
    }
}

@Suppress("NOTHING_TO_INLINE")
inline fun View.styledFloat(@AttrRes attrRes: Int) = context.styledFloat(attrRes)

@Suppress("NOTHING_TO_INLINE")
inline fun Ui.styledFloat(@AttrRes attrRes: Int) = ctx.styledFloat(attrRes)

inline val ConstraintLayout.LayoutParams.unset
    get() = ConstraintLayout.LayoutParams.UNSET

@ColorInt
fun Context.styledColorOrDefault(@AttrRes attrRes: Int, @ColorInt defaultValue: Int): Int {
    val tv = TypedValue()
    if (!theme.resolveAttribute(attrRes, tv, true)) {
        return defaultValue
    }
    return if (tv.resourceId != 0) {
        runCatching { ContextCompat.getColor(this, tv.resourceId) }.getOrDefault(defaultValue)
    } else {
        tv.data
    }
}

@Suppress("NOTHING_TO_INLINE")
inline fun View.styledColorOrDefault(@AttrRes attrRes: Int, @ColorInt defaultValue: Int) =
    context.styledColorOrDefault(attrRes, defaultValue)

@Suppress("NOTHING_TO_INLINE")
inline fun Ui.styledColorOrDefault(@AttrRes attrRes: Int, @ColorInt defaultValue: Int) =
    ctx.styledColorOrDefault(attrRes, defaultValue)
