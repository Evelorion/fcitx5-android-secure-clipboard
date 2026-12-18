/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.annotation.Keep
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.styledColor
import splitties.views.backgroundColor
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

/**
 * Wraps [KeyboardPreviewUi] in a crisp scaled Material 3 rounded card without negative-margin
 * clipping hacks, auto-measuring to the exact scaled dimensions.
 */
class ScaledKeyboardPreviewCard(
    context: android.content.Context,
    val previewUi: KeyboardPreviewUi,
    private val scaleFactor: Float = 0.60f
) : FrameLayout(context) {

    init {
        val cardRadius = dp(18f)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cardRadius
        }
        outlineProvider = ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        elevation = dp(4f)

        previewUi.root.apply {
            pivotX = 0f
            pivotY = 0f
            scaleX = scaleFactor
            scaleY = scaleFactor
        }
        addView(previewUi.root, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        previewUi.recalculateSize()
        val rawW = previewUi.intrinsicWidth.coerceAtLeast(1)
        val rawH = previewUi.intrinsicHeight.coerceAtLeast(1)
        previewUi.root.measure(
            MeasureSpec.makeMeasureSpec(rawW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(rawH, MeasureSpec.EXACTLY)
        )
        val scaledW = (rawW * scaleFactor).toInt()
        val scaledH = (rawH * scaleFactor).toInt()
        setMeasuredDimension(scaledW, scaledH)
    }
}

class ThemeFragment : Fragment() {

    private lateinit var previewUi: KeyboardPreviewUi
    private lateinit var previewCard: ScaledKeyboardPreviewCard
    private lateinit var tabLayout: TabLayout
    private lateinit var viewPager: ViewPager2

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        lifecycleScope.launch {
            previewUi.setTheme(it)
            previewCard.requestLayout()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = with(requireContext()) {
        val surfaceBg = styledColor(com.google.android.material.R.attr.colorSurface)

        previewUi = KeyboardPreviewUi(this, ThemeManager.activeTheme)
        previewCard = ScaledKeyboardPreviewCard(this, previewUi, scaleFactor = 0.58f)
        ThemeManager.addOnChangedListener(onThemeChangeListener)

        tabLayout = TabLayout(this).apply {
            backgroundColor = surfaceBg
        }

        viewPager = ViewPager2(this).apply {
            adapter = object : FragmentStateAdapter(this@ThemeFragment) {
                override fun getItemCount() = 2
                override fun createFragment(position: Int): Fragment = when (position) {
                    0 -> ThemeListFragment()
                    else -> ThemeSettingsFragment()
                }
            }
        }

        TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = getString(
                when (position) {
                    0 -> R.string.theme
                    else -> R.string.configure
                }
            )
        }.attach()

        val previewWrapper = constraintLayout {
            backgroundColor = surfaceBg
            add(previewCard, lParams(wrapContent, wrapContent) {
                topOfParent(dp(6))
                startOfParent()
                endOfParent()
            })
            add(tabLayout, lParams(matchParent, wrapContent) {
                below(previewCard, dp(8))
                centerHorizontally()
                bottomOfParent()
            })
        }

        constraintLayout {
            backgroundColor = surfaceBg
            add(previewWrapper, lParams(height = wrapContent) {
                topOfParent()
                startOfParent()
                endOfParent()
            })
            add(viewPager, lParams {
                below(previewWrapper)
                startOfParent()
                endOfParent()
                bottomOfParent()
            })
        }
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ThemeManager.syncToDeviceEncryptedStorage()
        }
        super.onStop()
    }

    override fun onDestroy() {
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        super.onDestroy()
    }
}
