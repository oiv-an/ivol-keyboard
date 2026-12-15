/*
 * Copyright (C) 2026 IVOL. Licensed under the Apache License, Version 2.0.
 */

package com.android.inputmethod.latin.ivol

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.android.inputmethod.latin.R

/**
 * IVOL: long press on the translate button pops up two choices above it:
 * LOCAL (on-device ML Kit) and LLM (model over the internet).
 * Slide the finger onto a choice and lift it -> that one runs. Lifting elsewhere keeps the
 * popup open, then a tap picks a choice; a tap outside closes it.
 */
class IvolTranslatePopup private constructor(
    private val anchor: View,
    private val onLocal: Runnable,
    private val onAi: Runnable,
    private val onLang: LangListener?,
) {
    /** Called with the language code when a flag (extra target language) is picked. */
    fun interface LangListener { fun onLang(code: String) }

    private var popup: PopupWindow? = null
    private val cells = ArrayList<View>()
    // Language code per cell; null for LOCAL / LLM.
    private val cellLangs = ArrayList<String?>()
    private var selected = -1
    private var tracking = false

    companion object {
        @JvmStatic fun attach(anchor: View, onLocal: Runnable, onAi: Runnable) =
            attach(anchor, onLocal, onAi, null)

        @JvmStatic fun attach(anchor: View, onLocal: Runnable, onAi: Runnable, onLang: LangListener?) {
            val p = IvolTranslatePopup(anchor, onLocal, onAi, onLang)
            anchor.setOnLongClickListener { p.show(); true }
            anchor.setOnTouchListener { _, e -> p.onTouch(e) }
        }
    }

    private fun dp(v: Float): Int = (v * anchor.resources.displayMetrics.density + 0.5f).toInt()

    private fun color(id: Int): Int = ContextCompat.getColor(anchor.context, id)

    private fun show() {
        dismiss()
        val ctx = anchor.context
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            background = GradientDrawable().apply {
                cornerRadius = dp(14f).toFloat()
                setColor(color(R.color.ivol_t_popup_bg))
            }
            elevation = dp(8f).toFloat()
        }
        cells.clear()
        cellLangs.clear()
        // Cells flow into lines that fit the screen width.
        val maxLine = anchor.resources.displayMetrics.widthPixels - dp(16f)
        var line = newLine(row)
        var lineW = 0
        fun place(w: Int): LinearLayout {
            if (lineW > 0 && lineW + w > maxLine) { line = newLine(row); lineW = 0 }
            lineW += w
            return line
        }
        addCell(place(dp(78f)), R.drawable.ivol_ic_tr_local, "LOCAL")
        addCell(place(dp(78f)), R.drawable.ivol_ic_tr_cloud, "LLM")
        if (onLang != null) {
            for (lang in IvolAiPrefs.extraLangs(ctx)) addFlagCell(place(dp(60f)), lang)
        }
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = row.measuredWidth
        val h = row.measuredHeight
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val winLoc = IntArray(2)
        anchor.getLocationInWindow(winLoc)
        val screenW = anchor.resources.displayMetrics.widthPixels
        var x = winLoc[0] + (anchor.width - w) / 2
        x = x.coerceIn(dp(4f), maxOf(dp(4f), screenW - w - dp(4f)))
        val aboveScreenY = loc[1] - h - dp(6f)
        val y = if (aboveScreenY >= dp(4f)) winLoc[1] - h - dp(6f) else winLoc[1] + anchor.height + dp(2f)
        val pw = PopupWindow(row, ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, false)
        pw.isClippingEnabled = false
        pw.isTouchable = true
        pw.isOutsideTouchable = true
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.setOnDismissListener { if (popup === pw) { popup = null; tracking = false } }
        try {
            pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        } catch (e: Throwable) {
            return
        }
        popup = pw
        tracking = true
        select(-1)
        anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS,
            HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
    }

    private fun addCell(row: LinearLayout, icon: Int, caption: String) {
        val ctx = anchor.context
        val index = cells.size
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(78f), dp(60f))
            setOnClickListener { fire(index) }
        }
        cell.addView(ImageView(ctx).apply {
            setImageResource(icon)
            layoutParams = LinearLayout.LayoutParams(dp(24f), dp(24f))
        })
        cell.addView(TextView(ctx).apply {
            text = caption
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.06f
            setTextColor(color(R.color.ivol_t_text))
            gravity = Gravity.CENTER
            setPadding(0, dp(3f), 0, 0)
        })
        row.addView(cell)
        cells.add(cell)
        cellLangs.add(null)
    }

    private fun newLine(root: LinearLayout): LinearLayout {
        val l = LinearLayout(anchor.context).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(l)
        return l
    }

    /** Extra target language: only the flag, no caption (keyboard UI is icons only). */
    private fun addFlagCell(row: LinearLayout, lang: IvolAiPrefs.TargetLang) {
        val index = cells.size
        val cell = TextView(anchor.context).apply {
            text = lang.flag
            textSize = 26f
            gravity = Gravity.CENTER
            contentDescription = lang.label
            layoutParams = LinearLayout.LayoutParams(dp(60f), dp(60f))
            setOnClickListener { fire(index) }
        }
        row.addView(cell)
        cells.add(cell)
        cellLangs.add(lang.code)
    }

    private fun select(i: Int) {
        if (i == selected && i >= 0) return
        selected = i
        for ((n, c) in cells.withIndex()) {
            c.background = if (n == i) GradientDrawable().apply {
                cornerRadius = dp(10f).toFloat()
                setColor(color(R.color.ivol_t_popup_selected))
            } else null
        }
    }

    /** Index of the choice under the finger (screen coords), -1 if none. */
    private fun hit(rawX: Float, rawY: Float): Int {
        val loc = IntArray(2)
        // Exact hit first (several lines of cells), then with vertical slack.
        for (slack in intArrayOf(0, dp(28f))) {
            for ((n, c) in cells.withIndex()) {
                c.getLocationOnScreen(loc)
                if (rawX >= loc[0] && rawX < loc[0] + c.width &&
                    rawY >= loc[1] - slack && rawY < loc[1] + c.height + slack) return n
            }
        }
        return -1
    }

    private fun onTouch(e: MotionEvent): Boolean {
        if (popup == null || !tracking) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { select(hit(e.rawX, e.rawY)); return true }
            MotionEvent.ACTION_UP -> {
                tracking = false
                anchor.isPressed = false
                val i = hit(e.rawX, e.rawY)
                if (i >= 0) fire(i) else select(-1)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                tracking = false
                anchor.isPressed = false
                return true
            }
        }
        return false
    }

    private fun fire(i: Int) {
        val lang = cellLangs.getOrNull(i)
        dismiss()
        when {
            lang != null -> onLang?.onLang(lang)
            i == 0 -> onLocal.run()
            else -> onAi.run()
        }
    }

    private fun dismiss() {
        val pw = popup ?: return
        popup = null
        tracking = false
        try { pw.dismiss() } catch (_: Throwable) {}
    }
}
