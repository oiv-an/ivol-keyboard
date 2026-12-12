package com.android.inputmethod.latin.ivol

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.android.inputmethod.latin.LatinIME
import com.android.inputmethod.latin.R
import com.android.inputmethod.latin.settings.Settings
import org.json.JSONObject

/**
 * IVOL (experimental): live suggestions from the user's own AI model.
 *
 * After a short pause in typing the text before the cursor goes to the model, which answers
 * with 3 likely next words and a short continuation phrase. Both are shown in an extra row
 * above the suggestion strip ([IvolAiSuggestView]); each mode has its own switch in settings.
 * Stale answers (text changed meanwhile) are dropped.
 */
object IvolAiSuggest {
    private const val TAG = "IvolAiSuggest"
    private const val DEBOUNCE_MS = 400L
    private const val CONTEXT_CHARS = 400
    private val PARTIAL = Regex("[\\p{L}\\p{N}'’-]+$")

    private val main = Handler(Looper.getMainLooper())
    private var ime: LatinIME? = null
    private var seq = 0
    private var inFlight = false
    private var lastContext: String? = null

    @JvmStatic var words: List<String> = emptyList()
        private set
    @JvmStatic var phrase: String = ""
        private set
    @JvmStatic var error: String? = null
        private set
    /** True while the shown answer does not match the text any more (typing / waiting). */
    @JvmStatic var waiting = false
        private set

    private val runRequest = Runnable { request() }

    /** Row is shown: a mode is on, a model is set and the field allows suggestions. */
    @JvmStatic fun active(ctx: Context): Boolean {
        if (!IvolAiPrefs.suggestWords(ctx) && !IvolAiPrefs.suggestPhrase(ctx)) return false
        if (!IvolAiPrefs.isSuggestConfigured(ctx)) return false
        val attrs = Settings.getInstance().current?.mInputAttributes ?: return false
        return attrs.mShouldShowSuggestions && !attrs.mIsPasswordField
    }

    @JvmStatic fun onStartInput(service: LatinIME) {
        ime = service
        reset()
        // Settings of the new field are loaded later in onStartInputView: decide after it.
        main.post {
            refreshView()
            schedule()
        }
    }

    @JvmStatic fun onTextChanged(service: LatinIME) {
        ime = service
        if (!active(service)) {
            if (IvolAiSuggestView.current?.visibility == View.VISIBLE) refreshView()
            return
        }
        if (!waiting) { waiting = true; refreshView() }
        schedule()
    }

    @JvmStatic fun onHidden() {
        main.removeCallbacks(runRequest)
        reset()
    }

    private fun reset() {
        main.removeCallbacks(runRequest)
        seq++
        lastContext = null
        words = emptyList(); phrase = ""; error = null; waiting = false
    }

    private fun schedule() {
        main.removeCallbacks(runRequest)
        main.postDelayed(runRequest, DEBOUNCE_MS)
    }

    @JvmStatic fun refreshView() {
        IvolAiSuggestView.current?.refresh()
    }

    private fun currentContext(): String? {
        val ic = ime?.currentInputConnection ?: return null
        if (!ic.getSelectedText(0).isNullOrEmpty()) return null
        return ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString()
    }

    private fun request() {
        val service = ime ?: return
        if (!active(service)) { reset(); refreshView(); return }
        val ctx = currentContext()
        if (ctx.isNullOrBlank()) { reset(); refreshView(); return }
        if (ctx == lastContext && !inFlight) { waiting = false; refreshView(); return }
        if (inFlight) return // the answer handler re-schedules when the text changed
        lastContext = ctx
        inFlight = true
        val my = ++seq
        val base = IvolAiPrefs.baseUrl(service)
        val key = IvolAiPrefs.apiKey(service)
        val model = IvolAiPrefs.suggestModel(service)
        val prompt = IvolAiPrefs.suggestPrompt(service)
        Thread {
            var w: List<String> = emptyList()
            var ph = ""
            var err: String? = null
            val t0 = System.currentTimeMillis()
            try {
                val raw = IvolAi.quickChat(base, key, model, prompt, IvolAiPrefs.suggestUserMessage(ctx))
                val parsed = parse(raw)
                w = parsed.first; ph = parsed.second
                Log.i(TAG, "[$model] ${System.currentTimeMillis() - t0} ms: $w | $ph")
            } catch (e: Throwable) {
                Log.w(TAG, "suggest failed", e)
                err = IvolAi.friendlyError(e)
            }
            main.post {
                inFlight = false
                if (my != seq) return@post // field changed / keyboard hidden meanwhile
                if (currentContext() == ctx) {
                    words = w; phrase = ph; error = err; waiting = false
                    refreshView()
                } else {
                    schedule()
                }
            }
        }.start()
    }

