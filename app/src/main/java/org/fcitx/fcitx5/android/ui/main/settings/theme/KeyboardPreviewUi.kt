/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.NavbarBackground
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.utils.navbarFrameHeight
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerInParent
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalMargin
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent
import splitties.views.imageDrawable
import splitties.views.imageResource

class KeyboardPreviewUi(override val ctx: Context, val theme: Theme) : Ui {

    var intrinsicWidth: Int = -1
        private set

    var intrinsicHeight: Int = -1
        private set

    private val keyboardPrefs = AppPrefs.getInstance().keyboard
    private val keyboardHeightPercent by keyboardPrefs.keyboardHeightPercent
    private val keyboardHeightPercentLandscape by keyboardPrefs.keyboardHeightPercentLandscape
    private val keyboardSidePadding by keyboardPrefs.keyboardSidePadding
    private val keyboardSidePaddingLandscape by keyboardPrefs.keyboardSidePaddingLandscape
    private val keyboardBottomPadding by keyboardPrefs.keyboardBottomPadding
    private val keyboardBottomPaddingLandscape by keyboardPrefs.keyboardBottomPaddingLandscape

    private val keyboardSidePaddingPx: Int
        get() {
            val value = when (ctx.resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardSidePaddingLandscape
                else -> keyboardSidePadding
            }
            return ctx.dp(value)
        }

    private val keyboardBottomPaddingPx: Int
        get() {
            val value = when (ctx.resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> keyboardBottomPaddingLandscape
                else -> keyboardBottomPadding
            }
            return ctx.dp(value)
        }

    private val navbarBackground = ThemeManager.prefs.navbarBackground

    private val navbarBkgChangeListener = ManagedPreference.OnChangeListener<Any> { _, _ ->
        recalculateSize()
    }

    private val bkg = imageView {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }

    private val barHeight = ctx.dp(40)

    private val fakeGridPill = imageView {
        imageResource = R.drawable.ic_gboard_grid_24
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = ctx.dp(6)
        setPadding(pad, pad, pad, pad)
    }

    private val fakeCollapseIcon = imageView {
        imageResource = R.drawable.ic_baseline_arrow_drop_down_24
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = ctx.dp(8)
        setPadding(pad, pad, pad, pad)
    }

    private val fakePrimaryCandidate = textView {
        text = "你好"
        textSize = 15.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(ctx.dp(14), ctx.dp(4), ctx.dp(14), ctx.dp(4))
    }

    private val fakeSecondaryCandidate1 = textView {
        text = "世界"
        textSize = 15.5f
        gravity = Gravity.CENTER
        setPadding(ctx.dp(14), ctx.dp(4), ctx.dp(14), ctx.dp(4))
    }

    private val fakeSecondaryCandidate2 = textView {
        text = "雾凇"
        textSize = 15.5f
        gravity = Gravity.CENTER
        setPadding(ctx.dp(14), ctx.dp(4), ctx.dp(14), ctx.dp(4))
    }

