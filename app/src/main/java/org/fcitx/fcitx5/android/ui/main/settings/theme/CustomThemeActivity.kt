/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.DynamicColorEngine
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeFilesManager
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.common.withLoadingDialog
import org.fcitx.fcitx5.android.ui.main.CropImageActivity.CropContract
import org.fcitx.fcitx5.android.ui.main.CropImageActivity.CropOption
import org.fcitx.fcitx5.android.ui.main.CropImageActivity.CropResult
import org.fcitx.fcitx5.android.utils.DarkenColorFilter
import org.fcitx.fcitx5.android.utils.isDarkMode
import org.fcitx.fcitx5.android.utils.item
import org.fcitx.fcitx5.android.utils.parcelable
import org.fcitx.fcitx5.android.utils.toast
import splitties.dimensions.dp
import splitties.resources.color
import org.fcitx.fcitx5.android.utils.styledColor
import splitties.resources.styledDrawable
import splitties.views.backgroundColor
import splitties.views.bottomPadding
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.topPadding
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

class CustomThemeActivity : AppCompatActivity() {

    sealed interface BackgroundResult : Parcelable {
        @Parcelize
        data class Updated(val theme: Theme.Custom) : BackgroundResult

        @Parcelize
        data class Created(val theme: Theme.Custom) : BackgroundResult

        @Parcelize
        data class Deleted(val name: String) : BackgroundResult
    }

    @Parcelize
    data class LaunchRequest(
        val originTheme: Theme.Custom?,
        val isNewTheme: Boolean = originTheme == null,
        val pickImageImmediately: Boolean = originTheme == null
    ) : Parcelable

    class StudioContract : ActivityResultContract<LaunchRequest, BackgroundResult?>() {
        override fun createIntent(context: Context, input: LaunchRequest): Intent =
            Intent(context, CustomThemeActivity::class.java).apply {
                putExtra(ORIGIN_THEME, input.originTheme)
                putExtra(EXTRA_IS_NEW_THEME, input.isNewTheme)
                putExtra(EXTRA_PICK_IMAGE_IMMEDIATELY, input.pickImageImmediately)
            }

        override fun parseResult(resultCode: Int, intent: Intent?): BackgroundResult? =
            intent?.parcelable(RESULT)
    }

    /** Kept for backward compatibility with any external caller. */
    class Contract : ActivityResultContract<Theme.Custom?, BackgroundResult?>() {
        override fun createIntent(context: Context, input: Theme.Custom?): Intent =
            Intent(context, CustomThemeActivity::class.java).apply {
                putExtra(ORIGIN_THEME, input)
                putExtra(EXTRA_IS_NEW_THEME, input == null)
                putExtra(EXTRA_PICK_IMAGE_IMMEDIATELY, input == null)
            }

        override fun parseResult(resultCode: Int, intent: Intent?): BackgroundResult? =
            intent?.parcelable(RESULT)
    }

    private data class GeometrySnapshot(
        val shapeStyle: ThemePrefs.KeyShapeStyle,
        val keyBorder: Boolean,
        val keyRadius: Int,
        val keyShadowDepth: Int,
        val keyStrokeWidth: Int,
        val keyHorizontalMargin: Int,
        val keyVerticalMargin: Int,
        val keyFontWeight: ThemePrefs.KeyFontWeight,
        val keyTextSizeScale: Int
    ) {
        companion object {
            fun capture(p: ThemePrefs) = GeometrySnapshot(
                shapeStyle = p.keyShapeStyle.getValue(),
                keyBorder = p.keyBorder.getValue(),
                keyRadius = p.keyRadius.getValue(),
                keyShadowDepth = p.keyShadowDepth.getValue(),
                keyStrokeWidth = p.keyStrokeWidth.getValue(),
                keyHorizontalMargin = p.keyHorizontalMargin.getValue(),
                keyVerticalMargin = p.keyVerticalMargin.getValue(),
                keyFontWeight = p.keyFontWeight.getValue(),
                keyTextSizeScale = p.keyTextSizeScale.getValue()
            )
        }

        fun restore(p: ThemePrefs) {
            p.keyShapeStyle.setValue(shapeStyle)
            p.keyBorder.setValue(keyBorder)
            p.keyRadius.setValue(keyRadius)
            p.keyShadowDepth.setValue(keyShadowDepth)
            p.keyStrokeWidth.setValue(keyStrokeWidth)
            p.keyHorizontalMargin.setValue(keyHorizontalMargin)
            p.keyVerticalMargin.setValue(keyVerticalMargin)
            p.keyFontWeight.setValue(keyFontWeight)
            p.keyTextSizeScale.setValue(keyTextSizeScale)
        }
    }

