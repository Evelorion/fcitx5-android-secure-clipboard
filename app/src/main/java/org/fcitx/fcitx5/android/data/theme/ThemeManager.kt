/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.theme

import android.content.res.Configuration
import android.os.Build
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.utils.WeakHashSet
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.isDarkMode

object ThemeManager {

    fun interface OnThemeChangeListener {
        fun onThemeChange(theme: Theme)
    }

    val BuiltinThemes = listOf(
        ThemePreset.GboardLight,
        ThemePreset.GboardDark,
        ThemePreset.AMOLEDBlack,
        ThemePreset.SakuraLight,
        ThemePreset.EmeraldDark,
        ThemePreset.NordLight,
        ThemePreset.NordDark,
        ThemePreset.MaterialLight,
        ThemePreset.MaterialDark,
        ThemePreset.PixelLight,
        ThemePreset.PixelDark,
        ThemePreset.DeepBlue,
        ThemePreset.Monokai,
    )

    val DefaultTheme = ThemePreset.GboardDark

    internal var prefsOrNull: ThemePrefs? = null
        private set

    private var monetThemes: List<Theme.Monet> = listOf(
        ThemeMonet.getLight(null),
        ThemeMonet.getDark(null)
    )

    private val customThemes: MutableList<Theme.Custom> = ThemeFilesManager.listThemes()

    fun getTheme(name: String) =
        customThemes.find { it.name == name }
            ?: monetThemes.find { it.name == name }
            ?: BuiltinThemes.find { it.name == name }

    fun getAllThemes() = customThemes + monetThemes + BuiltinThemes

    fun getMonetThemes(): List<Theme.Monet> = monetThemes

    fun refreshMonetThemes() {
        val p = prefsOrNull
        monetThemes = listOf(ThemeMonet.getLight(p), ThemeMonet.getDark(p))
    }

    fun refreshThemes() {
        customThemes.clear()
        customThemes.addAll(ThemeFilesManager.listThemes())
        refreshMonetThemes()
        activeTheme = evaluateActiveTheme()
    }

    private lateinit var _activeTheme: Theme

    var activeTheme: Theme
        get() = _activeTheme
        private set(value) {
            if (this::_activeTheme.isInitialized && _activeTheme == value) return
            _activeTheme = value
            fireChange()
        }

    private var isDarkMode = false

    private val onChangeListeners = WeakHashSet<OnThemeChangeListener>()

    fun addOnChangedListener(listener: OnThemeChangeListener) {
        onChangeListeners.add(listener)
    }

    fun removeOnChangedListener(listener: OnThemeChangeListener) {
        onChangeListeners.remove(listener)
    }

    fun notifyThemePrefsChanged() {
        fireChange()
    }

    private fun fireChange() {
        if (!this::_activeTheme.isInitialized) return
        onChangeListeners.forEach { it.onThemeChange(_activeTheme) }
    }

    val prefs = AppPrefs.getInstance().registerProvider(::ThemePrefs).also {
        prefsOrNull = it
    }

    fun saveTheme(theme: Theme.Custom) {
        ThemeFilesManager.saveThemeFiles(theme)
        customThemes.indexOfFirst { it.name == theme.name }.also {
            if (it >= 0) customThemes[it] = theme else customThemes.add(0, theme)
        }
        if (this::_activeTheme.isInitialized && activeTheme.name == theme.name) {
            activeTheme = theme
        }
    }

    fun deleteTheme(name: String) {
        customThemes.find { it.name == name }?.also {
            ThemeFilesManager.deleteThemeFiles(it)
            customThemes.remove(it)
        }
        if (this::_activeTheme.isInitialized && activeTheme.name == name) {
            activeTheme = evaluateActiveTheme()
        }
    }

    fun setNormalModeTheme(theme: Theme) {
        _activeTheme = theme
        prefs.normalModeTheme.setValue(theme)
    }