    private val fakeCandidateRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(fakePrimaryCandidate, LinearLayout.LayoutParams(wrapContent, wrapContent).apply {
            marginStart = ctx.dp(6)
            marginEnd = ctx.dp(4)
        })
        addView(fakeSecondaryCandidate1, LinearLayout.LayoutParams(wrapContent, wrapContent).apply {
            horizontalMargin = ctx.dp(4)
        })
        addView(fakeSecondaryCandidate2, LinearLayout.LayoutParams(wrapContent, wrapContent).apply {
            horizontalMargin = ctx.dp(4)
        })
    }

    private val fakeKawaiiBar = constraintLayout {
        add(fakeGridPill, lParams(dp(30), dp(30)) {
            startOfParent(dp(8))
            centerVertically()
        })
        add(fakeCollapseIcon, lParams(dp(36), dp(36)) {
            endOfParent(dp(4))
            centerVertically()
        })
        add(fakeCandidateRow, lParams(matchConstraints, matchParent) {
            startToEndOf(fakeGridPill, dp(4))
            endToStartOf(fakeCollapseIcon, dp(4))
            centerVertically()
        })
    }

    private var keyboardWidth = -1
    private var keyboardHeight = -1
    private lateinit var fakeKeyboardWindow: TextKeyboard

    private val fakeInputView = constraintLayout {
        add(bkg, lParams {
            centerInParent()
        })
        add(fakeKawaiiBar, lParams(height = dp(40)) {
            centerHorizontally()
        })
    }

    override val root = object : FrameLayout(ctx) {
        init {
            add(fakeInputView, lParams())
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            recalculateSize()
            onSizeMeasured?.invoke(intrinsicWidth, intrinsicHeight)
            navbarBackground.registerOnChangeListener(navbarBkgChangeListener)
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            recalculateSize()
        }

        override fun onDetachedFromWindow() {
            navbarBackground.unregisterOnChangeListener(navbarBkgChangeListener)
            super.onDetachedFromWindow()
        }
    }

    var onSizeMeasured: ((Int, Int) -> Unit)? = null

    private fun keyboardWindowAspectRatio(): Pair<Int, Int> {
        val resources = ctx.resources
        val displayMetrics = resources.displayMetrics
        val w = displayMetrics.widthPixels
        val h = displayMetrics.heightPixels
        val hPercent = when (resources.configuration.orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> keyboardHeightPercentLandscape
            else -> keyboardHeightPercent
        }
        return w to (h * hPercent / 100)
    }

    init {
        val (w, h) = keyboardWindowAspectRatio()
        keyboardWidth = w
        keyboardHeight = h
        setTheme(theme)
    }

    fun recalculateSize() {
        val (w, h) = keyboardWindowAspectRatio()
        keyboardWidth = w
        keyboardHeight = h
        fakeKeyboardWindow.updateLayoutParams<ConstraintLayout.LayoutParams> {
            height = keyboardHeight
            horizontalMargin = keyboardSidePaddingPx
        }
        intrinsicWidth = keyboardWidth
        intrinsicHeight = barHeight + keyboardHeight + keyboardBottomPaddingPx
        if (navbarBackground.getValue() == NavbarBackground.Full) {
            ViewCompat.getRootWindowInsets(root)?.also {
                if (it.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom > 0 ||
                    it.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom > 0
                ) {
                    intrinsicHeight += ctx.navbarFrameHeight()
                }
            }
        }
        fakeInputView.updateLayoutParams<FrameLayout.LayoutParams> {
            width = intrinsicWidth
            height = intrinsicHeight
        }
    }

    fun setBackground(drawable: Drawable) {
        bkg.imageDrawable = drawable
    }

    fun setTheme(theme: Theme, background: Drawable? = null) {
        val effectiveBorder = ThemeManager.prefs.keyBorder.getValue() &&
            ThemeManager.prefs.keyShapeStyle.getValue() != org.fcitx.fcitx5.android.data.theme.ThemePrefs.KeyShapeStyle.FlatMinimal
        setBackground(background ?: theme.backgroundDrawable(effectiveBorder))
        if (this::fakeKeyboardWindow.isInitialized) {
            fakeInputView.removeView(fakeKeyboardWindow)
        }
        fakeKawaiiBar.backgroundColor = if (effectiveBorder || theme.backgroundImageDrawableExists()) {
            Color.TRANSPARENT
        } else {
            theme.barColor
        }
        fakeGridPill.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.altKeyBackgroundColor)
        }
        fakeGridPill.imageTintList = ColorStateList.valueOf(theme.altKeyTextColor)
        fakeCollapseIcon.imageTintList = ColorStateList.valueOf(theme.altKeyTextColor)

        fakePrimaryCandidate.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(999f)
            setColor(theme.genericActiveBackgroundColor)
        }
        fakePrimaryCandidate.setTextColor(theme.genericActiveForegroundColor)
        fakeSecondaryCandidate1.setTextColor(theme.candidateTextColor)
        fakeSecondaryCandidate2.setTextColor(theme.candidateTextColor)

        fakeKeyboardWindow = TextKeyboard(ctx, theme).also {
            it.onAttach()
            it.space.mainText.text = "雾凇拼音"
        }
        fakeInputView.apply {
            add(fakeKeyboardWindow, lParams(matchConstraints, keyboardHeight) {
                below(fakeKawaiiBar)
                centerHorizontally(keyboardSidePaddingPx)
            })
        }
    }

    private fun Theme.backgroundImageDrawableExists(): Boolean =
        this is Theme.Custom && this.backgroundImage != null
}
