package com.android.inputmethod.latin.ivol

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.preference.PreferenceManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.android.inputmethod.latin.settings.Settings
import com.android.inputmethod.latin.settings.SettingsActivity

/** IVOL: one simple settings screen (look, vibration, AI model connection, wand prompts). */
class IvolSettingsActivity : Activity() {

    companion object {
        const val EXTRA_SCROLL_TO_AI = "scroll_to_ai"
        const val EXTRA_INSTALL_UPDATE = "install_update"
    }

    private var scrollView: ScrollView? = null
    private var aiHeader: View? = null
    private var updateStatusView: TextView? = null
    private var updatesHeader: View? = null
    private var updatesOpen: (() -> Unit)? = null
    private var aiOpen: (() -> Unit)? = null
    private var langsBox: LinearLayout? = null
    private var extBox: LinearLayout? = null
    private var voiceBox: LinearLayout? = null
    private var translateBox: LinearLayout? = null

    // Themed colors (light / dark from IvolTheme, applied in attachBaseContext).
    private val bg by lazy { getColor(com.android.inputmethod.latin.R.color.ivol_t_bg) }
    private val card by lazy { getColor(com.android.inputmethod.latin.R.color.ivol_t_card) }
    private val cText by lazy { getColor(com.android.inputmethod.latin.R.color.ivol_t_text) }
    private val sub by lazy { getColor(com.android.inputmethod.latin.R.color.ivol_t_sub) }
    private val accent by lazy { getColor(com.android.inputmethod.latin.R.color.ivol_t_accent) }
    private val onAccent by lazy { getColor(com.android.inputmethod.latin.R.color.ivol_t_on_accent) }
    private var dark = true
    private val dialogTheme get() =
        if (dark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

    private val seekBars = ArrayList<Pair<SeekBar, () -> Unit>>()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        dark = IvolTheme.isDark(newBase, newBase.resources.configuration)
        applyOverrideConfiguration(IvolTheme.overrideConfig(newBase, newBase.resources.configuration))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(if (dark) android.R.style.Theme_DeviceDefault_NoActionBar
            else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (!dark) {
            var flags = window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (android.os.Build.VERSION.SDK_INT >= 26) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = flags
        }
        IvolPrefs.init(this)
        setContentView(build())
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_SCROLL_TO_AI, false) == true) scrollToAi()
        // Came from the update icon: show the update block and the "What's new" sheet.
        if (intent?.getBooleanExtra(EXTRA_INSTALL_UPDATE, false) == true) {
            scrollToUpdates()
            askUpdate()
        }
    }

    private fun scrollToUpdates() {
        updatesOpen?.invoke()
        val sv = scrollView ?: return
        sv.post { updatesHeader?.let { sv.smoothScrollTo(0, it.top) } }
    }

    override fun onResume() {
        super.onResume()
        IvolUpdater.listener = { s -> runOnUiThread { updateStatusView?.text = s } }
        IvolUpdater.onUpdateFound = { v, notes -> if (!isFinishing) showUpdateSheet(v, notes) }
        IvolLanguages.listener = Runnable { runOnUiThread { refreshLanguages() } }
        GigaAmVoice.settingsListener = Runnable { refreshVoice() }
        IvolLlm.settingsListener = Runnable { refreshTranslate() }
        refreshLanguages()
        refreshVoice()
        refreshTranslate()
        updateStatusView?.text = updateStatusText()
        // Back from "allow installing apps": continue the update the user started.
        if (IvolUpdater.pendingInstall && (android.os.Build.VERSION.SDK_INT < 26 ||
                packageManager.canRequestPackageInstalls())) {
            IvolUpdater.checkNow(this, true)
        }
    }

    override fun onPause() {
        super.onPause()
        IvolUpdater.listener = null
        IvolUpdater.onUpdateFound = null
        IvolLanguages.listener = null
        GigaAmVoice.settingsListener = null
        IvolLlm.settingsListener = null
    }

    private fun scrollToAi() {
        aiOpen?.invoke()
        val sv = scrollView ?: return
        sv.post { aiHeader?.let { sv.smoothScrollTo(0, it.top) } }
    }

    // ---------------- Accordion: tap a header to open / close its block ----------------

    private class Section(val header: View, val body: LinearLayout, val open: () -> Unit)

    private fun section(
        root: LinearLayout, title: String, open: Boolean = false, onOpen: (() -> Unit)? = null,
    ): Section {
        val arrow = TextView(this).apply { setTextColor(accent); textSize = 16f }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@IvolSettingsActivity).apply {
                text = title
                setTextColor(cText)
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(arrow)
        }
        cardOf(header)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), 0, dp(6), dp(10))
        }
        fun set(o: Boolean) {
            body.visibility = if (o) View.VISIBLE else View.GONE
            arrow.text = if (o) "▲" else "▼"
            if (o) onOpen?.invoke()
        }
        header.setOnClickListener { set(body.visibility != View.VISIBLE) }
        set(open)
        root.addView(header)
        root.addView(body)
        return Section(header, body) { if (body.visibility != View.VISIBLE) set(true) }
    }

    private fun build(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        // Title row: [Настройки клавиатуры .......... (update icon)].
        // The icon = check + install the update right away, no scrolling down.
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
            addView(TextView(this@IvolSettingsActivity).apply {
                setText("Настройки клавиатуры")
                setTextColor(cText)
                textSize = 22f
                typeface = Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(android.widget.ImageButton(this@IvolSettingsActivity).apply {
                setImageResource(com.android.inputmethod.latin.R.drawable.ivol_ic_update)
                setColorFilter(accent)
                setBackgroundResource(com.android.inputmethod.latin.R.drawable.ivol_toolbar_button_bg)
                scaleType = android.widget.ImageView.ScaleType.CENTER
                contentDescription = "Обновить"
                setOnClickListener {
                    scrollToUpdates()
                    askUpdate()
                }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
        })

        // Theme: always visible at the top (light / dark / as the system).
        root.addView(cardOf(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@IvolSettingsActivity).apply {
                setText("Тема")
                setTextColor(cText)
                textSize = 16f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@IvolSettingsActivity).apply {
                text = IvolTheme.label(this@IvolSettingsActivity) + "  ▾"
                setTextColor(accent)
                textSize = 16f
            })
            setOnClickListener { pickTheme() }
        }))

        // A newer version is known (or we came from the update icon): updates block goes first, open.
        val updatesFirst = IvolUpdater.availableVersion(this) != null ||
            intent?.getBooleanExtra(EXTRA_INSTALL_UPDATE, false) == true
        if (updatesFirst) buildUpdates(root, true)

        // Preview field: keeps our keyboard open, it rebuilds live while sliders move.
        val preview = EditText(this).apply {
            hint = "Попробуй напечатать здесь"
            setHintTextColor(sub)
            setTextColor(cText)
            textSize = 16f
            isSingleLine = true
        }
        val look = section(root, "Внешний вид и вибрация") {
            // Opening the block shows the keyboard so the sliders can be seen in action.
            preview.post {
                preview.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                    ?.showSoftInput(preview, 0)
            }
        }.body
        look.addView(cardOf(preview))

        val p = IvolPrefs.prefs(this)
        look.addView(slider("Высота клавиатуры", IvolPrefs.KEY_HEIGHT, 80, 130,
            p.getInt(IvolPrefs.KEY_HEIGHT, IvolPrefs.HEIGHT_DEFAULT), IvolPrefs.HEIGHT_DEFAULT) { "$it%" })
        look.addView(slider("Ширина клавиш", IvolPrefs.KEY_WIDTH, 0, 100,
            p.getInt(IvolPrefs.KEY_WIDTH, IvolPrefs.WIDTH_DEFAULT), IvolPrefs.WIDTH_DEFAULT) { "$it" })
        look.addView(slider("Скругление углов", IvolPrefs.KEY_CORNER, 0, 16,
            p.getInt(IvolPrefs.KEY_CORNER, IvolPrefs.CORNER_DEFAULT), IvolPrefs.CORNER_DEFAULT) { "$it dp" })

        // Permanent number row above the letters (off by default).
        look.addView(cardOf(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@IvolSettingsActivity).apply {
                setText("Ряд цифр")
                setTextColor(cText)
                textSize = 16f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Switch(this@IvolSettingsActivity).apply {
                isChecked = p.getBoolean(IvolPrefs.KEY_NUMBER_ROW, false)
                setOnCheckedChangeListener { _, on ->
                    p.edit().putBoolean(IvolPrefs.KEY_NUMBER_ROW, on).apply()
                }
            })
        }))

        // Dynamic key hit targets: near a key border the more likely next letter wins.
        look.addView(cardOf(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@IvolSettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@IvolSettingsActivity).apply {
                    setText("Умное попадание по клавишам")
                    setTextColor(cText)
                    textSize = 16f
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Switch(this@IvolSettingsActivity).apply {
                    isChecked = p.getBoolean(IvolPrefs.KEY_SMART_TOUCH, true)
                    setOnCheckedChangeListener { _, on ->
                        p.edit().putBoolean(IvolPrefs.KEY_SMART_TOUCH, on).apply()
                    }
                })
            })
            addView(TextView(this@IvolSettingsActivity).apply {
                setText("Если палец попал на границу двух букв, засчитывается та, что вероятнее по смыслу слова. Клавиши визуально не меняются, центр клавиши всегда срабатывает как есть.")
                setTextColor(sub)
                textSize = 13f
                setPadding(0, dp(4), 0, 0)
            })
        }))

        // Vibration: AOSP preference, read by SettingsValues.
        val dprefs = PreferenceManager.getDefaultSharedPreferences(this)
        look.addView(cardOf(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@IvolSettingsActivity).apply {
                setText("Вибрация при нажатии")
                setTextColor(cText)
                textSize = 16f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Switch(this@IvolSettingsActivity).apply {
                isChecked = Settings.readVibrationEnabled(dprefs, resources)
                setOnCheckedChangeListener { _, on ->
                    dprefs.edit().putBoolean(IvolPrefs.AOSP_VIBRATE, on).apply()
                }
            })
        }))
        look.addView(slider("Сила вибрации", IvolPrefs.KEY_VIBRO, 1, 100,
            p.getInt(IvolPrefs.KEY_VIBRO, IvolPrefs.VIBRO_DEFAULT), IvolPrefs.VIBRO_DEFAULT,
            onStop = {
                // Let the user feel the new strength right away.
                IvolPrefs.vibrate(getSystemService(VIBRATOR_SERVICE) as? android.os.Vibrator)
            }) { "$it%" })

        look.addView(TextView(this).apply {
            setText("Клавиатура внизу меняется сразу, пока двигаешь ползунки.")
            setTextColor(sub)
            textSize = 13f
            setPadding(dp(4), dp(8), dp(4), dp(16))
        })

        look.addView(button("Сбросить", false) {
            p.edit()
                .putInt(IvolPrefs.KEY_HEIGHT, IvolPrefs.HEIGHT_DEFAULT)
                .putInt(IvolPrefs.KEY_WIDTH, IvolPrefs.WIDTH_DEFAULT)
                .putInt(IvolPrefs.KEY_CORNER, IvolPrefs.CORNER_DEFAULT)
                .putInt(IvolPrefs.KEY_VIBRO, IvolPrefs.VIBRO_DEFAULT)
                .apply()
            seekBars.forEach { it.second() }
        })
        buildVoice(root)
        buildLanguages(root)
        buildAi(root)
        buildExperimental(root)
        if (!updatesFirst) buildUpdates(root, false)

        root.addView(button("Расширенные настройки", false) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        root.addView(button("Готово", true) { finish() })

        return ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(root)
            scrollView = this
        }
    }

    // ---------------- AI: model connection + wand prompts ----------------

    private fun buildAi(root: LinearLayout) {
        val ap = IvolAiPrefs.prefs(this)

        val conn = section(root, "Подключение модели")
        aiHeader = conn.header
        aiOpen = conn.open
        conn.body.addView(note("Свой сервер в формате OpenAI. Им пользуется волшебная палочка " +
            "на панели клавиатуры. Ключ хранится только на телефоне."))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label("Адрес сервера"))
        box.addView(field(ap.getString(IvolAiPrefs.KEY_BASE_URL, "")!!, IvolAiPrefs.URL_HINT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI) {
            ap.edit().putString(IvolAiPrefs.KEY_BASE_URL, it.trim()).apply()
        })
        box.addView(label("Ключ API"))
        box.addView(field(ap.getString(IvolAiPrefs.KEY_API_KEY, "")!!, "sk-…",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) {
            ap.edit().putString(IvolAiPrefs.KEY_API_KEY, it.trim()).apply()
        })

        box.addView(label("Модель"))
        val modelField = field(ap.getString(IvolAiPrefs.KEY_MODEL, "")!!, "выбери из списка или впиши",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) {
            ap.edit().putString(IvolAiPrefs.KEY_MODEL, it.trim()).apply()
        }
        box.addView(modelField)
        box.addView(smallButton("Выбрать модель с сервера") { pickModel(modelField) })

        box.addView(label("Уровень размышлений"))
        val reasoningView = TextView(this).apply {
            setTextColor(accent)
            textSize = 16f
            setPadding(0, dp(6), 0, dp(6))
            text = IvolAiPrefs.reasoningLabel(this@IvolSettingsActivity) + "  ▾"
        }
        reasoningView.setOnClickListener {
            val cur = IvolAiPrefs.REASONING_VALUES.indexOf(IvolAiPrefs.reasoning(this)).coerceAtLeast(0)
            AlertDialog.Builder(this, dialogTheme)
                .setTitle("Уровень размышлений")
                .setSingleChoiceItems(IvolAiPrefs.REASONING_LABELS, cur) { d, which ->
                    ap.edit().putString(IvolAiPrefs.KEY_REASONING, IvolAiPrefs.REASONING_VALUES[which]).apply()
                    reasoningView.text = IvolAiPrefs.REASONING_LABELS[which] + "  ▾"
                    d.dismiss()
                }
                .show()
        }
        box.addView(reasoningView)
        box.addView(note("Если модель не поддерживает размышления, оставь «не отправлять».", 0))
        conn.body.addView(cardOf(box))

        val tr = section(root, "Кнопка перевода").body
        tr.addView(cardOf(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(LinearLayout(this@IvolSettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@IvolSettingsActivity).apply {
                    text = "Тап — перевод через нейросеть"; setTextColor(cText); textSize = 16f
                })
                addView(TextView(this@IvolSettingsActivity).apply {
                    text = "Выключено — тап переводит на телефоне. Зажатие кнопки всегда даёт выбор LOCAL / LLM."
                    setTextColor(sub); textSize = 13f
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Switch(this@IvolSettingsActivity).apply {
                isChecked = IvolAiPrefs.translateTapLlm(this@IvolSettingsActivity)
                setOnCheckedChangeListener { _, on ->
                    ap.edit().putBoolean(IvolAiPrefs.KEY_TRANSLATE_TAP_LLM, on).apply()
                }
            })
        }))

        // On-device translator: ML Kit or the downloadable Hy-MT2 model.
        tr.addView(cardOf(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Переводчик на телефоне"))
            addView(LinearLayout(this@IvolSettingsActivity).apply {
                orientation = LinearLayout.VERTICAL
                translateBox = this
            })
        }))
        refreshTranslate()

        // Extra target languages: their flags appear in the long-press popup (model translation).
        val langsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        langsBox.addView(label("Дополнительные языки перевода"))
        fun langsText(): String {
            val l = IvolAiPrefs.extraLangs(this)
            return (if (l.isEmpty()) "не выбраны" else l.joinToString(", ") { it.flag + " " + it.label }) + "  ▾"
        }
        val langsView = TextView(this).apply {
            setTextColor(accent)
            textSize = 16f
            setPadding(0, dp(6), 0, dp(6))
            text = langsText()
        }
        langsView.setOnClickListener {
            val all = IvolAiPrefs.TARGET_LANGS
            val chosen = IvolAiPrefs.extraLangs(this).map { it.code }.toSet()
            val checked = BooleanArray(all.size) { all[it].code in chosen }
            AlertDialog.Builder(this, dialogTheme)
                .setTitle("Дополнительные языки")
                .setMultiChoiceItems(all.map { it.flag + "  " + it.label }.toTypedArray(), checked) { _, which, on ->
                    checked[which] = on
                }
                .setPositiveButton("Готово") { _, _ ->
                    IvolAiPrefs.setExtraLangs(this, all.filterIndexed { i, _ -> checked[i] }.map { it.code })
                    langsView.text = langsText()
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
        langsBox.addView(langsView)
        langsBox.addView(note("Флаги выбранных языков появятся в меню при зажатии кнопки перевода. " +
            "Нажал на флаг — нейросеть переводит текст на этот язык.", 0))
        tr.addView(cardOf(langsBox))

        val wand = section(root, "Кнопки волшебной палочки").body
        wand.addView(note("У каждой кнопки свой промт: что модель делает с текстом. " +
            "Меняй под себя. Пустое поле — промт по умолчанию."))
        for (action in IvolAiPrefs.ACTIONS) {
            val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            b.addView(TextView(this).apply {
                text = action.label
                setTextColor(cText)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
            })
            val promptField = field(IvolAiPrefs.prompt(this, action), action.defaultPrompt,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, multiLine = true) {
                ap.edit().putString(action.promptKey, it).apply()
            }
            b.addView(promptField)
            b.addView(smallButton("Вернуть промт по умолчанию") {
                ap.edit().remove(action.promptKey).apply()
                promptField.setText(action.defaultPrompt)
            })
            wand.addView(cardOf(b))
        }
    }

    // ---------------- Experimental: live AI suggestions ----------------

    private fun buildExperimental(root: LinearLayout) {
        val ap = IvolAiPrefs.prefs(this)
        val body = section(root, "Экспериментальное").body
        body.addView(note("Подсказки от модели из «Подключение модели». Появляются строкой над " +
            "словами после короткой паузы в наборе. Каждая подсказка — запрос к серверу, " +
            "поэтому выбери быструю модель без размышлений."))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun toggle(title: String, hint: String, key: String) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
                addView(LinearLayout(this@IvolSettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@IvolSettingsActivity).apply {
                        text = title; setTextColor(cText); textSize = 16f
                    })
                    addView(TextView(this@IvolSettingsActivity).apply {
                        text = hint; setTextColor(sub); textSize = 13f
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Switch(this@IvolSettingsActivity).apply {
                    isChecked = ap.getBoolean(key, false)
                    setOnCheckedChangeListener { _, on -> ap.edit().putBoolean(key, on).apply() }
                })
            })
        }
        toggle("Слова от нейросети", "Три следующих слова — строкой над подсказками", IvolAiPrefs.KEY_SUGGEST_WORDS)
        toggle("Продолжение фразы", "Веди пальцем по словам — вставятся выбранные; ✦ — вся фраза",
            IvolAiPrefs.KEY_SUGGEST_PHRASE)

        box.addView(label("Модель для подсказок"))
        val modelField = field(ap.getString(IvolAiPrefs.KEY_SUGGEST_MODEL, "")!!,
            "пусто — как у волшебной палочки",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) {
            ap.edit().putString(IvolAiPrefs.KEY_SUGGEST_MODEL, it.trim()).apply()
        }
        box.addView(modelField)
        box.addView(smallButton("Выбрать модель с сервера") { pickModel(modelField) })
        box.addView(note("Размышления для подсказок не отправляются.", 0))
        body.addView(cardOf(box))

        val pb = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pb.addView(TextView(this).apply {
            text = "Промт подсказок"; setTextColor(cText); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
        })
        val promptField = field(IvolAiPrefs.suggestPrompt(this), IvolAiPrefs.DEFAULT_SUGGEST_PROMPT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, multiLine = true) {
            ap.edit().putString(IvolAiPrefs.KEY_SUGGEST_PROMPT, it).apply()
        }
        pb.addView(promptField)
        pb.addView(smallButton("Вернуть промт по умолчанию") {
            ap.edit().remove(IvolAiPrefs.KEY_SUGGEST_PROMPT).apply()
            promptField.setText(IvolAiPrefs.DEFAULT_SUGGEST_PROMPT)
        })
        pb.addView(note("Модель должна вернуть JSON: {\"words\":[…],\"phrase\":\"…\"}.", 0))
        body.addView(cardOf(pb))
    }

    // ---------------- Voice input model ----------------

    private fun buildVoice(root: LinearLayout) {
        val body = section(root, "Голосовой ввод").body
        body.addView(note("Кнопка микрофона: зажми и говори — текст готов, когда отпустишь; " +
            "или просто тапни и отпусти — запись пойдёт сама, а повторный тап по микрофону или пробелу " +
            "завершит диктовку (пока идёт запись, остальные клавиши не нажимаются; длинная диктовка " +
            "дублируется в историю буфера)."))
        body.addView(note("Модель распознаёт речь прямо на телефоне. Выбери, какой пользоваться; " +
            "ненужную можно удалить, чтобы не занимала место."))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        voiceBox = box
        body.addView(cardOf(box))
        refreshVoice()
    }

    private var lastVoiceKey = ""

    private fun refreshVoice() {
        val box = voiceBox ?: return
        val downloading = GigaAmVoice.downloadingId
        val selected = GigaAmVoice.selected(this).id
        // Progress ticks come very often: during a download rebuild only when the visible state changes.
        val key = "$downloading:${GigaAmVoice.downloadProgress}:$selected"
        if (downloading != null && box.childCount > 0 && key == lastVoiceKey) return
        lastVoiceKey = key
        box.removeAllViews()
        for (e in GigaAmVoice.ENGINES) {
            val installed = GigaAmVoice.isInstalled(this, e)
            val used = GigaAmVoice.usedBytes(this, e)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val radio = android.widget.RadioButton(this).apply {
                id = View.generateViewId()
                isChecked = e.id == selected
                buttonTintList = android.content.res.ColorStateList.valueOf(accent)
                setOnClickListener { GigaAmVoice.select(this@IvolSettingsActivity, e.id) }
            }
            row.addView(radio)
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = e.title
                setTextColor(cText)
                textSize = 16f
            })
            texts.addView(TextView(this).apply {
                text = e.subtitle + " · " + when {
                    downloading == e.id -> "скачивается ${GigaAmVoice.downloadProgress}%"
                    installed -> "скачана, ${GigaAmVoice.mb(used)}"
                    used > 0 -> "скачана частично (${GigaAmVoice.mb(used)} из ${GigaAmVoice.mb(e.size)})"
                    else -> "не скачана, ${GigaAmVoice.mb(e.size)}"
                }
                setTextColor(sub)
                textSize = 12f
            })
            texts.setOnClickListener { radio.performClick() }
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            when {
                downloading == e.id -> {}
                installed || used > 0 -> row.addView(smallButton("Удалить") { confirmDeleteVoice(e) }.apply {
                    setPadding(dp(12), dp(8), 0, dp(8))
                })
                else -> row.addView(smallButton("Скачать") {
                    GigaAmVoice.download(this@IvolSettingsActivity, e.id)
                }.apply { setPadding(dp(12), dp(8), 0, dp(8)) })
            }
            box.addView(row)
        }
    }

    private fun confirmDeleteVoice(e: GigaAmVoice.Engine) {
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Удалить ${e.title}?")
            .setMessage("Освободится ${GigaAmVoice.mb(GigaAmVoice.usedBytes(this, e))}. " +
                "Если снова выбрать эту модель, она скачается заново при нажатии на микрофон.")
            .setPositiveButton("Удалить") { _, _ -> GigaAmVoice.delete(this, e.id) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------------- On-device translator ----------------

    private fun refreshTranslate() {
        val box = translateBox ?: return
        box.removeAllViews()
        val chosen = IvolLlm.selected(this)
        box.addView(translatorRow("Google ML Kit", "Быстрый · словари ~30 МБ на язык", chosen == null, null) {
            IvolLlm.select(this, null)
        })
        for (m in IvolLlm.MODELS) {
            if (!IvolLlm.isSupported(m)) continue
            val installed = IvolLlm.isInstalled(this, m)
            val used = IvolLlm.usedBytes(this, m)
            val downloading = IvolLlm.downloadingId == m.id
            val status = when {
                downloading -> "скачивается ${IvolLlm.downloadProgress}%"
                installed -> "скачана, ${GigaAmVoice.mb(used)}"
                used > 0 -> "скачана частично (${GigaAmVoice.mb(used)} из ${GigaAmVoice.mb(m.size)})"
                else -> "не скачана, ${GigaAmVoice.mb(m.size)}"
            }
            val action = when {
                downloading -> null
                installed || (used > 0 && m != chosen) -> smallButton("Удалить") { confirmDeleteTranslator(m) }
                else -> smallButton("Скачать") { chooseTranslator(m) }
            }
            box.addView(translatorRow(m.title, "${m.info} · $status", m == chosen, action) { chooseTranslator(m) })
        }
    }

    /** Only one Hy-MT2 build is kept: ask before a downloaded one is replaced. */
    private fun chooseTranslator(m: IvolLlm.Model) {
        val other = IvolLlm.MODELS.firstOrNull { it != m && IvolLlm.isInstalled(this, it) }
        if (other == null) { IvolLlm.select(this, m); return }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Перейти на ${m.title}?")
            .setMessage("${other.title} удалится (${GigaAmVoice.mb(other.size)}), " +
                "${m.title} скачается (${GigaAmVoice.mb(m.size)}). Пока идёт загрузка, переводит Google.")
            .setPositiveButton("Перейти") { _, _ -> IvolLlm.select(this, m) }
            .setNegativeButton("Отмена", null)
            .setOnDismissListener { refreshTranslate() }
            .show()
    }

    private fun translatorRow(
        title: String, info: String, checked: Boolean, action: View?, onSelect: () -> Unit,
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
        val radio = android.widget.RadioButton(this@IvolSettingsActivity).apply {
            isChecked = checked
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnClickListener { onSelect() }
        }
        addView(radio)
        addView(LinearLayout(this@IvolSettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@IvolSettingsActivity).apply {
                text = title; setTextColor(cText); textSize = 16f
            })
            addView(TextView(this@IvolSettingsActivity).apply {
                text = info; setTextColor(sub); textSize = 12f
            })
            setOnClickListener { radio.performClick() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) addView(action.apply { setPadding(dp(12), dp(8), 0, dp(8)) })
    }

    private fun confirmDeleteTranslator(m: IvolLlm.Model) {
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Удалить ${m.title}?")
            .setMessage("Освободится ${GigaAmVoice.mb(IvolLlm.usedBytes(this, m))}. Переводить будет Google ML Kit.")
            .setPositiveButton("Удалить") { _, _ -> IvolLlm.delete(this, m) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------------- Keyboard languages ----------------

    private fun buildLanguages(root: LinearLayout) {
        val body = section(root, "Языки").body
        body.addView(note("Глобус на клавиатуре переключает только включённые языки. " +
            "Словарь подсказок для нового языка скачивается с GitHub при включении. " +
            "Эти же языки появляются при переводе."))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        langsBox = box
        body.addView(cardOf(box))
        val ext = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        extBox = ext
        body.addView(cardOf(ext))
        body.addView(note("Дополнительные словари — большие словари для русского и английского " +
            "(Helium314/aosp-dictionaries, CC BY 4.0): больше форм слов и подсказки следующего слова. " +
            "Заменяют встроенный словарь языка, пока включены."))
        refreshLanguages()
    }

    private fun refreshLanguages() {
        val box = langsBox ?: return
        box.removeAllViews()
        val enabled = IvolLanguages.enabled(this)
        for (loc in enabled) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = IvolLanguages.displayName(loc)
                setTextColor(cText)
                textSize = 16f
            })
            texts.addView(TextView(this).apply {
                text = IvolLanguages.status(this@IvolSettingsActivity, loc)
                setTextColor(sub)
                textSize = 12f
            })
            if (IvolLanguages.needsDownload(this, loc)) {
                texts.setOnClickListener { IvolLanguages.download(this, loc) }
            }
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Switch(this).apply {
                isChecked = true
                isEnabled = enabled.size > 1 // at least one language stays on
                setOnCheckedChangeListener { _, on ->
                    if (!on) IvolLanguages.setEnabled(this@IvolSettingsActivity, loc, false)
                }
            })
            box.addView(row)
        }
        box.addView(smallButton("+ Добавить язык") { pickLanguage() })
        refreshExtended()
    }

    /** "Дополнительный словарь" for Russian and English: big downloadable word lists instead of the built-in ones. */
    private fun refreshExtended() {
        val box = extBox ?: return
        box.removeAllViews()
        for (e in IvolLanguages.EXTENDED) {
            val lang = e.lang
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = e.title
                setTextColor(cText)
                textSize = 16f
            })
            texts.addView(TextView(this).apply {
                text = IvolLanguages.extendedStatus(this@IvolSettingsActivity, lang)
                setTextColor(sub)
                textSize = 12f
            })
            val on = IvolLanguages.isExtendedOn(this, lang)
            if (on && !IvolLanguages.isExtendedInstalled(this, lang)) {
                texts.setOnClickListener { IvolLanguages.retryExtended(this, lang) }
            }
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Switch(this).apply {
                isChecked = on
                setOnCheckedChangeListener { _, checked ->
                    IvolLanguages.setExtended(this@IvolSettingsActivity, lang, checked)
                }
            })
            box.addView(row)
        }
    }

    private fun pickLanguage() {
        val enabled = IvolLanguages.enabled(this)
        val ru = java.text.Collator.getInstance(java.util.Locale("ru"))
        val locs = IvolLanguages.locales(this).filter { it !in enabled }
            .sortedWith(compareBy(ru) { IvolLanguages.displayName(it) })
        if (locs.isEmpty()) return
        val labels = locs.map { loc ->
            val d = IvolLanguages.dictFor(loc)
            IvolLanguages.displayName(loc) + when {
                IvolLanguages.hasBuiltInDict(loc) -> ""
                d != null -> "  · " + IvolLanguages.mb(d.size)
                else -> "  · без подсказок"
            }
        }.toTypedArray()
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Добавить язык")
            .setItems(labels) { d, which ->
                IvolLanguages.setEnabled(this, locs[which], true)
                d.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------------- Updates from GitHub Releases ----------------

    private fun updateStatusText(): String {
        if (IvolUpdater.lastStatus.isNotEmpty()) return IvolUpdater.lastStatus
        val available = IvolUpdater.availableVersion(this)
        if (available != null) return "Есть версия $available — нажми «Проверить и обновить»"
        return "Установлена версия " + IvolUpdater.currentVersion()
    }

    /** Known newer version → "What's new" sheet right away; otherwise check GitHub first. */
    private fun askUpdate() {
        val v = IvolUpdater.availableVersion(this)
        val notes = IvolUpdater.availableNotes(this)
        if (v != null && notes != null && IvolUpdater.canInstall(this)) showUpdateSheet(v, notes)
        else IvolUpdater.checkNow(this)
    }

    /** "What's new": release notes + Update / Later. Nothing is downloaded before "Update". */
    private fun showUpdateSheet(version: String, notes: String) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(TextView(this@IvolSettingsActivity).apply {
                text = "Сейчас ${IvolUpdater.currentVersion()} → новая $version"
                setTextColor(sub)
                textSize = 13f
                setPadding(0, 0, 0, dp(10))
            })
            addView(TextView(this@IvolSettingsActivity).apply {
                text = notes.ifBlank { "Описание изменений не указано." }
                setTextColor(cText)
                textSize = 15f
                setLineSpacing(dp(3).toFloat(), 1f)
            })
        }
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Что нового в $version")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("Обновить") { _, _ -> IvolUpdater.checkNow(this, true) }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun buildUpdates(root: LinearLayout, open: Boolean) {
        val s = section(root, "Обновления", open)
        updatesHeader = s.header
        updatesOpen = s.open
        val body = s.body
        body.addView(note("Раз в день, пока ты печатаешь, клавиатура смотрит релизы на GitHub " +
            "(${IvolUpdater.REPO}). Если вышла новая версия, справа на панели появится значок " +
            "обновления. Обновление ставится только по нажатию, настройки и словарь сохраняются."))

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@IvolSettingsActivity).apply {
                setText("Проверять автоматически")
                setTextColor(cText)
                textSize = 16f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Switch(this@IvolSettingsActivity).apply {
                isChecked = IvolUpdater.isAutoEnabled(this@IvolSettingsActivity)
                setOnCheckedChangeListener { _, on ->
                    IvolUpdater.setAutoEnabled(this@IvolSettingsActivity, on)
                }
            })
        })
        val status = TextView(this).apply {
            setTextColor(sub)
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
            text = updateStatusText()
        }
        updateStatusView = status
        box.addView(status)
        box.addView(smallButton("Проверить и обновить") { askUpdate() })
        body.addView(cardOf(box))
    }

    /** Light / dark / system. The keyboard rebuilds live; this screen re-creates itself. */
    private fun pickTheme() {
        val cur = IvolTheme.VALUES.indexOf(IvolTheme.mode(this)).coerceAtLeast(0)
        AlertDialog.Builder(this, dialogTheme)
            .setTitle("Тема")
            .setSingleChoiceItems(IvolTheme.LABELS, cur) { d, which ->
                d.dismiss()
                if (which == cur) return@setSingleChoiceItems
                IvolTheme.setMode(this, IvolTheme.VALUES[which])
                recreate()
            }
            .show()
    }

    private fun pickModel(target: EditText) {
        Toast.makeText(this, "Загружаю список моделей…", Toast.LENGTH_SHORT).show()
        Thread {
            val res = try { Result.success(IvolAi.listModels(this)) } catch (e: Throwable) { Result.failure(e) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val models = res.getOrNull()
                if (models == null) {
                    Toast.makeText(this, "Не удалось получить модели: " +
                        (res.exceptionOrNull()?.let { IvolAi.friendlyError(it) } ?: "ошибка"), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                if (models.isEmpty()) {
                    Toast.makeText(this, "Сервер вернул пустой список — впиши модель вручную",
                        Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val arr = models.toTypedArray()
                AlertDialog.Builder(this, dialogTheme)
                    .setTitle("Модель")
                    .setSingleChoiceItems(arr, arr.indexOf(target.text.toString().trim())) { d, which ->
                        target.setText(arr[which]) // the watcher saves it
                        d.dismiss()
                    }
                    .show()
            }
        }.start()
    }

    private fun note(t: String, bottom: Int = 10): View = TextView(this).apply {
        text = t
        setTextColor(sub)
        textSize = 13f
        setPadding(dp(4), dp(2), dp(4), dp(bottom))
    }

    private fun label(t: String): View = TextView(this).apply {
        text = t
        setTextColor(sub)
        textSize = 13f
        setPadding(0, dp(10), 0, 0)
    }

    private fun field(
        value: String, hintText: String, type: Int, multiLine: Boolean = false,
        onChange: (String) -> Unit,
    ): EditText = EditText(this).apply {
        setText(value)
        hint = hintText
        setHintTextColor(sub)
        setTextColor(cText)
        textSize = 15f
        inputType = type
        if (multiLine) {
            isSingleLine = false
            minLines = 3
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
        } else {
            isSingleLine = true
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { onChange(s?.toString() ?: "") }
        })
    }

    private fun smallButton(t: String, onClick: () -> Unit): View = TextView(this).apply {
        text = t
        setTextColor(accent)
        textSize = 14f
        setPadding(0, dp(8), 0, dp(4))
        setOnClickListener { onClick() }
    }

    private fun slider(
        title: String, key: String, min: Int, max: Int, value: Int, def: Int,
        onStop: (() -> Unit)? = null,
        fmt: (Int) -> String,
    ): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(TextView(this).apply {
            setText(title); setTextColor(cText); textSize = 16f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(this).apply { setTextColor(accent); textSize = 16f }
        head.addView(valueView)
        box.addView(head)
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            setPadding(dp(4), dp(12), dp(4), dp(4))
        }
        valueView.text = fmt(sb.progress + min)
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, prog: Int, fromUser: Boolean) {
                valueView.text = fmt(prog + min)
                if (fromUser) IvolPrefs.prefs(this@IvolSettingsActivity).edit()
                    .putInt(key, prog + min).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) { onStop?.invoke() }
        })
        seekBars.add(sb to { sb.progress = def - min })
        box.addView(sb)
        return cardOf(box)
    }

    private fun cardOf(v: View): View {
        v.setPadding(dp(16), dp(14), dp(16), dp(14))
        v.background = GradientDrawable().apply { setColor(card); cornerRadius = dp(12).toFloat() }
        v.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
        return v
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit): View =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            setTextColor(if (primary) onAccent else cText)
            background = GradientDrawable().apply {
                setColor(if (primary) accent else card); cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { onClick() }
        }
}
