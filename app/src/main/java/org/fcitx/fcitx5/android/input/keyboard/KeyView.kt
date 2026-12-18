/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.FloatRange
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.KeyFontWeight
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.KeyShapeStyle
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.PunctuationPosition
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Border
import org.fcitx.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fcitx.fcitx5.android.utils.styledFloat
import org.fcitx.fcitx5.android.utils.unset
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerInParent
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.parentId
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.existingOrNewId
import splitties.views.imageResource
import splitties.views.padding
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

abstract class KeyView(ctx: Context, val theme: Theme, val def: KeyDef.Appearance) :
    CustomGestureView(ctx) {

    val shapeStyle: KeyShapeStyle
    val bordered: Boolean
    val borderStroke: Boolean
    val rippled: Boolean
    val radius: Float
    val shadowDepthPx: Int
    val strokeWidthPx: Int
    val opacityPercent: Int
    val fontWeight: KeyFontWeight
    val textScale: Float
    val hMargin: Int
    val vMargin: Int

    init {
        val prefs = ThemeManager.prefs
        shapeStyle = prefs.keyShapeStyle.getValue()
        val prefBorder = prefs.keyBorder.getValue()
        bordered = shapeStyle != KeyShapeStyle.FlatMinimal && prefBorder
        borderStroke = prefs.keyBorderStroke.getValue()
        rippled = prefs.keyRippleEffect.getValue()
        radius = dp(prefs.keyRadius.getValue().toFloat())
        shadowDepthPx = dp(prefs.keyShadowDepth.getValue())
        strokeWidthPx = max(
            if (borderStroke) dp(1) else 0,
            dp(prefs.keyStrokeWidth.getValue())
        )
        opacityPercent = prefs.keyOpacity.getValue()
        fontWeight = prefs.keyFontWeight.getValue()
        textScale = prefs.keyTextSizeScale.getValue() / 100f

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val hMarginPref =
            if (landscape) prefs.keyHorizontalMarginLandscape else prefs.keyHorizontalMargin
        val vMarginPref =
            if (landscape) prefs.keyVerticalMarginLandscape else prefs.keyVerticalMargin
        hMargin = if (def.margin) dp(hMarginPref.getValue()) else 0
        vMargin = if (def.margin) dp(vMarginPref.getValue()) else 0
    }

    private val cachedLocation = intArrayOf(0, 0)
    private val cachedBounds = Rect()
    private var boundsValid = false
    val bounds: Rect
        get() = cachedBounds.also {
            if (!boundsValid) updateBounds()
        }

    @FloatRange(0.0, 1.0)
    var layoutMarginLeft = 0f

    @FloatRange(0.0, 1.0)
    var layoutMarginRight = 0f

    protected val appearanceView = constraintLayout {
        isDuplicateParentStateEnabled = true
    }

    @ColorInt
    protected fun resolveKeySurfaceColor(): Int {
        val baseColor = when {
            def.viewId == R.id.button_space -> theme.spaceBarColor
            def.variant == Variant.Normal || def.variant == Variant.AltForeground -> theme.keyBackgroundColor
            def.variant == Variant.Alternative -> theme.altKeyBackgroundColor
            def.variant == Variant.Accent -> theme.accentKeyBackgroundColor
            else -> theme.keyBackgroundColor
        }
        return scaleColorAlpha(baseColor, opacityPercent)
    }

    private fun applyStyledKeyCard(effectiveRadius: Float) {
        appearanceView.background = styledKeyBackgroundDrawable(
            bkgColor = resolveKeySurfaceColor(),
            shadowOrBorderColor = theme.keyShadowColor,
            radius = effectiveRadius,
            shadowDepthPx = shadowDepthPx,
            strokeWidthPx = strokeWidthPx,
            hMargin = hMargin,
            vMargin = vMargin
        )
        setupPressHighlight(
            insetRadiusDrawable(
                hMargin,
                vMargin,
                effectiveRadius,
                if (rippled) Color.WHITE else theme.keyPressHighlightColor
            )
        )
    }

    init {
        isEnabled = true
        isClickable = true
        isHapticFeedbackEnabled = false
        if (def.viewId > 0) {
            id = def.viewId
        }
        if ((bordered && def.border != Border.Off) || def.border == Border.On) {
            applyStyledKeyCard(radius)
        } else {
            if (def.border != Border.Special) {
                setupPressHighlight()
            }
        }
        add(appearanceView, lParams(matchParent, matchParent))
    }

    private fun setupPressHighlight(mask: Drawable? = null) {
        appearanceView.foreground = if (rippled) {
            RippleDrawable(
                ColorStateList.valueOf(theme.keyPressHighlightColor),
                null,
                mask ?: highlightMaskDrawable(Color.WHITE)
            )
        } else if (bordered && strokeWidthPx > 0) {
            StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    borderedKeyBackgroundDrawable(
                        Color.TRANSPARENT,
                        theme.keyShadowColor,
                        radius,
                        max(dp(2), strokeWidthPx),
                        hMargin,
                        vMargin
                    )
                )
            }
        } else {
            StateListDrawable().apply {
                addState(
                    intArrayOf(android.R.attr.state_pressed),
                    mask ?: highlightMaskDrawable(theme.keyPressHighlightColor)
                )
            }
        }
    }

    private fun highlightMaskDrawable(@ColorInt color: Int): Drawable {
        return if (bordered) insetRadiusDrawable(hMargin, vMargin, radius, color)
        else InsetDrawable(ColorDrawable(color), hMargin, vMargin, hMargin, vMargin)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        appearanceView.alpha = if (enabled) 1f else styledFloat(android.R.attr.disabledAlpha)
    }

    fun updateBounds() {
        val (x, y) = cachedLocation.also { appearanceView.getLocationInWindow(it) }
        cachedBounds.set(x, y, x + appearanceView.width, y + appearanceView.height)
        boundsValid = true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        boundsValid = false
        if (layoutMarginLeft != 0f || layoutMarginRight != 0f) {
            val w = right - left
            val h = bottom - top
            val layoutWidth = (w * (1f - layoutMarginLeft - layoutMarginRight)).roundToInt()
            appearanceView.updateLayoutParams<LayoutParams> {
                leftMargin = (w * layoutMarginLeft).roundToInt()
                rightMargin = (w * layoutMarginRight).roundToInt()
            }
            appearanceView.measure(
                MeasureSpec.makeMeasureSpec(layoutWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            )
        }
        super.onLayout(changed, left, top, right, bottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if ((bordered && def.border != Border.Off) || def.border == Border.On) {
            val shouldUseCapsule = when (shapeStyle) {
                KeyShapeStyle.FullCapsule -> true
                KeyShapeStyle.GboardCapsule ->
                    def.viewId == R.id.button_return || def.viewId == R.id.button_layout_switch
                KeyShapeStyle.UniformCard, KeyShapeStyle.FlatMinimal -> false
            }
            if (shouldUseCapsule) {
                val pillRadius = max(radius, (h - vMargin * 2) / 2f)
                applyStyledKeyCard(pillRadius)
            }
            return
        }
        when (def.viewId) {
            R.id.button_space -> {
                val bkgRadius = dp(16f)
                val minHeight = dp(32)
                val hInset = dp(6)
                val vInset = if (h < minHeight) 0 else min((h - minHeight) / 2, dp(10))
                appearanceView.background = insetRadiusDrawable(
                    hInset, vInset, bkgRadius, scaleColorAlpha(theme.spaceBarColor, opacityPercent)
                )
                appearanceView.padding = 0
                setupPressHighlight(
                    insetRadiusDrawable(
                        hInset, vInset, bkgRadius,
                        if (rippled) Color.WHITE else theme.keyPressHighlightColor
                    )
                )
            }
            R.id.button_return -> {
                val pillHeight = min(h - dp(10), dp(40))
                val hInset = dp(4)
                val vInset = max(0, (h - pillHeight) / 2)
                val pillRadius = pillHeight / 2f
                appearanceView.background = insetRadiusDrawable(
                    hInset, vInset, pillRadius, scaleColorAlpha(theme.accentKeyBackgroundColor, opacityPercent)
                )
                appearanceView.padding = 0
                setupPressHighlight(
                    insetRadiusDrawable(
                        hInset, vInset, pillRadius,
                        if (rippled) Color.WHITE else theme.keyPressHighlightColor
                    )
                )
            }
        }
    }
}

private fun resolveWeightedTypeface(base: Typeface?, weight: KeyFontWeight, style: Int): Typeface {
    val isBoldRequested = (style and Typeface.BOLD) != 0
    val targetWeight = if (isBoldRequested) {
        max(weight.weightValue, 600)
    } else {
        weight.weightValue
    }
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Typeface.create(base ?: Typeface.SANS_SERIF, targetWeight, false)
    } else {
        when {
            targetWeight >= 650 -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            targetWeight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            targetWeight <= 350 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            else -> Typeface.create(Typeface.SANS_SERIF, style)
        }
    }
}

