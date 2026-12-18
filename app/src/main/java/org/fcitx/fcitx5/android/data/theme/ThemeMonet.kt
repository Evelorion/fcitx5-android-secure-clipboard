/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.theme

import android.os.Build

object ThemeMonet {

    private fun resolveSeed(prefs: ThemePrefs?): Int {
        val source = prefs?.monetSeedSource?.getValue()
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                DynamicColorEngine.SeedSource.SystemWallpaper
            } else {
                DynamicColorEngine.SeedSource.CustomSeed
            }
        return when (source) {
            DynamicColorEngine.SeedSource.SystemWallpaper -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    DynamicColorEngine.resolveSystemWallpaperSeed()
                } else {
                    prefs?.monetSeedColor?.getValue() ?: DynamicColorEngine.DEFAULT_PIXEL_SEED
                }
            }
            DynamicColorEngine.SeedSource.CustomSeed -> {
                prefs?.monetSeedColor?.getValue() ?: DynamicColorEngine.DEFAULT_PIXEL_SEED
            }
        }
    }

    fun getLight(prefs: ThemePrefs? = ThemeManager.prefsOrNull): Theme.Monet {
        val seed = resolveSeed(prefs)
        val style = prefs?.monetSchemeStyle?.getValue() ?: DynamicColorEngine.SchemeStyle.TonalSpot
        val contrast = prefs?.monetContrast?.getValue()?.level ?: 0.0
        return DynamicColorEngine.generateMonetTheme(
            isDark = false,
            seedColor = seed,
            style = style,
            contrastLevel = contrast,
            amoledBlack = false
        )
    }

    fun getDark(prefs: ThemePrefs? = ThemeManager.prefsOrNull): Theme.Monet {
        val seed = resolveSeed(prefs)
        val style = prefs?.monetSchemeStyle?.getValue() ?: DynamicColorEngine.SchemeStyle.TonalSpot
        val contrast = prefs?.monetContrast?.getValue()?.level ?: 0.0
        val amoled = prefs?.monetAmoledBlack?.getValue() ?: false
        return DynamicColorEngine.generateMonetTheme(
            isDark = true,
            seedColor = seed,
            style = style,
            contrastLevel = contrast,
            amoledBlack = amoled
        )
    }
}
