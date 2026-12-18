/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.rippleDrawable
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerInParent
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import splitties.views.imageResource
import splitties.views.setPaddingDp

class ThemeThumbnailUi(override val ctx: Context) : Ui {

    enum class State { Normal, Selected, LightMode, DarkMode }

    val bkg = imageView {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    val bar = view(::View)

    private val miniKeyRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
    }
    private val miniKeys = Array(5) {
        View(ctx).also { key ->
            miniKeyRow.addView(
                key,
                LinearLayout.LayoutParams(0, ctx.dp(13), 1f).apply {
                    marginStart = ctx.dp(2)
                    marginEnd = ctx.dp(2)
                }
            )
        }
    }

    val spaceBar = view(::View)

    val returnKey = view(::View)

    val themeTitle = textView {
        textSize = 11f
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPaddingDp(6, 2, 6, 2)
    }

    val checkMark = imageView {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPaddingDp(6, 6, 6, 6)
    }

    val editButton = imageView {
        setPaddingDp(8, 8, 8, 8)
        scaleType = ImageView.ScaleType.FIT_CENTER
        imageResource = R.drawable.ic_baseline_edit_24
    }

    val dynamicIcon = imageView {
        setPaddingDp(5, 5, 5, 5)
        scaleType = ImageView.ScaleType.FIT_CENTER
        imageResource = R.drawable.ic_baseline_auto_awesome_24
    }

    private var currentTheme: Theme? = null
    private var currentState: State = State.Normal

    override val root = constraintLayout {
        val cardRadius = dp(14f)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cardRadius
            setColor(Color.TRANSPARENT)
        }
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        elevation = dp(2f)

        add(bkg, lParams(matchParent, matchParent))
        add(bar, lParams(matchParent, dp(18)) {
            topOfParent()
        })
        add(themeTitle, lParams(wrapContent, wrapContent) {
            topOfParent(dp(2))
            startOfParent(dp(22))
        })
        add(miniKeyRow, lParams(matchConstraints, wrapContent) {
            below(bar, dp(6))
            above(spaceBar, dp(4))
            startOfParent(dp(6))
            endOfParent(dp(6))
        })
        add(spaceBar, lParams(height = dp(11)) {
            centerHorizontally()
            bottomOfParent(dp(7))
            matchConstraintPercentWidth = 0.48f
        })
        add(returnKey, lParams(dp(22), dp(11)) {
            rightOfParent(dp(7))
            bottomOfParent(dp(7))
        })
        add(checkMark, lParams(dp(34), dp(34)) {
            centerInParent()
        })
        add(editButton, lParams(dp(34), dp(34)) {
            topOfParent(dp(2))
            endOfParent(dp(2))
        })
        add(dynamicIcon, lParams(dp(26), dp(26)) {
            topOfParent(dp(2))
            startOfParent(dp(2))
        })
    }

    private fun localizedThemeDisplayName(theme: Theme): String = when (theme.name) {
        "MonetLight" -> ctx.getString(R.string.theme_name_monet_light)
        "MonetDark" -> ctx.getString(R.string.theme_name_monet_dark)
        "GboardLight" -> ctx.getString(R.string.theme_name_gboard_light)
        "GboardDark" -> ctx.getString(R.string.theme_name_gboard_dark)
        "AMOLEDBlack" -> ctx.getString(R.string.theme_name_amoled_black)
        "SakuraLight" -> ctx.getString(R.string.theme_name_sakura_light)
        "EmeraldDark" -> ctx.getString(R.string.theme_name_emerald_dark)
        else -> theme.name.take(14)
    }

    fun setTheme(theme: Theme) {
        currentTheme = theme
        root.foreground = rippleDrawable(theme.keyPressHighlightColor)
        bkg.imageDrawable = theme.backgroundDrawable(keyBorder = true)
        bar.backgroundColor = theme.barColor

        themeTitle.text = localizedThemeDisplayName(theme)
        themeTitle.setTextColor(theme.keyTextColor.alpha(0.82f))
        val hasDynamicBadge = theme is Theme.Monet
        themeTitle.updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
            marginStart = ctx.dp(if (hasDynamicBadge) 24 else 6)
        }

        miniKeys.forEachIndexed { idx, keyView ->
            keyView.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dp(4f)
                setColor(if (idx == 0) theme.altKeyBackgroundColor else theme.keyBackgroundColor)
            }
        }
        spaceBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(4f)
            setColor(theme.spaceBarColor)
        }
        returnKey.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(99f)
            setColor(theme.accentKeyBackgroundColor)
        }
        val foregroundTint = ColorStateList.valueOf(theme.altKeyTextColor)
        editButton.apply {
            visibility = if (theme is Theme.Custom) View.VISIBLE else View.GONE
            background = rippleDrawable(theme.keyPressHighlightColor)
            imageTintList = foregroundTint
        }
        dynamicIcon.apply {
            visibility = if (hasDynamicBadge) View.VISIBLE else View.GONE
            imageTintList = ColorStateList.valueOf(theme.accentKeyBackgroundColor)
        }
        updateBorderAndBadge()
    }

    private fun updateBorderAndBadge() {
        val theme = currentTheme ?: return
        val selected = currentState != State.Normal
        root.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(14f)
            setColor(theme.backgroundColor)
            setStroke(
                ctx.dp(if (selected) 2 else 1),
                if (selected) theme.accentKeyBackgroundColor else theme.dividerColor
            )
        }
        checkMark.isVisible = selected
        if (selected) {
            checkMark.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(theme.accentKeyBackgroundColor)
            }
            checkMark.imageTintList = ColorStateList.valueOf(theme.accentKeyTextColor)
        }
    }

    fun setChecked(checked: Boolean) {
        setChecked(if (checked) State.Selected else State.Normal)
    }

    fun setChecked(state: State) {
        currentState = state
        checkMark.imageResource = when (state) {
            State.Normal -> 0
            State.Selected -> R.drawable.ic_baseline_check_24
            State.LightMode -> R.drawable.ic_baseline_light_mode_24
            State.DarkMode -> R.drawable.ic_baseline_dark_mode_24
        }
        updateBorderAndBadge()
    }
}
