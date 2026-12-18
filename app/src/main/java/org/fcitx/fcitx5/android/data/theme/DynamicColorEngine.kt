/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.theme

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.annotation.ColorInt
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.QuantizerCelebi
import com.google.android.material.color.utilities.SchemeExpressive
import com.google.android.material.color.utilities.SchemeFidelity
import com.google.android.material.color.utilities.SchemeMonochrome
import com.google.android.material.color.utilities.SchemeNeutral
import com.google.android.material.color.utilities.SchemeTonalSpot
import com.google.android.material.color.utilities.SchemeVibrant
import com.google.android.material.color.utilities.Score
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceEnum
import org.fcitx.fcitx5.android.utils.alpha
import org.fcitx.fcitx5.android.utils.appContext
import kotlin.math.max
import kotlin.math.min

/**
 * Official Google Material 3 HCT / CAM16 Dynamic Color generator for both system wallpaper
 * Monet and arbitrary user-chosen seed colors, tuned specifically for Gboard Material You
 * keyboard surface hierarchy.
 */
@SuppressLint("RestrictedApi")
object DynamicColorEngine {

    const val DEFAULT_PIXEL_SEED: Int = 0xFF1B6EF3.toInt()

    data class SeedPreset(
        val nameRes: Int,
        @ColorInt val color: Int
    )

    val CuratedSeeds: List<SeedPreset> = listOf(
        SeedPreset(R.string.seed_pixel_blue, 0xFF1B6EF3.toInt()),
        SeedPreset(R.string.seed_sage_green, 0xFF1E8E5A.toInt()),
        SeedPreset(R.string.seed_lavender_violet, 0xFF6750A4.toInt()),
        SeedPreset(R.string.seed_sakura_pink, 0xFFD84B8A.toInt()),
        SeedPreset(R.string.seed_ocean_teal, 0xFF00798C.toInt()),
        SeedPreset(R.string.seed_sunset_amber, 0xFFD97706.toInt()),
        SeedPreset(R.string.seed_coral_rose, 0xFFE11D48.toInt()),
        SeedPreset(R.string.seed_royal_indigo, 0xFF4338CA.toInt()),
        SeedPreset(R.string.seed_mint_cyan, 0xFF0D9488.toInt()),
        SeedPreset(R.string.seed_terracotta, 0xFFC2410C.toInt()),
        SeedPreset(R.string.seed_berry_plum, 0xFF9333EA.toInt()),
        SeedPreset(R.string.seed_slate_titanium, 0xFF475569.toInt()),
    )

    enum class SeedSource(override val stringRes: Int) : ManagedPreferenceEnum {
        SystemWallpaper(R.string.monet_source_wallpaper),
        CustomSeed(R.string.monet_source_custom_seed);
    }

    enum class SchemeStyle(override val stringRes: Int) : ManagedPreferenceEnum {
        TonalSpot(R.string.monet_style_tonal_spot),
        Vibrant(R.string.monet_style_vibrant),
        Expressive(R.string.monet_style_expressive),
        Neutral(R.string.monet_style_neutral),
        Monochrome(R.string.monet_style_monochrome),
        Fidelity(R.string.monet_style_fidelity);
    }

    enum class ContrastMode(override val stringRes: Int, val level: Double) : ManagedPreferenceEnum {
        Soft(R.string.monet_contrast_soft, -0.25),
        Standard(R.string.monet_contrast_standard, 0.0),
        Medium(R.string.monet_contrast_medium, 0.45),
        High(R.string.monet_contrast_high, 0.85);
    }