    /**
     * Convenience helper to activate Google Dynamic Color (MonetLight + MonetDark following
     * system day/night) in one tap.
     */
    fun activateDynamicColorPair() {
        refreshMonetThemes()
        val light = monetThemes.first { !it.isDark }
        val dark = monetThemes.first { it.isDark }
        prefs.lightModeTheme.setValue(light)
        prefs.darkModeTheme.setValue(dark)
        prefs.normalModeTheme.setValue(if (isDarkMode) dark else light)
        prefs.followSystemDayNightTheme.setValue(true)
        activeTheme = evaluateActiveTheme()
    }

    private fun evaluateActiveTheme(): Theme {
        return if (prefs.followSystemDayNightTheme.getValue()) {
            if (isDarkMode) prefs.darkModeTheme else prefs.lightModeTheme
        } else {
            prefs.normalModeTheme
        }.getValue()
    }

    @Keep
    private val onThemePrefsChange = ManagedPreferenceProvider.OnChangeListener { key ->
        when {
            prefs.monetGeneratorPrefNames.contains(key) -> {
                refreshMonetThemes()
                val evaluated = evaluateActiveTheme()
                if (_activeTheme != evaluated) {
                    activeTheme = evaluated
                } else {
                    fireChange()
                }
            }
            prefs.dayNightModePrefNames.contains(key) -> {
                activeTheme = evaluateActiveTheme()
            }
            else -> {
                fireChange()
            }
        }
    }

    /**
     * One-time visual upgrade migration for users upgrading from v1.0–v1.6 whose
     * SharedPreferences had legacy flat/borderless PixelDark/MaterialLight defaults persisted.
     * Custom user-created themes (`Theme.Custom`) are never overwritten.
     */
    private fun migrateLegacyVisualDefaultsIfNeeded() {
        if (prefs.uiV2MaterialYouMigrated.getValue()) return

        val legacyBuiltinNames = setOf("PixelLight", "PixelDark", "MaterialLight", "MaterialDark")
        val currentNormal = prefs.normalModeTheme.getValue()
        val currentLight = prefs.lightModeTheme.getValue()
        val currentDark = prefs.darkModeTheme.getValue()

        if (currentLight !is Theme.Custom && (currentLight.name in legacyBuiltinNames || currentLight is Theme.Monet)) {
            prefs.lightModeTheme.setValue(monetThemes.first { !it.isDark })
        }
        if (currentDark !is Theme.Custom && (currentDark.name in legacyBuiltinNames || currentDark is Theme.Monet)) {
            prefs.darkModeTheme.setValue(monetThemes.first { it.isDark })
        }
        if (currentNormal !is Theme.Custom && currentNormal.name in legacyBuiltinNames) {
            prefs.normalModeTheme.setValue(monetThemes.first { it.isDark == isDarkMode })
        }
        if (currentNormal !is Theme.Custom && currentLight !is Theme.Custom && currentDark !is Theme.Custom) {
            prefs.keyBorder.setValue(true)
            prefs.keyRadius.setValue(11)
            prefs.keyHorizontalMargin.setValue(3)
            prefs.keyVerticalMargin.setValue(5)
            prefs.keyShadowDepth.setValue(1)
            prefs.punctuationPosition.setValue(ThemePrefs.PunctuationPosition.TopRight)
        }
        prefs.uiV2MaterialYouMigrated.setValue(true)
    }

    fun init(configuration: Configuration) {
        isDarkMode = configuration.isDarkMode()
        prefsOrNull = prefs
        refreshMonetThemes()
        migrateLegacyVisualDefaultsIfNeeded()
        prefs.registerOnChangeListener(onThemePrefsChange)
        _activeTheme = evaluateActiveTheme()
    }

    fun onSystemPlatteChange(newConfig: Configuration) {
        isDarkMode = newConfig.isDarkMode()
        refreshMonetThemes()
        activeTheme = evaluateActiveTheme()
    }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = appContext.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            prefs.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
        }
    }
}