    /** Answer: {"words":[...],"phrase":"..."}; tolerant to code fences and plain text. */
    private fun parse(raw: String): Pair<List<String>, String> {
        val s = raw.trim()
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        if (a >= 0 && b > a) {
            try {
                val o = JSONObject(s.substring(a, b + 1))
                val arr = o.optJSONArray("words")
                val w = ArrayList<String>()
                if (arr != null) for (i in 0 until arr.length()) {
                    val x = arr.optString(i).trim().trim('"', '«', '»')
                    if (x.isNotEmpty() && w.none { it.equals(x, true) }) w.add(x)
                }
                val ph = o.optString("phrase").trim().trim('"', '«', '»')
                return Pair(w.take(3), ph)
            } catch (e: Throwable) {
                Log.w(TAG, "bad json: $s")
            }
        }
        return Pair(emptyList(), s.lines().firstOrNull()?.trim()?.take(120) ?: "")
    }

    /**
     * Insert a suggestion. If the word at the cursor is unfinished and the suggestion completes
     * it, the unfinished part is replaced; otherwise a space is added when needed.
     */
    @JvmStatic fun insert(text: String) {
        val service = ime ?: return
        val ic = service.currentInputConnection ?: return
        var t = text.trim()
        if (t.isEmpty()) return
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
        val partial = PARTIAL.find(before)?.value ?: ""
        var del = 0
        val sb = StringBuilder()
        if (partial.isNotEmpty() && t.startsWith(partial, ignoreCase = true)) {
            del = partial.length
            if (partial[0].isUpperCase()) t = t.replaceFirstChar { it.uppercaseChar() }
        } else if (before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([«\"'“") {
            sb.append(' ')
        }
        sb.append(t).append(' ')
        words = emptyList(); phrase = ""; error = null
        refreshView()
        service.ivolVoiceEdit(del, sb.toString())
    }
}

/** IVOL (experimental): row(s) above the suggestion strip with the AI words / phrase. */
class IvolAiSuggestView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val BG = context.getColor(R.color.ivol_t_bg)
    private val WORD = context.getColor(R.color.ivol_t_text)
    private val GHOST = context.getColor(R.color.ivol_t_sub)
    private val ACCENT = context.getColor(R.color.ivol_t_accent)
    private val ERROR = context.getColor(R.color.ivol_t_error)

    private val wordsRow = LinearLayout(context).apply { orientation = HORIZONTAL }
    // Phrase row: [✦ = insert all] [words: drag a finger over them to insert a range].
    private val phrasePicker = IvolPhraseSelectView(context).apply {
        onPick = { IvolAiSuggest.insert(it) }
    }
    private val phraseRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = (36 * resources.displayMetrics.density).toInt()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(BG)
        visibility = GONE
        addView(wordsRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
        addView(phraseRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        current = this
        refresh()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (current === this) current = null
    }

    fun refresh() {
        val ctx = context
        val show = IvolAiSuggest.active(ctx)
        val vis = if (show) VISIBLE else GONE
        if (visibility != vis) visibility = vis
        if (!show) return
        val wOn = IvolAiPrefs.suggestWords(ctx)
        val pOn = IvolAiPrefs.suggestPhrase(ctx)
        wordsRow.visibility = if (wOn) VISIBLE else GONE
        phraseRow.visibility = if (pOn) VISIBLE else GONE
        val alpha = if (IvolAiSuggest.waiting) 0.45f else 1f
        wordsRow.alpha = alpha
        phraseRow.alpha = alpha

        if (wOn) {
            wordsRow.removeAllViews()
            wordsRow.addView(star(), LayoutParams(dp(36), LayoutParams.MATCH_PARENT))
            val w = IvolAiSuggest.words
            for (i in 0 until 3) {
                val word = w.getOrNull(i) ?: ""
                wordsRow.addView(chip(word, WORD, 15f) { IvolAiSuggest.insert(word) },
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            }
        }

        if (pOn) {
            phraseRow.removeAllViews()
            val err = IvolAiSuggest.error
            val ph = IvolAiSuggest.phrase
            val insertAll: (() -> Unit)? = if (err == null && ph.isNotEmpty()) {
                { IvolAiSuggest.insert(ph) }
            } else null
            phraseRow.addView(star().apply {
                if (insertAll != null) setOnClickListener { insertAll() }
            }, LayoutParams(dp(36), dp(36)))
            if (err != null || ph.isEmpty()) {
                phraseRow.addView(TextView(context).apply {
                    text = err ?: ""
                    setTextColor(ERROR)
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(8), dp(4), dp(12), dp(4))
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            } else {
                // Drag over the words to pick a range; lifting the finger inserts it.
                phrasePicker.setPhrase(ph)
                phraseRow.addView(phrasePicker, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
        }
    }

    private fun star(): TextView = TextView(context).apply {
        text = "✦"
        setTextColor(ACCENT)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
        gravity = Gravity.CENTER
        setBackgroundResource(R.drawable.ivol_toolbar_button_bg)
    }

    private fun chip(t: String, color: Int, size: Float, onClick: (() -> Unit)?): TextView =
        TextView(context).apply {
            text = t
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(8), 0)
            if (onClick != null && t.isNotEmpty()) {
                setBackgroundResource(R.drawable.ivol_toolbar_button_bg)
                setOnClickListener { onClick() }
            }
        }

    companion object {

        @JvmStatic var current: IvolAiSuggestView? = null
            private set

        /** Height to add to the keyboard insets (0 when hidden). */
        @JvmStatic fun visibleHeight(): Int {
            val v = current ?: return 0
            return if (v.visibility == VISIBLE && v.isShown) v.height else 0
        }
    }
}

/**
 * IVOL (experimental): the AI continuation as tightly spaced words. Drag a finger over the
 * words: the touched range lights up, lifting the finger inserts exactly those words.
 * A plain tap inserts the single word under the finger.
 */
class IvolPhraseSelectView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * resources.displayMetrics.scaledDensity
        color = context.getColor(R.color.ivol_t_text)
    }
    private val selPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.ivol_t_selection)
    }
    private val padH = 8 * density
    private val padV = 6 * density
    private val lineH = 30 * density
    private val radius = 8 * density

    private var words: List<String> = emptyList()
    private val boxes = ArrayList<android.graphics.RectF>() // per word, includes half gaps
    private val lineOf = ArrayList<Int>()
    private var selA = -1
    private var selB = -1

    var onPick: ((String) -> Unit)? = null

    fun setPhrase(text: String) {
        val w = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (w == words) return
        words = w
        selA = -1; selB = -1
        requestLayout(); invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        boxes.clear(); lineOf.clear()
        val space = paint.measureText(" ")
        var x = padH
        var line = 0
        val maxX = width - padH
        for (w in words) {
            val ww = paint.measureText(w)
            if (x > padH && x + ww > maxX) { line++; x = padH }
            val top = padV + line * lineH
            boxes.add(android.graphics.RectF(x - space / 2, top, x + ww + space / 2, top + lineH))
            lineOf.add(line)
            x += ww + space
        }
        val lines = if (words.isEmpty()) 1 else line + 1
        setMeasuredDimension(width, (padV * 2 + lines * lineH).toInt())
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val lo = minOf(selA, selB)
        val hi = maxOf(selA, selB)
        if (lo >= 0) {
            // One continuous highlight per line for the selected range.
            var i = lo
            while (i <= hi) {
                val ln = lineOf[i]
                var j = i
                while (j + 1 <= hi && lineOf[j + 1] == ln) j++
                val r = android.graphics.RectF(boxes[i].left, boxes[i].top + 2 * density,
                    boxes[j].right, boxes[j].bottom - 2 * density)
                canvas.drawRoundRect(r, radius, radius, selPaint)
                i = j + 1
            }
        }
        val fm = paint.fontMetrics
        val space = paint.measureText(" ")
        for (k in words.indices) {
            val b = boxes[k]
            val baseline = b.centerY() - (fm.ascent + fm.descent) / 2
            canvas.drawText(words[k], b.left + space / 2, baseline, paint)
        }
    }

    private fun indexAt(x: Float, y: Float): Int {
        if (words.isEmpty()) return -1
        val maxLine = lineOf.last()
        val ln = ((y - padV) / lineH).toInt().coerceIn(0, maxLine)
        var best = -1
        var bestD = Float.MAX_VALUE
        for (k in words.indices) {
            if (lineOf[k] != ln) continue
            val b = boxes[k]
            val d = if (x < b.left) b.left - x else if (x > b.right) x - b.right else 0f
            if (d < bestD) { bestD = d; best = k }
        }
        return best
    }

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (words.isEmpty()) return false
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                selA = indexAt(e.x, e.y); selB = selA
                invalidate()
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val i = indexAt(e.x, e.y)
                if (i >= 0 && i != selB) { selB = i; invalidate() }
            }
            android.view.MotionEvent.ACTION_UP -> {
                val lo = minOf(selA, selB)
                val hi = maxOf(selA, selB)
                selA = -1; selB = -1
                invalidate()
                if (lo >= 0) onPick?.invoke(words.subList(lo, hi + 1).joinToString(" "))
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                selA = -1; selB = -1
                invalidate()
            }
        }
        return true
    }
}