    private class BackgroundStates {
        var hasPendingNewImage: Boolean = false
        var srcImageExtension: String? = null
        var srcImageBuffer: ByteArray? = null
        var cropRect: Rect? = null
        var cropRotation: Int = 0
        var croppedBitmap: Bitmap? = null
        var filteredDrawable: BitmapDrawable? = null
        var srcImageFile: File? = null
        var croppedImageFile: File? = null
        var brightness: Int = 72
    }

    private val backgroundStates = BackgroundStates()
    private lateinit var cropLauncher: ActivityResultLauncher<CropOption>
    private lateinit var geometrySnapshot: GeometrySnapshot

    private var newCreated = true
    private var pickImageImmediately = false
    private var currentSeedColor: Int = DynamicColorEngine.DEFAULT_PIXEL_SEED
    private var currentSchemeStyle: DynamicColorEngine.SchemeStyle = DynamicColorEngine.SchemeStyle.TonalSpot
    private var currentAmoledMode: Boolean = false

    private lateinit var theme: Theme.Custom
    private lateinit var previewUi: KeyboardPreviewUi
    private lateinit var previewCard: ScaledKeyboardPreviewCard
    private var nameInput: EditText? = null

    private val colorSlotRefreshers = mutableListOf<() -> Unit>()
    private var refreshBackgroundSectionUi: (() -> Unit)? = null

    private val toolbar by lazy {
        view(::Toolbar) {
            backgroundColor = styledColor(com.google.android.material.R.attr.colorSurface)
            elevation = 0f
        }
    }

