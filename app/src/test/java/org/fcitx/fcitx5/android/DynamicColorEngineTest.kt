/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.data.theme.CustomThemeSerializer
import org.fcitx.fcitx5.android.data.theme.DynamicColorEngine
import org.fcitx.fcitx5.android.data.theme.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicColorEngineTest {

    private fun luminance(argb: Int): Double {
        val r = ((argb shr 16) and 0xFF) / 255.0
        val g = ((argb shr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    @Test
    fun allSixMaterialSchemeStylesGenerateBalancedLightAndDarkHierarchies() {
        for (style in DynamicColorEngine.SchemeStyle.entries) {
            val light = DynamicColorEngine.generateMonetTheme(
                isDark = false,
                seedColor = DynamicColorEngine.DEFAULT_PIXEL_SEED,
                style = style
            )
            val dark = DynamicColorEngine.generateMonetTheme(
                isDark = true,
                seedColor = DynamicColorEngine.DEFAULT_PIXEL_SEED,
                style = style
            )

            assertFalse(light.isDark)
            assertTrue(dark.isDark)
            assertEquals("MonetLight", light.name)
            assertEquals("MonetDark", dark.name)

            // Light mode: letter keys must be brighter than backdrop, and text must be dark
            assertTrue(
                "Light letter keys must be brighter than backdrop for $style",
                luminance(light.keyBackgroundColor) > luminance(light.backgroundColor)
            )
            assertTrue(
                "Light key text must be dark for $style",
                luminance(light.keyTextColor) < 0.25
            )

            // Dark mode: letter keys must be elevated above backdrop, and functional keys recessed
            assertTrue(
                "Dark letter keys must be elevated above backdrop for $style",
                luminance(dark.keyBackgroundColor) > luminance(dark.backgroundColor)
            )
            assertTrue(
                "Dark functional keys must be subtler than letter keys for $style",
                luminance(dark.altKeyBackgroundColor) < luminance(dark.keyBackgroundColor)
            )
            assertTrue(
                "Dark key text must be bright for $style",
                luminance(dark.keyTextColor) > 0.80
            )
        }
    }

    @Test
    fun amoledDarkModeUsesPureBlackBackdropAndCustomThemeSerializesCleanly() {
        val sakuraSeed = 0xFFD84B8A.toInt()
        val amoledDark = DynamicColorEngine.generateMonetTheme(
            isDark = true,
            seedColor = sakuraSeed,
            style = DynamicColorEngine.SchemeStyle.Vibrant,
            contrastLevel = DynamicColorEngine.ContrastMode.Medium.level,
            amoledBlack = true
        )
        assertEquals(0xFF000000.toInt(), amoledDark.backgroundColor)
        assertEquals(0xFF000000.toInt(), amoledDark.keyboardColor)
        assertNotEquals(amoledDark.backgroundColor, amoledDark.keyBackgroundColor)

        val customSolid = DynamicColorEngine.generateCustomFromSeed(
            name = "MySakuraCustom",
            isDark = true,
            seedColor = sakuraSeed,
            style = DynamicColorEngine.SchemeStyle.Expressive,
            amoledBlack = true
        )
        val encoded = Json.encodeToString(CustomThemeSerializer, customSolid)
        val (decoded, migrated) = Json.decodeFromString(
            CustomThemeSerializer.WithMigrationStatus,
            encoded
        )
        assertFalse(migrated)
        assertEquals(customSolid, decoded)

        val fakeBg = Theme.Custom.CustomBackground(
            croppedFilePath = "/tmp/cropped.png",
            srcFilePath = "/tmp/src.png",
            brightness = 68,
            cropRect = null,
            cropRotation = 0
        )
        val customGlass = DynamicColorEngine.generateCustomFromSeed(
            name = "MyGlassCustom",
            isDark = true,
            seedColor = sakuraSeed,
            existingBackground = fakeBg
        )
        // Translucent alpha on glass keys (< 255)
        val keyAlpha = (customGlass.keyBackgroundColor ushr 24) and 0xFF
        assertTrue("Expected translucent key alpha on background theme, got $keyAlpha", keyAlpha in 100..230)
    }
}