@SuppressLint("ViewConstructor")
open class TextKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.Text) :
    KeyView(ctx, theme, def) {
    val mainText = view(::AutoScaleTextView) {
        isClickable = false
        isFocusable = false
        background = null
        text = def.displayText
        val scaledSize = if (def.viewId == R.id.button_space) {
            def.textSize
        } else {
            def.textSize * textScale
        }
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, scaledSize)
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        typeface = resolveWeightedTypeface(typeface, fontWeight, def.textStyle)
        setTextColor(
            when (def.variant) {
                Variant.Normal -> theme.keyTextColor
                Variant.AltForeground, Variant.Alternative -> theme.altKeyTextColor
                Variant.Accent -> theme.accentKeyTextColor
            }
        )
        if (def.viewId == R.id.button_space) {
            alpha = 0.66f
        }
    }

    init {
        appearanceView.apply {
            add(mainText, lParams(wrapContent, wrapContent) {
                centerInParent()
            })
        }
    }
}

@SuppressLint("ViewConstructor")
class AltTextKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.AltText) :
    TextKeyView(ctx, theme, def) {
    val altText = view(::AutoScaleTextView) {
        isClickable = false
        isFocusable = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.8f * textScale.coerceIn(0.9f, 1.15f))
        setTypeface(Typeface.SANS_SERIF, Typeface.NORMAL)
        alpha = 0.60f
        text = def.altText
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
        setTextColor(
            when (def.variant) {
                Variant.Normal, Variant.AltForeground, Variant.Alternative -> theme.altKeyTextColor
                Variant.Accent -> theme.accentKeyTextColor
            }
        )
    }

    init {
        appearanceView.apply {
            add(altText, lParams(wrapContent, wrapContent))
        }
        applyLayout(resources.configuration.orientation)
    }

    private fun applyTopRightAltTextPosition() {
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topMargin = 0
            bottomToTop = unset
            topToTop = parentId
            bottomToBottom = parentId
        }
        altText.visibility = View.VISIBLE
        altText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            bottomToBottom = unset; bottomMargin = 0
            topToTop = parentId; topMargin = vMargin + dp(2)
            leftToLeft = unset
            rightToRight = parentId; rightMargin = hMargin + dp(4)
        }
    }

    private fun applyBottomAltTextPosition() {
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            bottomToBottom = unset
            topToTop = parentId; topMargin = vMargin
            bottomToTop = altText.existingOrNewId
        }
        altText.visibility = View.VISIBLE
        altText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToTop = unset; topMargin = 0
            rightMargin = 0
            leftToLeft = parentId
            rightToRight = parentId
            bottomToBottom = parentId; bottomMargin = vMargin + dp(2)
        }
    }

    private fun applyNoAltTextPosition() {
        mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topMargin = 0
            bottomToTop = unset
            topToTop = parentId
            bottomToBottom = parentId
        }
        altText.visibility = View.GONE
    }

    private fun applyLayout(orientation: Int) {
        when (ThemeManager.prefs.punctuationPosition.getValue()) {
            PunctuationPosition.Bottom -> when (orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> applyTopRightAltTextPosition()
                else -> applyBottomAltTextPosition()
            }
            PunctuationPosition.TopRight -> applyTopRightAltTextPosition()
            PunctuationPosition.None -> applyNoAltTextPosition()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        if (ThemeManager.prefs.punctuationPosition.getValue() == PunctuationPosition.TopRight) {
            return
        }
        applyLayout(newConfig.orientation)
    }
}

