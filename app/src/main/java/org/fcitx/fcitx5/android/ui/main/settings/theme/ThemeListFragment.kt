/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.Keep
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.DynamicColorEngine
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeFilesManager
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.utils.applyNavBarInsetsBottomPadding
import org.fcitx.fcitx5.android.utils.importErrorDialog
import org.fcitx.fcitx5.android.utils.isDarkMode
import org.fcitx.fcitx5.android.utils.queryFileName
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.styledColor
import java.util.UUID

class ThemeListFragment : Fragment() {

    private lateinit var studioLauncher: ActivityResultLauncher<CustomThemeActivity.LaunchRequest>
    private lateinit var importLauncher: ActivityResultLauncher<String>
    private lateinit var exportLauncher: ActivityResultLauncher<String>

    private lateinit var themeListAdapter: ThemeListAdapter
    private var refreshDynamicPanelUi: (() -> Unit)? = null

    private var followSystemDayNightTheme by ThemeManager.prefs.followSystemDayNightTheme
    private var beingExported: Theme.Custom? = null

    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener {
        lifecycleScope.launch {
            themeListAdapter.replaceAllThemes(ThemeManager.getAllThemes())
            updateSelectedThemes(it)
            refreshDynamicPanelUi?.invoke()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        studioLauncher = registerForActivityResult(CustomThemeActivity.StudioContract()) { result ->
            if (result == null) return@registerForActivityResult
            when (result) {
                is CustomThemeActivity.BackgroundResult.Created -> {
                    val theme = result.theme
                    ThemeManager.saveTheme(theme)
                    themeListAdapter.replaceAllThemes(ThemeManager.getAllThemes())
                    applyCreatedOrSelectedCustomTheme(theme)
                }
                is CustomThemeActivity.BackgroundResult.Deleted -> {
                    val name = result.name
                    ThemeManager.deleteTheme(name)
                    themeListAdapter.replaceAllThemes(ThemeManager.getAllThemes())
                    updateSelectedThemes()
                }
                is CustomThemeActivity.BackgroundResult.Updated -> {
                    val theme = result.theme
                    ThemeManager.saveTheme(theme)
                    themeListAdapter.replaceAllThemes(ThemeManager.getAllThemes())
                    updateSelectedThemes()
                }
            }
        }

        importLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val cr = ctx.contentResolver
                lifecycleScope.withLoadingDialog(ctx) {
                    val name = cr.queryFileName(uri) ?: return@withLoadingDialog
                    val ext = name.substringAfterLast('.')
                    if (ext != "zip") {
                        ctx.importErrorDialog(R.string.exception_theme_filename, ext)
                        return@withLoadingDialog
                    }
                    try {
                        val (_, _, migrated) = withContext(Dispatchers.IO) {
                            val inputStream = cr.openInputStream(uri)!!
                            ThemeFilesManager.importTheme(inputStream).getOrThrow()
                        }
                        ThemeManager.refreshThemes()
                        themeListAdapter.replaceAllThemes(ThemeManager.getAllThemes())
                        updateSelectedThemes()
                        if (migrated) {
                            ctx.toast(R.string.theme_migrated)
                        }
                    } catch (e: Exception) {
                        ctx.importErrorDialog(e)
                    }
                }
            }

        exportLauncher =
            registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri == null) return@registerForActivityResult
                val ctx = requireContext()
                val exported = beingExported ?: return@registerForActivityResult
                beingExported = null
                lifecycleScope.withLoadingDialog(requireContext()) {
                    try {
                        withContext(Dispatchers.IO) {
                            val outputStream = ctx.contentResolver.openOutputStream(uri)!!
                            ThemeFilesManager.exportTheme(exported, outputStream).getOrThrow()
                        }
                    } catch (e: Exception) {
                        ctx.toast(e)
                    }
                }
            }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        themeListAdapter = object : ThemeListAdapter() {
            override fun onAddNewTheme() = addTheme()
            override fun onSelectTheme(theme: Theme) = selectTheme(theme)
            override fun onEditTheme(theme: Theme.Custom) = editTheme(theme)
            override fun onExportTheme(theme: Theme.Custom) = exportTheme(theme)
        }
        ThemeManager.refreshThemes()
        themeListAdapter.setThemes(ThemeManager.getAllThemes())
        updateSelectedThemes()
        ThemeManager.addOnChangedListener(onThemeChangeListener)

        val dynamicCard = buildGoogleDynamicColorCard(ctx)
        val gridView = ResponsiveThemeListView(ctx).apply {
            adapter = themeListAdapter
            isNestedScrollingEnabled = false
        }

        val contentColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(dynamicCard, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                val mH = ctx.dp(14)
                val mV = ctx.dp(10)
                setMargins(mH, mV, mH, ctx.dp(4))
            })
            addView(gridView, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }

        return NestedScrollView(ctx).apply {
            clipToPadding = false
            addView(contentColumn)
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                v.setPadding(0, 0, 0, bottom)
                insets
            }
        }
    }

    private fun buildGoogleDynamicColorCard(ctx: android.content.Context): View {
        val prefs = ThemeManager.prefs
        val onSurface = ctx.styledColor(android.R.attr.textColorPrimary)
        val onSurfaceSub = ctx.styledColor(android.R.attr.textColorSecondary)
        val accent = ctx.styledColor(androidx.appcompat.R.attr.colorPrimary)
        val surfaceContainer = ctx.styledColor(com.google.android.material.R.attr.colorSurfaceContainer)
        val outlineTint = (onSurface and 0x00FFFFFF) or 0x1E000000

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val pad = ctx.dp(14)
            setPadding(pad, ctx.dp(12), pad, ctx.dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dp(18f)
                setColor(surfaceContainer)
                setStroke(ctx.dp(1), outlineTint)
            }
        }

        // Header + 1-tap Activate Google Dynamic Color pill
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = "✨ " + ctx.getString(R.string.google_dynamic_color_title)
                textSize = 15.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(onSurface)
            })
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.google_dynamic_color_subtitle)
                textSize = 12f
                setTextColor(onSurfaceSub)
            })
        }
        val activateChip = Chip(ctx).apply {
            text = ctx.getString(R.string.monet_apply_now)
            isCheckable = true
            setOnClickListener {
                ThemeManager.activateDynamicColorPair()
                updateSelectedThemes()
            }
        }
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(activateChip)
        card.addView(headerRow)

        // Source chips: System Wallpaper vs Custom Seed + AMOLED toggle
        val sourceGroup = ChipGroup(ctx).apply {
            isSingleSelection = false
            setPadding(0, ctx.dp(6), 0, ctx.dp(2))
        }
        val wallpaperChip = Chip(ctx).apply {
            text = ctx.getString(R.string.monet_source_wallpaper)
            isCheckable = true
            visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) View.VISIBLE else View.GONE
            setOnClickListener {
                prefs.monetSeedSource.setValue(DynamicColorEngine.SeedSource.SystemWallpaper)
                ThemeManager.activateDynamicColorPair()
            }
        }
        val customSeedChip = Chip(ctx).apply {
            text = ctx.getString(R.string.monet_source_custom_seed)
            isCheckable = true
            setOnClickListener {
                prefs.monetSeedSource.setValue(DynamicColorEngine.SeedSource.CustomSeed)
                ThemeManager.activateDynamicColorPair()
            }
        }
        val amoledChip = Chip(ctx).apply {
            text = ctx.getString(R.string.monet_amoled_short)
            isCheckable = true
            setOnClickListener {
                prefs.monetAmoledBlack.setValue(isChecked)
                ThemeManager.activateDynamicColorPair()
            }
        }
        sourceGroup.addView(wallpaperChip)
        sourceGroup.addView(customSeedChip)
        sourceGroup.addView(amoledChip)
        card.addView(sourceGroup)

        // Seed color swatches row (12 curated Pixel colors + Custom Picker button)
        val swatchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ctx.dp(4), 0, ctx.dp(4))
        }
        val swatchViews = mutableListOf<Pair<Int, View>>()
        DynamicColorEngine.CuratedSeeds.forEach { preset ->
            val dot = View(ctx).apply {
                setOnClickListener {
                    prefs.monetSeedColor.setValue(preset.color)
                    prefs.monetSeedSource.setValue(DynamicColorEngine.SeedSource.CustomSeed)
                    ThemeManager.activateDynamicColorPair()
                }
            }
            val size = ctx.dp(28)
            swatchRow.addView(dot, LinearLayout.LayoutParams(size, size).apply {
                marginEnd = ctx.dp(8)
            })
            swatchViews.add(preset.color to dot)
        }
        val customPickerBtn = TextView(ctx).apply {
            text = "+"
            textSize = 16f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            setOnClickListener {
                ThemeColorPickerDialog.show(
                    context = ctx,
                    title = ctx.getString(R.string.pick_custom_seed_color),
                    initialColor = prefs.monetSeedColor.getValue(),
                    allowAlpha = false,
                    seedHint = prefs.monetSeedColor.getValue()
                ) { picked ->
                    prefs.monetSeedColor.setValue(picked)
                    prefs.monetSeedSource.setValue(DynamicColorEngine.SeedSource.CustomSeed)
                    ThemeManager.activateDynamicColorPair()
                }
            }
        }
        swatchRow.addView(customPickerBtn, LinearLayout.LayoutParams(ctx.dp(30), ctx.dp(30)))
        val swatchScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(swatchRow)
        }
        card.addView(swatchScroll)

        // 6 Google Material 3 Palette Style chips
        val styleRow = ChipGroup(ctx).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val styleChips = DynamicColorEngine.SchemeStyle.entries.associateWith { style ->
            Chip(ctx).apply {
                text = ctx.getString(style.stringRes)
                isCheckable = true
                setOnClickListener {
                    if (prefs.monetSchemeStyle.getValue() != style) {
                        prefs.monetSchemeStyle.setValue(style)
                        ThemeManager.activateDynamicColorPair()
                    }
                }
            }.also { styleRow.addView(it) }
        }
        val styleScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(styleRow)
        }
        card.addView(styleScroll)

        refreshDynamicPanelUi = {
            val isMonetActive = ThemeManager.activeTheme is Theme.Monet
            activateChip.isChecked = isMonetActive
            activateChip.text = ctx.getString(
                if (isMonetActive) R.string.monet_active_badge else R.string.monet_apply_now
            )
            val src = prefs.monetSeedSource.getValue()
            wallpaperChip.isChecked = src == DynamicColorEngine.SeedSource.SystemWallpaper
            customSeedChip.isChecked = src == DynamicColorEngine.SeedSource.CustomSeed
            amoledChip.isChecked = prefs.monetAmoledBlack.getValue()

            val currentSeed = prefs.monetSeedColor.getValue()
            val customActive = src == DynamicColorEngine.SeedSource.CustomSeed
            swatchViews.forEach { (color, view) ->
                val selected = customActive && color == currentSeed
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke(
                        ctx.dp(if (selected) 3 else 1),
                        if (selected) onSurface else outlineTint
                    )
                }
            }
            customPickerBtn.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                val isCustomNonPreset = customActive && DynamicColorEngine.CuratedSeeds.none { it.color == currentSeed }
                setColor(if (isCustomNonPreset) currentSeed else Color.TRANSPARENT)
                setStroke(ctx.dp(if (isCustomNonPreset) 3 else 1), if (isCustomNonPreset) accent else outlineTint)
            }
            val currentStyle = prefs.monetSchemeStyle.getValue()
            styleChips.forEach { (st, chip) ->
                if (chip.isChecked != (st == currentStyle)) {
                    chip.isChecked = (st == currentStyle)
                }
            }
        }
        refreshDynamicPanelUi?.invoke()
        return card
    }

    private fun updateSelectedThemes(activeTheme: Theme? = null) {
        val active = activeTheme ?: ThemeManager.activeTheme
        var light: Theme? = null
        var dark: Theme? = null
        if (followSystemDayNightTheme) {
            light = ThemeManager.prefs.lightModeTheme.getValue()
            dark = ThemeManager.prefs.darkModeTheme.getValue()
        }
        themeListAdapter.setSelectedThemes(active, light, dark)
    }

    private fun applyCreatedOrSelectedCustomTheme(theme: Theme.Custom) {
        if (followSystemDayNightTheme) {
            if (theme.isDark) {
                ThemeManager.prefs.darkModeTheme.setValue(theme)
            } else {
                ThemeManager.prefs.lightModeTheme.setValue(theme)
            }
            if (resources.configuration.isDarkMode() != theme.isDark) {
                followSystemDayNightTheme = false
                ThemeManager.setNormalModeTheme(theme)
            }
        } else {
            ThemeManager.setNormalModeTheme(theme)
        }
        updateSelectedThemes()
    }

    private fun addTheme() {
        val ctx = requireContext()
        val actions = arrayOf(
            getString(R.string.new_theme_color_studio),
            getString(R.string.choose_image),
            getString(R.string.duplicate_builtin_theme),
            getString(R.string.import_from_file)
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.new_theme)
            .setNegativeButton(android.R.string.cancel, null)
            .setItems(actions) { _, i ->
                when (i) {
                    0 -> {
                        val isDark = resources.configuration.isDarkMode()
                        val seed = ThemeManager.prefs.monetSeedColor.getValue()
                        val style = ThemeManager.prefs.monetSchemeStyle.getValue()
                        val template = DynamicColorEngine.generateCustomFromSeed(
                            name = "Custom-" + UUID.randomUUID().toString().take(6),
                            isDark = isDark,
                            seedColor = seed,
                            style = style
                        )
                        studioLauncher.launch(
                            CustomThemeActivity.LaunchRequest(
                                originTheme = template,
                                isNewTheme = true,
                                pickImageImmediately = false
                            )
                        )
                    }
                    1 -> {
                        studioLauncher.launch(
                            CustomThemeActivity.LaunchRequest(
                                originTheme = null,
                                isNewTheme = true,
                                pickImageImmediately = true
                            )
                        )
                    }
                    2 -> {
                        val allTemplates = ThemeManager.getMonetThemes() + ThemeManager.BuiltinThemes
                        val view = ResponsiveThemeListView(ctx).apply {
                            minimumHeight = Int.MAX_VALUE
                        }
                        val dialog = MaterialAlertDialogBuilder(ctx)
                            .setTitle(getString(R.string.duplicate_builtin_theme).removeSuffix("…"))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setView(view)
                            .create()
                        view.adapter = object : SimpleThemeListAdapter<Theme>(allTemplates) {
                            override fun onClick(theme: Theme) {
                                val derived = when (theme) {
                                    is Theme.Builtin -> theme.deriveCustomNoBackground(
                                        "${theme.name}-${UUID.randomUUID().toString().take(4)}"
                                    )
                                    is Theme.Monet -> theme.toCustom().copy(
                                        name = "${theme.name}-${UUID.randomUUID().toString().take(4)}"
                                    )
                                    is Theme.Custom -> theme.copy(
                                        name = "${theme.name}-${UUID.randomUUID().toString().take(4)}"
                                    )
                                }
                                dialog.dismiss()
                                studioLauncher.launch(
                                    CustomThemeActivity.LaunchRequest(
                                        originTheme = derived,
                                        isNewTheme = true,
                                        pickImageImmediately = false
                                    )
                                )
                            }
                        }
                        dialog.show()
                    }
                    3 -> importLauncher.launch("application/zip")
                }
            }
            .show()
    }

    private fun selectTheme(theme: Theme) {
        if (theme is Theme.Monet) {
            ThemeManager.activateDynamicColorPair()
            updateSelectedThemes()
            return
        }
        if (followSystemDayNightTheme) {
            val ctx = requireContext()
            val options = arrayOf(
                getString(R.string.apply_theme_immediately),
                getString(R.string.set_as_light_mode_theme),
                getString(R.string.set_as_dark_mode_theme)
            )
            MaterialAlertDialogBuilder(ctx)
                .setTitle(theme.name)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> {
                            followSystemDayNightTheme = false
                            ThemeManager.setNormalModeTheme(theme)
                        }
                        1 -> ThemeManager.prefs.lightModeTheme.setValue(theme)
                        2 -> ThemeManager.prefs.darkModeTheme.setValue(theme)
                    }
                    updateSelectedThemes()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        ThemeManager.setNormalModeTheme(theme)
        updateSelectedThemes()
    }

    private fun editTheme(theme: Theme.Custom) {
        studioLauncher.launch(
            CustomThemeActivity.LaunchRequest(
                originTheme = theme,
                isNewTheme = false,
                pickImageImmediately = false
            )
        )
    }

    private fun exportTheme(theme: Theme.Custom) {
        beingExported = theme
        exportLauncher.launch(theme.name + ".zip")
    }

    override fun onDestroy() {
        refreshDynamicPanelUi = null
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        super.onDestroy()
    }
}