    private data class ColorSlot(
        @StringRes val labelRes: Int,
        val getter: (Theme.Custom) -> Int,
        val updater: (Theme.Custom, Int) -> Theme.Custom
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        geometrySnapshot = GeometrySnapshot.capture(ThemeManager.prefs)
        currentSeedColor = ThemeManager.prefs.monetSeedColor.getValue()
        currentSchemeStyle = ThemeManager.prefs.monetSchemeStyle.getValue()
        currentAmoledMode = ThemeManager.prefs.monetAmoledBlack.getValue()

        val originTheme = intent?.parcelable<Theme.Custom>(ORIGIN_THEME)
        newCreated = intent?.getBooleanExtra(EXTRA_IS_NEW_THEME, originTheme == null) ?: (originTheme == null)
        pickImageImmediately = intent?.getBooleanExtra(EXTRA_PICK_IMAGE_IMMEDIATELY, originTheme == null) ?: false

        if (originTheme != null) {
            theme = originTheme
            originTheme.backgroundImage?.let { bg ->
                backgroundStates.apply {
                    croppedImageFile = File(bg.croppedFilePath)
                    srcImageFile = File(bg.srcFilePath)
                    cropRect = bg.cropRect
                    cropRotation = bg.cropRotation
                    brightness = bg.brightness
                    if (croppedImageFile!!.exists()) {
                        croppedBitmap = BitmapFactory.decodeFile(bg.croppedFilePath)
                        croppedBitmap?.let { bmp ->
                            filteredDrawable = BitmapDrawable(resources, bmp).apply {
                                colorFilter = DarkenColorFilter(100 - brightness)
                            }
                        }
                    }
                }
            }
        } else {
            val (n, c, s) = ThemeFilesManager.newCustomBackgroundImages()
            backgroundStates.apply {
                croppedImageFile = c
                srcImageFile = s
                brightness = 70
            }
            theme = if (pickImageImmediately) {
                ThemePreset.TransparentDark.deriveCustomBackground(n, c.path, s.path)
            } else {
                DynamicColorEngine.generateCustomFromSeed(
                    name = "Custom-${UUID.randomUUID().toString().take(6)}",
                    isDark = resources.configuration.isDarkMode(),
                    seedColor = currentSeedColor,
                    style = currentSchemeStyle
                )
            }
        }

        cropLauncher = registerForActivityResult(CropContract()) { result ->
            when (result) {
                CropResult.Fail -> {
                    if (newCreated && pickImageImmediately && backgroundStates.croppedBitmap == null) {
                        cancel()
                    }
                }
                is CropResult.Success -> {
                    ensureBackgroundFilesAllocated()
                    val ext = MimeTypeMap.getSingleton()
                        .getExtensionFromMimeType(contentResolver.getType(result.srcUri))
                    val bytes = contentResolver.openInputStream(result.srcUri)?.use { it.readBytes() }
                    if (bytes != null) {
                        backgroundStates.hasPendingNewImage = true
                        backgroundStates.srcImageExtension = ext
                        backgroundStates.srcImageBuffer = bytes
                    }
                    backgroundStates.cropRect = result.rect
                    backgroundStates.cropRotation = result.rotation
                    backgroundStates.croppedBitmap = result.bitmap
                    backgroundStates.filteredDrawable = BitmapDrawable(resources, result.bitmap).apply {
                        colorFilter = DarkenColorFilter(100 - backgroundStates.brightness)
                    }
                    val cFile = backgroundStates.croppedImageFile!!
                    val sFile = backgroundStates.srcImageFile!!
                    theme = theme.copy(
                        backgroundImage = Theme.Custom.CustomBackground(
                            croppedFilePath = cFile.path,
                            srcFilePath = sFile.path,
                            brightness = backgroundStates.brightness,
                            cropRect = result.rect,
                            cropRotation = result.rotation
                        ),
                        keyboardColor = Color.TRANSPARENT,
                        keyShadowColor = Color.TRANSPARENT
                    )
                    // Ensure keys have pleasant frosted translucency if currently 100% opaque
                    if (Color.alpha(theme.keyBackgroundColor) >= 250) {
                        applyThemeKeyAlphaPercent(76)
                    }
                    refreshAllStudioUi()
                }
            }
        }

        val surfaceColor = styledColor(com.google.android.material.R.attr.colorSurface)
        previewUi = KeyboardPreviewUi(this, theme)
        backgroundStates.filteredDrawable?.let { previewUi.setBackground(it) }
        previewCard = ScaledKeyboardPreviewCard(this, previewUi, scaleFactor = 0.58f)

        val studioScroll = buildStudioScrollContent()

        val rootUi = constraintLayout {
            backgroundColor = surfaceColor
            add(toolbar, lParams(matchParent, wrapContent) {
                topOfParent()
                centerHorizontally()
            })
            add(previewCard, lParams(wrapContent, wrapContent) {
                below(toolbar, dp(4))
                centerHorizontally()
            })
            add(studioScroll, lParams(matchParent, 0) {
                below(previewCard, dp(8))
                centerHorizontally()
                bottomOfParent()
            })
        }

        enableEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(rootUi) { _, windowInsets ->
            val statusBars = windowInsets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = windowInsets.getInsets(WindowInsetsCompat.Type.navigationBars())
            rootUi.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = navBars.left
                rightMargin = navBars.right
            }
            toolbar.topPadding = statusBars.top
            studioScroll.bottomPadding = navBars.bottom + dp(20)
            windowInsets
        }

        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.theme_studio_title)
        setContentView(rootUi)

        if (newCreated && pickImageImmediately) {
            previewUi.onSizeMeasured = { w, h ->
                previewUi.onSizeMeasured = null
                cropLauncher.launch(CropOption.New(w, h))
            }
        }

        onBackPressedDispatcher.addCallback {
            cancel()
        }
    }

    private fun ensureBackgroundFilesAllocated() {
        if (backgroundStates.croppedImageFile == null || backgroundStates.srcImageFile == null) {
            val (_, c, s) = ThemeFilesManager.newCustomBackgroundImages()
            backgroundStates.croppedImageFile = c
            backgroundStates.srcImageFile = s
        }
    }

    private fun applyThemeKeyAlphaPercent(percent: Int) {
        val alpha = (percent.coerceIn(15, 100) * 255f / 100f).roundToInt().coerceIn(25, 255)
        fun Int.withAlpha(a: Int) = (this and 0x00FFFFFF) or (a shl 24)
        val altAlpha = (alpha * 0.85f).roundToInt().coerceIn(20, 255)
        theme = theme.copy(
            keyBackgroundColor = theme.keyBackgroundColor.withAlpha(alpha),
            altKeyBackgroundColor = theme.altKeyBackgroundColor.withAlpha(altAlpha),
            spaceBarColor = theme.spaceBarColor.withAlpha(alpha)
        )
    }

    private fun refreshPreview() {
        val drawable = if (theme.backgroundImage != null) backgroundStates.filteredDrawable else null
        if (drawable != null) {
            drawable.colorFilter = DarkenColorFilter(100 - backgroundStates.brightness)
        }
        previewUi.setTheme(theme, drawable)
        previewCard.requestLayout()
    }

    private fun refreshAllStudioUi() {
        refreshPreview()
        refreshBackgroundSectionUi?.invoke()
        colorSlotRefreshers.forEach { it.invoke() }
    }

    @SuppressLint("SetTextI18n")
    private fun buildStudioScrollContent(): ScrollView {
        val onSurface = styledColor(android.R.attr.textColorPrimary)
        val onSurfaceSub = styledColor(android.R.attr.textColorSecondary)
        val cardSurface = styledColor(com.google.android.material.R.attr.colorSurfaceContainerLow)
        val outlineTint = (onSurface and 0x00FFFFFF) or 0x1E000000

        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        val wc = ViewGroup.LayoutParams.WRAP_CONTENT

        fun makeCard(titleText: String, subtitleText: String? = null): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val p = dp(16)
                setPadding(p, dp(14), p, dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(18f)
                    setColor(cardSurface)
                    setStroke(dp(1), outlineTint)
                }
                addView(TextView(context).apply {
                    text = titleText
                    textSize = 15.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(onSurface)
                })
                if (subtitleText != null) {
                    addView(TextView(context).apply {
                        text = subtitleText
                        textSize = 12f
                        setTextColor(onSurfaceSub)
                        setPadding(0, dp(2), 0, dp(8))
                    })
                }
            }
        }

        fun makeSliderControl(
            label: String,
            minVal: Int,
            maxVal: Int,
            initialVal: Int,
            unit: String,
            onChanged: (Int) -> Unit
        ): Pair<LinearLayout, (Int) -> Unit> {
            val valTv = TextView(this).apply {
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(onSurfaceSub)
                text = "$initialVal$unit"
            }
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(context).apply {
                    text = label
                    textSize = 13.5f
                    setTextColor(onSurface)
                }, LinearLayout.LayoutParams(0, wc, 1f))
                addView(valTv)
            }
            var guard = false
            val bar = SeekBar(this).apply {
                max = maxVal - minVal
                progress = (initialVal - minVal).coerceIn(0, maxVal - minVal)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val actual = minVal + progress
                        valTv.text = "$actual$unit"
                        if (fromUser && !guard) {
                            onChanged(actual)
                        }
                    }
                })
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(4))
                addView(topRow)
                addView(bar)
            }
            val setter: (Int) -> Unit = { v ->
                guard = true
                val clamped = v.coerceIn(minVal, maxVal)
                bar.progress = clamped - minVal
                valTv.text = "$clamped$unit"
                guard = false
            }
            return box to setter
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val hPad = dp(14)
            setPadding(hPad, dp(4), hPad, dp(24))
        }
        fun addCardToColumn(card: View) {
            column.addView(card, LinearLayout.LayoutParams(mp, wc).apply {
                bottomMargin = dp(12)
            })
        }

        // ==================== CARD 1: Theme Identity & Google Dynamic Color Generator ====================
        val generatorCard = makeCard(
            "✨ " + getString(R.string.studio_section_dynamic_generator),
            getString(R.string.studio_section_dynamic_generator_desc)
        )

        if (newCreated) {
            val edit = EditText(this).apply {
                setSingleLine()
                hint = getString(R.string.theme_name_hint)
                setText(theme.name)
                textSize = 14.5f
            }
            nameInput = edit
            generatorCard.addView(edit, LinearLayout.LayoutParams(mp, wc).apply {
                bottomMargin = dp(6)
            })
        }

        val darkRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        val darkSwitch = SwitchCompat(this).apply {
            isChecked = theme.isDark
        }
        darkRow.addView(TextView(this).apply {
            text = getString(R.string.studio_dark_mode_base)
            textSize = 14f
            setTextColor(onSurface)
        }, LinearLayout.LayoutParams(0, wc, 1f))
        darkRow.addView(darkSwitch)
        generatorCard.addView(darkRow)

        fun applyGeneratedPalette(@ColorInt seed: Int) {
            currentSeedColor = seed
            theme = DynamicColorEngine.generateCustomFromSeed(
                name = theme.name,
                isDark = darkSwitch.isChecked,
                seedColor = seed,
                style = currentSchemeStyle,
                amoledBlack = currentAmoledMode,
                existingBackground = theme.backgroundImage
            )
            refreshAllStudioUi()
        }

        darkSwitch.setOnCheckedChangeListener { _, isDark ->
            theme = theme.copy(isDark = isDark)
            applyGeneratedPalette(currentSeedColor)
        }

        // Extract from wallpaper button (shown when background image exists)
        val extractFromPhotoBtn = MaterialButton(this).apply {
            text = "✨ " + getString(R.string.extract_seed_from_image)
            isAllCaps = false
            setOnClickListener {
                val bmp = backgroundStates.croppedBitmap
                if (bmp != null) {
                    val extracted = DynamicColorEngine.extractSeedFromBitmap(bmp)
                    applyGeneratedPalette(extracted)
                }
            }
        }
        generatorCard.addView(extractFromPhotoBtn, LinearLayout.LayoutParams(mp, wc).apply {
            bottomMargin = dp(6)
        })

        // 12 Pixel seed dots + custom picker
        val seedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(6))
        }
        DynamicColorEngine.CuratedSeeds.forEach { preset ->
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(preset.color)
                    setStroke(dp(1), outlineTint)
                }
                setOnClickListener {
                    applyGeneratedPalette(preset.color)
                }
            }
            seedRow.addView(dot, LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginEnd = dp(8)
            })
        }
        val customSeedBtn = TextView(this).apply {
            text = "+"
            gravity = Gravity.CENTER
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), outlineTint)
            }
            setOnClickListener {
                ThemeColorPickerDialog.show(
                    context = this@CustomThemeActivity,
                    title = getString(R.string.pick_custom_seed_color),
                    initialColor = currentSeedColor,
                    allowAlpha = false,
                    seedHint = currentSeedColor
                ) { picked ->
                    applyGeneratedPalette(picked)
                }
            }
        }
        seedRow.addView(customSeedBtn, LinearLayout.LayoutParams(dp(30), dp(30)))
        generatorCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(seedRow)
        })

        // 6 Google M3 Scheme Style chips + AMOLED chip
        val styleChipsGroup = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        DynamicColorEngine.SchemeStyle.entries.forEach { style ->
            val chip = Chip(this).apply {
                text = getString(style.stringRes)
                isCheckable = true
                isChecked = style == currentSchemeStyle
                setOnClickListener {
                    currentSchemeStyle = style
                    applyGeneratedPalette(currentSeedColor)
                }
            }
            styleChipsGroup.addView(chip)
        }
        generatorCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(styleChipsGroup)
        })

        val amoledChip = Chip(this).apply {
            text = getString(R.string.monet_amoled_black)
            isCheckable = true
            isChecked = currentAmoledMode
            setOnClickListener {
                currentAmoledMode = isChecked
                if (isChecked && !darkSwitch.isChecked) {
                    darkSwitch.isChecked = true
                } else {
                    applyGeneratedPalette(currentSeedColor)
                }
            }
        }
        generatorCard.addView(amoledChip)
        addCardToColumn(generatorCard)

        // ==================== CARD 2: Wallpaper Image & Glass Translucency ====================
        val bgCard = makeCard(
            "🖼️ " + getString(R.string.studio_section_background_glass),
            getString(R.string.studio_section_background_glass_desc)
        )
        val bgBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val choosePhotoBtn = MaterialButton(this).apply {
            text = getString(R.string.choose_image)
            isAllCaps = false
            setOnClickListener {
                val w = previewUi.intrinsicWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val h = previewUi.intrinsicHeight.takeIf { it > 0 } ?: dp(260)
                cropLauncher.launch(CropOption.New(w, h))
            }
        }
        val recropPhotoBtn = MaterialButton(this).apply {
            text = getString(R.string.recrop_image)
            isAllCaps = false
            setOnClickListener {
                val srcFile = backgroundStates.srcImageFile
                val w = previewUi.intrinsicWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val h = previewUi.intrinsicHeight.takeIf { it > 0 } ?: dp(260)
                if (srcFile != null && srcFile.exists()) {
                    cropLauncher.launch(
                        CropOption.Edit(
                            width = w,
                            height = h,
                            Uri.fromFile(srcFile),
                            initialRect = backgroundStates.cropRect,
                            initialRotation = backgroundStates.cropRotation
                        )
                    )
                } else {
                    cropLauncher.launch(CropOption.New(w, h))
                }
            }
        }
        val removePhotoBtn = MaterialButton(this).apply {
            text = getString(R.string.remove_background_image)
            isAllCaps = false
            setOnClickListener {
                theme = theme.copy(backgroundImage = null)
                backgroundStates.hasPendingNewImage = false
                applyGeneratedPalette(currentSeedColor)
            }
        }
        bgBtnRow.addView(choosePhotoBtn, LinearLayout.LayoutParams(wc, wc).apply { marginEnd = dp(6) })
        bgBtnRow.addView(recropPhotoBtn, LinearLayout.LayoutParams(wc, wc).apply { marginEnd = dp(6) })
        bgBtnRow.addView(removePhotoBtn, LinearLayout.LayoutParams(wc, wc))
        bgCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(bgBtnRow)
        })

        val (brightnessBox, setBrightnessUi) = makeSliderControl(
            getString(R.string.brightness),
            0,
            100,
            backgroundStates.brightness,
            "%"
        ) { b ->
            backgroundStates.brightness = b
            theme.backgroundImage?.let {
                theme = theme.copy(backgroundImage = it.copy(brightness = b))
            }
            refreshPreview()
        }
        bgCard.addView(brightnessBox)

        val initAlphaPercent = (Color.alpha(theme.keyBackgroundColor) * 100f / 255f).roundToInt().coerceIn(15, 100)
        val (glassAlphaBox, setGlassAlphaUi) = makeSliderControl(
            getString(R.string.studio_theme_key_alpha),
            15,
            100,
            initAlphaPercent,
            "%"
        ) { pct ->
            applyThemeKeyAlphaPercent(pct)
            refreshPreview()
            colorSlotRefreshers.forEach { it.invoke() }
        }
        bgCard.addView(glassAlphaBox)
        addCardToColumn(bgCard)

        refreshBackgroundSectionUi = {
            val hasImg = theme.backgroundImage != null
            extractFromPhotoBtn.isVisible = hasImg && backgroundStates.croppedBitmap != null
            recropPhotoBtn.isVisible = hasImg && (backgroundStates.srcImageFile?.exists() == true)
            removePhotoBtn.isVisible = hasImg
            brightnessBox.isVisible = hasImg
            setBrightnessUi(backgroundStates.brightness)
            setGlassAlphaUi((Color.alpha(theme.keyBackgroundColor) * 100f / 255f).roundToInt().coerceIn(15, 100))
        }
        refreshBackgroundSectionUi?.invoke()

        // ==================== CARD 3: Global Key Shape, Elevation, Radius & Font Weight ====================
        val shapeCard = makeCard(
            "⌨️ " + getString(R.string.studio_section_key_geometry),
            getString(R.string.studio_section_key_geometry_desc)
        )
        val prefs = ThemeManager.prefs

        val shapeGroup = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        ThemePrefs.KeyShapeStyle.entries.forEach { st ->
            shapeGroup.addView(Chip(this).apply {
                text = getString(st.stringRes)
                isCheckable = true
                isChecked = prefs.keyShapeStyle.getValue() == st
                setOnClickListener {
                    prefs.keyShapeStyle.setValue(st)
                    if (st != ThemePrefs.KeyShapeStyle.FlatMinimal && !prefs.keyBorder.getValue()) {
                        prefs.keyBorder.setValue(true)
                    }
                    refreshPreview()
                }
            })
        }
        shapeCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(shapeGroup)
        })

        shapeCard.addView(makeSliderControl(
            getString(R.string.key_radius),
            0, 28, prefs.keyRadius.getValue().coerceIn(0, 28), "dp"
        ) {
            prefs.keyRadius.setValue(it)
            refreshPreview()
        }.first)

        shapeCard.addView(makeSliderControl(
            getString(R.string.key_shadow_depth),
            0, 6, prefs.keyShadowDepth.getValue(), "dp"
        ) {
            prefs.keyShadowDepth.setValue(it)
            refreshPreview()
        }.first)

        shapeCard.addView(makeSliderControl(
            getString(R.string.key_stroke_width),
            0, 3, prefs.keyStrokeWidth.getValue(), "dp"
        ) {
            prefs.keyStrokeWidth.setValue(it)
            refreshPreview()
        }.first)

        shapeCard.addView(makeSliderControl(
            getString(R.string.key_horizontal_margin),
            0, 10, prefs.keyHorizontalMargin.getValue().coerceIn(0, 10), "dp"
        ) {
            prefs.keyHorizontalMargin.setValue(it)
            refreshPreview()
        }.first)

        shapeCard.addView(makeSliderControl(
            getString(R.string.key_vertical_margin),
            0, 10, prefs.keyVerticalMargin.getValue().coerceIn(0, 10), "dp"
        ) {
            prefs.keyVerticalMargin.setValue(it)
            refreshPreview()
        }.first)

        val weightGroup = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            setPadding(0, dp(6), 0, dp(2))
        }
        ThemePrefs.KeyFontWeight.entries.forEach { w ->
            weightGroup.addView(Chip(this).apply {
                text = getString(w.stringRes)
                isCheckable = true
                isChecked = prefs.keyFontWeight.getValue() == w
                setOnClickListener {
                    prefs.keyFontWeight.setValue(w)
                    refreshPreview()
                }
            })
        }
        shapeCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(weightGroup)
        })

        shapeCard.addView(makeSliderControl(
            getString(R.string.key_text_size_scale),
            80, 130, prefs.keyTextSizeScale.getValue(), "%"
        ) {
            prefs.keyTextSizeScale.setValue(it)
            refreshPreview()
        }.first)

        addCardToColumn(shapeCard)

        // ==================== CARD 4: 20 Per-Element Fine-Grained Color Slots ====================
        val colorsCard = makeCard(
            "🎨 " + getString(R.string.studio_section_fine_colors),
            getString(R.string.studio_section_fine_colors_desc)
        )

        val slots = listOf(
            ColorSlot(R.string.color_slot_background, { it.backgroundColor }, { t, c -> t.copy(backgroundColor = c) }),
            ColorSlot(R.string.color_slot_bar, { it.barColor }, { t, c -> t.copy(barColor = c) }),
            ColorSlot(R.string.color_slot_keyboard, { it.keyboardColor }, { t, c -> t.copy(keyboardColor = c) }),
            ColorSlot(R.string.color_slot_key_bg, { it.keyBackgroundColor }, { t, c -> t.copy(keyBackgroundColor = c) }),
            ColorSlot(R.string.color_slot_key_text, { it.keyTextColor }, { t, c -> t.copy(keyTextColor = c) }),
            ColorSlot(R.string.color_slot_alt_key_bg, { it.altKeyBackgroundColor }, { t, c -> t.copy(altKeyBackgroundColor = c) }),
            ColorSlot(R.string.color_slot_alt_key_text, { it.altKeyTextColor }, { t, c -> t.copy(altKeyTextColor = c) }),
            ColorSlot(R.string.color_slot_space_bar, { it.spaceBarColor }, { t, c -> t.copy(spaceBarColor = c) }),
            ColorSlot(R.string.color_slot_accent_bg, { it.accentKeyBackgroundColor }, { t, c -> t.copy(accentKeyBackgroundColor = c) }),
            ColorSlot(R.string.color_slot_accent_text, { it.accentKeyTextColor }, { t, c -> t.copy(accentKeyTextColor = c) }),
            ColorSlot(R.string.color_slot_key_shadow, { it.keyShadowColor }, { t, c -> t.copy(keyShadowColor = c) }),
            ColorSlot(R.string.color_slot_key_ripple, { it.keyPressHighlightColor }, { t, c -> t.copy(keyPressHighlightColor = c) }),
            ColorSlot(R.string.color_slot_candidate_text, { it.candidateTextColor }, { t, c -> t.copy(candidateTextColor = c) }),
            ColorSlot(R.string.color_slot_active_pill_bg, { it.genericActiveBackgroundColor }, { t, c -> t.copy(genericActiveBackgroundColor = c) }),
            ColorSlot(R.string.color_slot_active_pill_fg, { it.genericActiveForegroundColor }, { t, c -> t.copy(genericActiveForegroundColor = c) }),
            ColorSlot(R.string.color_slot_candidate_label, { it.candidateLabelColor }, { t, c -> t.copy(candidateLabelColor = c) }),
            ColorSlot(R.string.color_slot_candidate_comment, { it.candidateCommentColor }, { t, c -> t.copy(candidateCommentColor = c) }),
            ColorSlot(R.string.color_slot_popup_bg, { it.popupBackgroundColor }, { t, c -> t.copy(popupBackgroundColor = c) }),
            ColorSlot(R.string.color_slot_popup_text, { it.popupTextColor }, { t, c -> t.copy(popupTextColor = c) }),
            ColorSlot(R.string.color_slot_clipboard_card, { it.clipboardEntryColor }, { t, c -> t.copy(clipboardEntryColor = c) }),
            ColorSlot(R.string.color_slot_divider, { it.dividerColor }, { t, c -> t.copy(dividerColor = c) }),
        )

        colorSlotRefreshers.clear()
        @OptIn(ExperimentalStdlibApi::class)
        slots.forEach { slot ->
            val hexTv = TextView(this).apply {
                textSize = 12f
                typeface = Typeface.MONOSPACE
                setTextColor(onSurfaceSub)
            }
            val swatchDrawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), outlineTint)
            }
            val swatchView = View(this).apply {
                background = swatchDrawable
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(46)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                background = styledDrawable(android.R.attr.selectableItemBackground)
                isClickable = true
                isFocusable = true
                val titleLabel = getString(slot.labelRes)
                addView(TextView(context).apply {
                    text = titleLabel
                    textSize = 14f
                    setTextColor(onSurface)
                }, LinearLayout.LayoutParams(0, wc, 1f))
                addView(hexTv, LinearLayout.LayoutParams(wc, wc).apply {
                    marginEnd = dp(10)
                })
                addView(swatchView, LinearLayout.LayoutParams(dp(28), dp(28)))

                setOnClickListener {
                    ThemeColorPickerDialog.show(
                        context = this@CustomThemeActivity,
                        title = titleLabel,
                        initialColor = slot.getter(theme),
                        allowAlpha = true,
                        seedHint = currentSeedColor
                    ) { picked ->
                        theme = slot.updater(theme, picked)
                        refreshAllStudioUi()
                    }
                }
            }
            val refresher = {
                val c = slot.getter(theme)
                swatchDrawable.setColor(c)
                hexTv.text = "#" + c.toHexString().uppercase().padStart(8, '0')
            }
            refresher()
            colorSlotRefreshers.add(refresher)
            colorsCard.addView(row)
        }
        addCardToColumn(colorsCard)

        return ScrollView(this).apply {
            addView(column)
        }
    }

    private fun sanitizeNewThemeName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("""[\\/:*?"<>|\u0000]"""), "-")
            .take(40)
        if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            return theme.name
        }
        val reserved = (ThemeManager.BuiltinThemes.map { it.name } + listOf("MonetLight", "MonetDark")).toSet()
        return if (cleaned in reserved) "$cleaned-Custom" else cleaned
    }

    private fun cancel() {
        geometrySnapshot.restore(ThemeManager.prefs)
        ThemeManager.notifyThemePrefsChanged()
        setResult(
            RESULT_CANCELED,
            Intent().apply { putExtra(RESULT, null as BackgroundResult?) }
        )
        finish()
    }

    private fun done() {
        val finalName = if (newCreated) {
            val proposed = sanitizeNewThemeName(nameInput?.text?.toString().orEmpty())
            if (ThemeManager.getTheme(proposed) != null && proposed != theme.name) {
                toast(getString(R.string.exception_theme_name_clash))
                return
            }
            proposed
        } else {
            theme.name
        }
        theme = theme.copy(name = finalName)

        lifecycleScope.withLoadingDialog(this) {
            if (theme.backgroundImage != null && backgroundStates.croppedBitmap != null) {
                withContext(Dispatchers.IO) {
                    val cFile = backgroundStates.croppedImageFile!!
                    cFile.parentFile?.mkdirs()
                    cFile.delete()
                    cFile.outputStream().use { out ->
                        backgroundStates.croppedBitmap!!.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    if (backgroundStates.hasPendingNewImage && backgroundStates.srcImageBuffer != null) {
                        var sFile = backgroundStates.srcImageFile!!
                        val ext = backgroundStates.srcImageExtension
                        if (ext != null && !sFile.name.endsWith(".$ext")) {
                            sFile = File("${sFile.absolutePath}.$ext")
                            backgroundStates.srcImageFile = sFile
                        }
                        sFile.writeBytes(backgroundStates.srcImageBuffer!!)
                        theme = theme.copy(
                            backgroundImage = theme.backgroundImage!!.copy(
                                croppedFilePath = cFile.absolutePath,
                                srcFilePath = sFile.absolutePath,
                                brightness = backgroundStates.brightness,
                                cropRect = backgroundStates.cropRect,
                                cropRotation = backgroundStates.cropRotation
                            )
                        )
                    } else {
                        theme = theme.copy(
                            backgroundImage = theme.backgroundImage!!.copy(
                                brightness = backgroundStates.brightness,
                                cropRect = backgroundStates.cropRect,
                                cropRotation = backgroundStates.cropRotation
                            )
                        )
                    }
                }
            } else {
                theme = theme.copy(backgroundImage = null)
            }

            setResult(
                RESULT_OK,
                Intent().apply {
                    putExtra(
                        RESULT,
                        if (newCreated) BackgroundResult.Created(theme)
                        else BackgroundResult.Updated(theme)
                    )
                }
            )
            finish()
        }
    }

    private fun delete() {
        setResult(
            RESULT_OK,
            Intent().apply {
                putExtra(RESULT, BackgroundResult.Deleted(theme.name))
            }
        )
        finish()
    }

    private fun promptDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_theme)
            .setMessage(getString(R.string.delete_theme_msg, theme.name))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                delete()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!newCreated) {
            val iconTint = color(R.color.red_400)
            menu.item(R.string.delete, R.drawable.ic_baseline_delete_24, iconTint, true) {
                promptDelete()
            }
        }
        val iconTint = styledColor(android.R.attr.colorControlNormal)
        menu.item(R.string.save, R.drawable.ic_baseline_check_24, iconTint, true) {
            done()
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
        android.R.id.home -> {
            cancel()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    companion object {
        const val RESULT = "result"
        const val ORIGIN_THEME = "origin_theme"
        const val EXTRA_IS_NEW_THEME = "is_new_theme"
        const val EXTRA_PICK_IMAGE_IMMEDIATELY = "pick_image_immediately"
    }
}