@SuppressLint("ViewConstructor")
class ImageKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.Image) :
    KeyView(ctx, theme, def) {
    val img = imageView {
        configure(theme, def.src, def.variant)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    init {
        appearanceView.apply {
            add(img, lParams(dp(22), dp(22)) {
                centerInParent()
            })
        }
    }
}

private fun ImageView.configure(theme: Theme, @DrawableRes src: Int, variant: Variant) = apply {
    isClickable = false
    isFocusable = false
    imageTintList = ColorStateList.valueOf(
        when (variant) {
            Variant.Normal -> theme.keyTextColor
            Variant.AltForeground, Variant.Alternative -> theme.altKeyTextColor
            Variant.Accent -> theme.accentKeyTextColor
        }
    )
    imageResource = src
}

@SuppressLint("ViewConstructor")
class ImageTextKeyView(ctx: Context, theme: Theme, def: KeyDef.Appearance.ImageText) :
    TextKeyView(ctx, theme, def) {
    private val showIconHint = ThemeManager.prefs.showEmojiHintOnComma.getValue()

    val img = imageView {
        configure(theme, def.src, def.variant)
        alpha = 0.65f
    }

    init {
        if (showIconHint) {
            appearanceView.apply {
                add(img, lParams(dp(12), dp(12)))
            }
            mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
                centerHorizontally()
                bottomToBottom = parentId
                bottomMargin = vMargin + dp(4)
                topToTop = unset
            }
            img.updateLayoutParams<ConstraintLayout.LayoutParams> {
                centerHorizontally()
                topToTop = parentId
            }
            updateMargins(resources.configuration.orientation)
        } else {
            // Clean symmetrical Gboard comma typography matching period key
            mainText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 21.5f * textScale)
            mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
                centerInParent()
            }
        }
    }

    private fun updateMargins(orientation: Int) {
        if (!showIconHint) return
        when (orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> {
                mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    bottomMargin = vMargin + dp(2)
                }
                img.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    topMargin = vMargin + dp(4)
                }
            }
            else -> {
                mainText.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    bottomMargin = vMargin + dp(4)
                }
                img.updateLayoutParams<ConstraintLayout.LayoutParams> {
                    topMargin = vMargin + dp(7)
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        updateMargins(newConfig.orientation)
    }
}
