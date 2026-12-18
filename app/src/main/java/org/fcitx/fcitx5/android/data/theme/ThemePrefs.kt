/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2023-2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.data.theme

import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.content.edit
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceCategory
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum

class ThemePrefs(sharedPreferences: SharedPreferences) :
    ManagedPreferenceCategory(R.string.theme, sharedPreferences) {

    private fun themePreference(
        @StringRes
        title: Int,
        key: String,
        defaultValue: Theme,
        @StringRes
        summary: Int? = null,
        enableUiOn: (() -> Boolean)? = null
    ): ManagedThemePreference {
        val pref = ManagedThemePreference(sharedPreferences, key, defaultValue)
        val ui = ManagedThemePreferenceUi(title, key, defaultValue, summary, enableUiOn)
        pref.register()
        ui.registerUi()
        return pref
    }

    // --- Google Material You Dynamic Color Controls ---
    val monetSeedSource = enumList(
        R.string.monet_seed_source,
        "monet_seed_source",
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            DynamicColorEngine.SeedSource.SystemWallpaper
        } else {
            DynamicColorEngine.SeedSource.CustomSeed
        }
    )

    /**
     * Custom ARGB seed color for Google Dynamic Color when [monetSeedSource] is CustomSeed
     * (or on Android < 12). Edited visually in ThemeFragment / CustomThemeActivity.
     */
    val monetSeedColor = ManagedPreference.PInt(
        sharedPreferences,
        "monet_seed_color",
        DynamicColorEngine.DEFAULT_PIXEL_SEED
    ).also {
        it.register()
    }

    val uiV2MaterialYouMigrated = ManagedPreference.PBool(
        sharedPreferences,
        "ui_v2_material_you_migrated",
        false
    ).also {
        it.register()
    }

    val monetSchemeStyle = enumList(
        R.string.monet_scheme_style,
        "monet_scheme_style",
        DynamicColorEngine.SchemeStyle.TonalSpot
    )

    val monetContrast = enumList(
        R.string.monet_contrast_level,
        "monet_contrast_level",
        DynamicColorEngine.ContrastMode.Standard
    )

    val monetAmoledBlack = switch(
        R.string.monet_amoled_black,
        "monet_amoled_black",
        false,
        summary = R.string.monet_amoled_black_summary
    )

    // --- Key Shape, Elevation, Border, Opacity & Typography ---
    enum class KeyShapeStyle(override val stringRes: Int) : ManagedPreferenceEnum {
        GboardCapsule(R.string.key_shape_gboard_capsule),
        UniformCard(R.string.key_shape_uniform_card),
        FullCapsule(R.string.key_shape_full_capsule),
        FlatMinimal(R.string.key_shape_flat_minimal);
    }

    val keyShapeStyle = enumList(
        R.string.key_shape_style,
        "key_shape_style",
        KeyShapeStyle.GboardCapsule
    )

    val keyBorder = switch(R.string.key_border, "key_border", true)

    val keyBorderStroke = switch(
        R.string.key_border_stroke, "key_border_stroke", false,
        enableUiOn = { keyBorder.getValue() }
    )

    val keyShadowDepth = int(
        R.string.key_shadow_depth,
        "key_shadow_depth",
        1,
        0,
        6,
        "dp",
        enableUiOn = { keyBorder.getValue() }
    )

    val keyStrokeWidth = int(
        R.string.key_stroke_width,
        "key_stroke_width",
        0,
        0,
        3,
        "dp",
        enableUiOn = { keyBorder.getValue() }
    )

    val keyOpacity = int(
        R.string.key_opacity,
        "key_opacity",
        100,
        25,
        100,
        "%"
    )

    val keyRippleEffect = switch(R.string.key_ripple_effect, "key_ripple_effect", true)

    val keyHorizontalMargin: ManagedPreference.PInt
    val keyHorizontalMarginLandscape: ManagedPreference.PInt

    init {
        val (primary, secondary) = twinInt(
            R.string.key_horizontal_margin,
            R.string.portrait,
            "key_horizontal_margin",
            3,
            R.string.landscape,
            "key_horizontal_margin_landscape",
            3,
            0,
            24,
            "dp"
        )
        keyHorizontalMargin = primary
        keyHorizontalMarginLandscape = secondary
    }

    val keyVerticalMargin: ManagedPreference.PInt
    val keyVerticalMarginLandscape: ManagedPreference.PInt

    init {
        val (primary, secondary) = twinInt(
            R.string.key_vertical_margin,
            R.string.portrait,
            "key_vertical_margin",
            5,
            R.string.landscape,
            "key_vertical_margin_landscape",
            3,
            0,
            24,
            "dp"
        )
        keyVerticalMargin = primary
        keyVerticalMarginLandscape = secondary
    }

    val keyRadius = int(R.string.key_radius, "key_radius", 11, 0, 48, "dp")

    enum class KeyFontWeight(override val stringRes: Int, val weightValue: Int) : ManagedPreferenceEnum {
        Light(R.string.key_font_weight_light, 300),
        Regular(R.string.key_font_weight_regular, 400),
        Medium(R.string.key_font_weight_medium, 500),
        Bold(R.string.key_font_weight_bold, 700);
    }

    val keyFontWeight = enumList(
        R.string.key_font_weight,
        "key_font_weight",
        KeyFontWeight.Regular
    )

    val keyTextSizeScale = int(
        R.string.key_text_size_scale,
        "key_text_size_scale",
        100,
        80,
        130,
        "%"
    )

    val showCandidateDivider = switch(
        R.string.show_candidate_divider,
        "show_candidate_divider",
        false
    )

    val showEmojiHintOnComma = switch(
        R.string.show_emoji_hint_on_comma,
        "show_emoji_hint_on_comma",
        false
    )

    val textEditingButtonRadius =
        int(R.string.text_editing_button_radius, "text_editing_button_radius", 14, 0, 48, "dp")

    val clipboardEntryRadius =
        int(R.string.clipboard_entry_radius, "clipboard_entry_radius", 14, 0, 48, "dp")

    enum class PunctuationPosition(override val stringRes: Int) : ManagedPreferenceEnum {
        None(R.string.punctuation_pos_none),
        Bottom(R.string.punctuation_pos_bottom),
        TopRight(R.string.punctuation_pos_top_right);
    }

    val punctuationPosition = enumList(
        R.string.punctuation_position,
        "punctuation_position",
        PunctuationPosition.TopRight
    )

    enum class NavbarBackground(override val stringRes: Int) : ManagedPreferenceEnum {
        None(R.string.navbar_bkg_none),
        ColorOnly(R.string.navbar_bkg_color_only),
        Full(R.string.navbar_bkg_full);
    }

    val navbarBackground = enumList(
        R.string.navbar_background,
        "navbar_background",
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) NavbarBackground.Full else NavbarBackground.ColorOnly,
        // 35+ forces edge to edge
        enableUiOn = { Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM }
    ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            sharedPreferences.edit {
                remove(this@apply.key)
            }
        }
    }

    /**
     * When [followSystemDayNightTheme] is disabled, this theme is used.
     * This is effectively an internal preference which does not need UI.
     */
    val normalModeTheme = ManagedThemePreference(
        sharedPreferences, "normal_mode_theme", ThemeManager.DefaultTheme
    ).also {
        it.register()
    }

    val followSystemDayNightTheme = switch(
        R.string.follow_system_day_night_theme,
        "follow_system_dark_mode",
        true,
        summary = R.string.follow_system_day_night_theme_summary
    )

    val lightModeTheme = themePreference(
        R.string.light_mode_theme,
        "light_mode_theme",
        ThemeMonet.getLight(null),
        enableUiOn = {
            followSystemDayNightTheme.getValue()
        })

    val darkModeTheme = themePreference(
        R.string.dark_mode_theme,
        "dark_mode_theme",
        ThemeMonet.getDark(null),
        enableUiOn = {
            followSystemDayNightTheme.getValue()
        })

    val dayNightModePrefNames = setOf(
        followSystemDayNightTheme.key,
        lightModeTheme.key,
        darkModeTheme.key
    )

    val monetGeneratorPrefNames = setOf(
        monetSeedSource.key,
        monetSeedColor.key,
        monetSchemeStyle.key,
        monetContrast.key,
        monetAmoledBlack.key
    )
}