    @ColorInt
    fun resolveSystemWallpaperSeed(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                appContext.getColor(android.R.color.system_primary_light)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.getColor(android.R.color.system_accent1_600)
            } else {
                DEFAULT_PIXEL_SEED
            }
        } catch (_: Throwable) {
            DEFAULT_PIXEL_SEED
        }
    }

    /**
     * Extract the most Material-You-suitable dominant color from a [Bitmap] using Google's
     * Celebi quantizer + Material color scoring algorithm.
     */
    @ColorInt
    fun extractSeedFromBitmap(bitmap: Bitmap): Int {
        return try {
            val maxDim = 96
            val scale = min(1f, maxDim.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1))
            val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = if (w == bitmap.width && h == bitmap.height) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, w, h, true)
            }
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            if (scaled !== bitmap) {
                scaled.recycle()
            }
            val quantized = QuantizerCelebi.quantize(pixels, 64)
            val scored = Score.score(quantized)
            scored.firstOrNull() ?: DEFAULT_PIXEL_SEED
        } catch (_: Throwable) {
            DEFAULT_PIXEL_SEED
        }
    }

    fun buildDynamicScheme(
        @ColorInt seedColor: Int,
        isDark: Boolean,
        style: SchemeStyle = SchemeStyle.TonalSpot,
        contrastLevel: Double = 0.0
    ): DynamicScheme {
        val hct = Hct.fromInt(seedColor or -0x1000000)
        return when (style) {
            SchemeStyle.TonalSpot -> SchemeTonalSpot(hct, isDark, contrastLevel)
            SchemeStyle.Vibrant -> SchemeVibrant(hct, isDark, contrastLevel)
            SchemeStyle.Expressive -> SchemeExpressive(hct, isDark, contrastLevel)
            SchemeStyle.Neutral -> SchemeNeutral(hct, isDark, contrastLevel)
            SchemeStyle.Monochrome -> SchemeMonochrome(hct, isDark, contrastLevel)
            SchemeStyle.Fidelity -> SchemeFidelity(hct, isDark, contrastLevel)
        }
    }

    /**
     * Returns 16 harmonious swatches from the given [seedColor] across primary, secondary,
     * tertiary, and neutral tonal palettes for quick color picking in the Theme Studio.
     */
    fun generateQuickSwatches(@ColorInt seedColor: Int, style: SchemeStyle = SchemeStyle.TonalSpot): IntArray {
        val scheme = buildDynamicScheme(seedColor, isDark = false, style = style)
        return intArrayOf(
            scheme.primaryPalette.tone(40),
            scheme.primaryPalette.tone(60),
            scheme.primaryPalette.tone(80),
            scheme.primaryPalette.tone(92),
            scheme.secondaryPalette.tone(30),
            scheme.secondaryPalette.tone(60),
            scheme.secondaryPalette.tone(86),
            scheme.secondaryPalette.tone(94),
            scheme.tertiaryPalette.tone(40),
            scheme.tertiaryPalette.tone(80),
            scheme.neutralPalette.tone(100),
            scheme.neutralPalette.tone(93),
            scheme.neutralPalette.tone(24),
            scheme.neutralPalette.tone(16),
            scheme.neutralPalette.tone(10),
            Color.BLACK
        )
    }

    /**
     * Generates a complete Gboard Material You [Theme.Monet] from [seedColor] + [style] +
     * [contrastLevel] + [amoledBlack] with authentic M3 surface container layering.
     */
    fun generateMonetTheme(
        isDark: Boolean,
        @ColorInt seedColor: Int,
        style: SchemeStyle = SchemeStyle.TonalSpot,
        contrastLevel: Double = 0.0,
        amoledBlack: Boolean = false
    ): Theme.Monet {
        val scheme = buildDynamicScheme(seedColor, isDark, style, contrastLevel)
        val cShift = (contrastLevel * 5.0).toInt()

        return if (!isDark) {
            val bgTone = (93 - cShift).coerceIn(88, 96)
            val altKeyTone = (87 - cShift).coerceIn(78, 91)
            val primaryTone = (40 - cShift).coerceIn(26, 46)
            val activePillTone = (89 - cShift).coerceIn(80, 93)

            val backdrop = scheme.neutralVariantPalette.tone(bgTone)
            val letterKey = scheme.neutralPalette.tone(100) // crisp elevated white card
            val keyText = scheme.neutralPalette.tone(11)
            val altKeyBg = scheme.secondaryPalette.tone(altKeyTone)
            val altKeyFg = scheme.secondaryPalette.tone(18)
            val accentBg = scheme.primaryPalette.tone(primaryTone)
            val accentFg = scheme.primaryPalette.tone(100)
            val commentFg = scheme.neutralVariantPalette.tone(40)
            val shadow = scheme.neutralVariantPalette.tone(62).alpha(0.32f)
            val popupBg = scheme.neutralPalette.tone(100)
            val activeBg = scheme.primaryPalette.tone(activePillTone)
            val activeFg = scheme.primaryPalette.tone(14)

            Theme.Monet(
                name = "MonetLight",
                isDark = false,
                backgroundColor = backdrop,
                barColor = backdrop,
                keyboardColor = backdrop,
                keyBackgroundColor = letterKey,
                keyTextColor = keyText,
                candidateTextColor = keyText,
                candidateLabelColor = accentBg,
                candidateCommentColor = commentFg,
                altKeyBackgroundColor = altKeyBg,
                altKeyTextColor = altKeyFg,
                accentKeyBackgroundColor = accentBg,
                accentKeyTextColor = accentFg,
                keyPressHighlightColor = accentBg.alpha(0.16f),
                keyShadowColor = shadow,
                popupBackgroundColor = popupBg,
                popupTextColor = keyText,
                spaceBarColor = letterKey,
                dividerColor = keyText.alpha(0.08f),
                clipboardEntryColor = letterKey,
                genericActiveBackgroundColor = activeBg,
                genericActiveForegroundColor = activeFg
            )
        } else {
            val backdrop = if (amoledBlack) {
                Color.BLACK
            } else {
                scheme.neutralVariantPalette.tone((10 - cShift / 2).coerceIn(6, 13))
            }
            val letterKeyTone = if (amoledBlack) {
                (19 + cShift).coerceIn(16, 28)
            } else {
                (22 + cShift).coerceIn(19, 30)
            }
            // Functional keys in Gboard Dark are slightly deeper/recessed tonal cards, NEVER brighter than letter keys
            val altKeyTone = if (amoledBlack) {
                (12 + cShift / 2).coerceIn(10, 18)
            } else {
                (15 + cShift / 2).coerceIn(12, 20)
            }
            val primaryTone = (80 + cShift).coerceIn(74, 90)
            val onPrimaryTone = (18 - cShift).coerceIn(8, 24)
            val activePillTone = (29 + cShift).coerceIn(24, 38)

            val letterKey = scheme.neutralVariantPalette.tone(letterKeyTone)
            val keyText = scheme.neutralPalette.tone(94)
            val altKeyBg = scheme.secondaryPalette.tone(altKeyTone)
            val altKeyFg = scheme.secondaryPalette.tone(86)
            val accentBg = scheme.primaryPalette.tone(primaryTone)
            val accentFg = scheme.primaryPalette.tone(onPrimaryTone)
            val commentFg = scheme.neutralVariantPalette.tone(72)
            val shadow = Color.BLACK.alpha(if (amoledBlack) 0.72f else 0.45f)
            val popupBg = scheme.neutralVariantPalette.tone((letterKeyTone + 8).coerceAtMost(36))
            val activeBg = scheme.secondaryPalette.tone(activePillTone)
            val activeFg = scheme.secondaryPalette.tone(93)

            Theme.Monet(
                name = "MonetDark",
                isDark = true,
                backgroundColor = backdrop,
                barColor = backdrop,
                keyboardColor = backdrop,
                keyBackgroundColor = letterKey,
                keyTextColor = keyText,
                candidateTextColor = keyText,
                candidateLabelColor = accentBg,
                candidateCommentColor = commentFg,
                altKeyBackgroundColor = altKeyBg,
                altKeyTextColor = altKeyFg,
                accentKeyBackgroundColor = accentBg,
                accentKeyTextColor = accentFg,
                keyPressHighlightColor = accentBg.alpha(0.24f),
                keyShadowColor = shadow,
                popupBackgroundColor = popupBg,
                popupTextColor = keyText,
                spaceBarColor = letterKey,
                dividerColor = keyText.alpha(0.10f),
                clipboardEntryColor = letterKey,
                genericActiveBackgroundColor = activeBg,
                genericActiveForegroundColor = activeFg
            )
        }
    }

    /**
     * Generates a [Theme.Custom] directly from a Material You seed color so users can one-click
     * generate a dynamic palette in the Theme Studio and tweak individual colors on top of it.
     */
    fun generateCustomFromSeed(
        name: String,
        isDark: Boolean,
        @ColorInt seedColor: Int,
        style: SchemeStyle = SchemeStyle.TonalSpot,
        contrastLevel: Double = 0.0,
        amoledBlack: Boolean = false,
        existingBackground: Theme.Custom.CustomBackground? = null
    ): Theme.Custom {
        val monet = generateMonetTheme(isDark, seedColor, style, contrastLevel, amoledBlack)
        return Theme.Custom(
            name = name,
            isDark = isDark,
            backgroundImage = existingBackground,
            backgroundColor = monet.backgroundColor,
            barColor = monet.barColor,
            keyboardColor = if (existingBackground != null) Color.TRANSPARENT else monet.keyboardColor,
            keyBackgroundColor = if (existingBackground != null) {
                monet.keyBackgroundColor.alpha(if (isDark) 0.72f else 0.82f)
            } else {
                monet.keyBackgroundColor
            },
            keyTextColor = monet.keyTextColor,
            candidateTextColor = monet.candidateTextColor,
            candidateLabelColor = monet.candidateLabelColor,
            candidateCommentColor = monet.candidateCommentColor,
            altKeyBackgroundColor = if (existingBackground != null) {
                monet.altKeyBackgroundColor.alpha(if (isDark) 0.62f else 0.72f)
            } else {
                monet.altKeyBackgroundColor
            },
            altKeyTextColor = monet.altKeyTextColor,
            accentKeyBackgroundColor = monet.accentKeyBackgroundColor,
            accentKeyTextColor = monet.accentKeyTextColor,
            keyPressHighlightColor = monet.keyPressHighlightColor,
            keyShadowColor = if (existingBackground != null) Color.TRANSPARENT else monet.keyShadowColor,
            popupBackgroundColor = monet.popupBackgroundColor,
            popupTextColor = monet.popupTextColor,
            spaceBarColor = if (existingBackground != null) {
                monet.spaceBarColor.alpha(if (isDark) 0.72f else 0.82f)
            } else {
                monet.spaceBarColor
            },
            dividerColor = monet.dividerColor,
            clipboardEntryColor = monet.clipboardEntryColor,
            genericActiveBackgroundColor = monet.genericActiveBackgroundColor,
            genericActiveForegroundColor = monet.genericActiveForegroundColor
        )
    }
}
