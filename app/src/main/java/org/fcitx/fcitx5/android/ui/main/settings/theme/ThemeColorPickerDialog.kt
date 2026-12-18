/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.DynamicColorEngine
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.styledColor
import kotlin.math.roundToInt

/**
 * Interactive HSV + Alpha + Hex + Material You Tonal Swatches color picker dialog.
 */
object ThemeColorPickerDialog {

    @OptIn(ExperimentalStdlibApi::class)
    private fun formatHex(@ColorInt color: Int, allowAlpha: Boolean): String {
        val hex = color.toHexString().uppercase().padStart(8, '0')
        return if (allowAlpha) "#$hex" else "#${hex.substring(2)}"
    }

    @SuppressLint("SetTextI18n")
    fun show(
        context: Context,
        title: String,
        @ColorInt initialColor: Int,
        allowAlpha: Boolean = true,
        @ColorInt seedHint: Int = DynamicColorEngine.DEFAULT_PIXEL_SEED,
        onColorPicked: (Int) -> Unit
    ) {
        val hsv = FloatArray(3)
        Color.colorToHSV(initialColor, hsv)
        var alpha = if (allowAlpha) Color.alpha(initialColor) else 255
        var updatingFromCode = false

        fun currentColor(): Int =
            Color.HSVToColor(if (allowAlpha) alpha else 255, hsv)

        val onSurface = context.styledColor(android.R.attr.textColorPrimary)
        val onSurfaceSub = context.styledColor(android.R.attr.textColorSecondary)
        val dividerTint = (onSurface and 0x00FFFFFF) or 0x22000000

        val oldSwatch = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = context.dp(12f)
                setColor(initialColor)
                setStroke(context.dp(1), dividerTint)
            }
        }
        val newSwatchDrawable = GradientDrawable().apply {
            cornerRadius = context.dp(12f)
            setColor(initialColor)
            setStroke(context.dp(1), dividerTint)
        }
        val newSwatch = View(context).apply {
            background = newSwatchDrawable
        }

        val hexEdit = EditText(context).apply {
            setSingleLine()
            typeface = Typeface.MONOSPACE
            textSize = 15f
            filters = arrayOf(InputFilter.LengthFilter(if (allowAlpha) 9 else 7))
            setText(formatHex(initialColor, allowAlpha))
        }

        fun makeSliderRow(
            label: String,
            maxVal: Int,
            initVal: Int,
            unit: String,
            onChange: (Int) -> Unit
        ): Pair<LinearLayout, Triple<SeekBar, TextView, (Int) -> Unit>> {
            val valueText = TextView(context).apply {
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(onSurfaceSub)
                text = "$initVal$unit"
            }
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(context).apply {
                    text = label
                    textSize = 13.5f
                    setTextColor(onSurface)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(valueText)
            }
            val bar = SeekBar(context).apply {
                max = maxVal
                progress = initVal
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        valueText.text = "$progress$unit"
                        if (fromUser && !updatingFromCode) {
                            onChange(progress)
                        }
                    }
                })
            }
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, context.dp(6), 0, context.dp(4))
                addView(header)
                addView(bar)
            }
            val setter: (Int) -> Unit = { v ->
                bar.progress = v.coerceIn(0, maxVal)
                valueText.text = "${bar.progress}$unit"
            }
            return container to Triple(bar, valueText, setter)
        }

        lateinit var setHueUi: (Int) -> Unit
        lateinit var setSatUi: (Int) -> Unit
        lateinit var setValUi: (Int) -> Unit
        var setAlphaUi: ((Int) -> Unit)? = null

        fun syncHexAndPreview(updateHexField: Boolean = true) {
            val c = currentColor()
            newSwatchDrawable.setColor(c)
            if (updateHexField) {
                updatingFromCode = true
                hexEdit.setText(formatHex(c, allowAlpha))
                hexEdit.setSelection(hexEdit.text.length)
                updatingFromCode = false
            }
        }

        val (hueRow, hueTriple) = makeSliderRow(
            context.getString(R.string.color_channel_hue),
            360,
            hsv[0].roundToInt(),
            "°"
        ) {
            hsv[0] = it.toFloat().coerceIn(0f, 360f)
            syncHexAndPreview()
        }
        setHueUi = hueTriple.third

        val (satRow, satTriple) = makeSliderRow(
            context.getString(R.string.color_channel_saturation),
            100,
            (hsv[1] * 100f).roundToInt(),
            "%"
        ) {
            hsv[1] = (it / 100f).coerceIn(0f, 1f)
            syncHexAndPreview()
        }
        setSatUi = satTriple.third

        val (valRow, valTriple) = makeSliderRow(
            context.getString(R.string.color_channel_brightness),
            100,
            (hsv[2] * 100f).roundToInt(),
            "%"
        ) {
            hsv[2] = (it / 100f).coerceIn(0f, 1f)
            syncHexAndPreview()
        }
        setValUi = valTriple.third

        val alphaRowPair = if (allowAlpha) {
            makeSliderRow(
                context.getString(R.string.color_channel_alpha),
                100,
                (alpha * 100f / 255f).roundToInt(),
                "%"
            ) {
                alpha = (it * 255f / 100f).roundToInt().coerceIn(0, 255)
                syncHexAndPreview()
            }
        } else null
        setAlphaUi = alphaRowPair?.second?.third

        fun applyColorToControls(@ColorInt color: Int, updateHex: Boolean) {
            updatingFromCode = true
            Color.colorToHSV(color, hsv)
            alpha = if (allowAlpha) Color.alpha(color) else 255
            setHueUi(hsv[0].roundToInt())
            setSatUi((hsv[1] * 100f).roundToInt())
            setValUi((hsv[2] * 100f).roundToInt())
            setAlphaUi?.invoke((alpha * 100f / 255f).roundToInt())
            updatingFromCode = false
            syncHexAndPreview(updateHexField = updateHex)
        }

        hexEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (updatingFromCode) return
                val raw = s?.toString()?.trim().orEmpty()
                val normalized = if (raw.startsWith("#")) raw else "#$raw"
                if (normalized.length == 7 || (allowAlpha && normalized.length == 9)) {
                    runCatching { Color.parseColor(normalized) }.onSuccess { parsed ->
                        applyColorToControls(parsed, updateHex = false)
                    }
                }
            }
        })

        // Swatches grid: 12 Pixel seeds + 12 tonal swatches from seedHint
        val swatchColors = LinkedHashSet<Int>().apply {
            DynamicColorEngine.CuratedSeeds.forEach { add(it.color) }
            DynamicColorEngine.generateQuickSwatches(seedHint).forEach { add(it) }
        }.take(24)

        val swatchGrid = GridLayout(context).apply {
            columnCount = 8
            setPadding(0, context.dp(8), 0, context.dp(4))
        }
        swatchColors.forEach { swatchColor ->
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(swatchColor)
                    setStroke(context.dp(1), dividerTint)
                }
                setOnClickListener {
                    val withPreservedAlpha = if (allowAlpha) {
                        (swatchColor and 0x00FFFFFF) or (alpha shl 24)
                    } else {
                        swatchColor or -0x1000000
                    }
                    applyColorToControls(withPreservedAlpha, updateHex = true)
                }
            }
            val size = context.dp(28)
            val margin = context.dp(4)
            swatchGrid.addView(dot, GridLayout.LayoutParams().apply {
                width = size
                height = size
                setMargins(margin, margin, margin, margin)
            })
        }

        val topCompareRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(oldSwatch, LinearLayout.LayoutParams(context.dp(46), context.dp(42)).apply {
                marginEnd = context.dp(6)
            })
            addView(newSwatch, LinearLayout.LayoutParams(context.dp(46), context.dp(42)).apply {
                marginEnd = context.dp(12)
            })
            addView(hexEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = context.dp(20)
            val padV = context.dp(12)
            setPadding(padH, padV, padH, padV)
            addView(topCompareRow)
            addView(hueRow)
            addView(satRow)
            addView(valRow)
            if (alphaRowPair != null) {
                addView(alphaRowPair.first)
            }
            addView(TextView(context).apply {
                text = context.getString(R.string.quick_material_swatches)
                textSize = 12.5f
                setTextColor(onSurfaceSub)
                setPadding(0, context.dp(8), 0, 0)
            })
            addView(swatchGrid)
        }

        val scroll = ScrollView(context).apply {
            addView(content)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                onColorPicked(currentColor())
            }
            .show()
    }
}
