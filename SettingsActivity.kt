package com.example.launcher

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Настройки в стиле HyperOS: крупный заголовок, карточки со скруглением, секции, переключатели. */
class SettingsActivity : Activity() {

    private val dark: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val bg get() = if (dark) 0xFF000000.toInt() else 0xFFF2F3F7.toInt()
    private val cardBg get() = if (dark) 0xFF1C1C1E.toInt() else Color.WHITE
    private val tx get() = if (dark) Color.WHITE else 0xFF1A1A1A.toInt()
    private val sub get() = if (dark) 0xFF8E8E93.toInt() else 0xFF8A8A8E.toInt()
    private val line get() = if (dark) 0xFF38383A.toInt() else 0xFFE8E8EC.toInt()
    private val accent = 0xFF3482FF.toInt()

    private lateinit var previewRow: LinearLayout
    private var packValue: TextView? = null
    private var fxValue: TextView? = null
    private var speedValue: TextView? = null
    private var styleValue: TextView? = null
    private var weightValue: TextView? = null
    private val styleNames = arrayOf("Две строки", "В одну строку")
    private val weightNames = arrayOf("Тонкие", "Обычные", "Жирные", "Чёрные")
    private val weightVals = intArrayOf(200, 400, 700, 900)

    private val fxNames = arrayOf("Параллакс", "Pixel", "3D-поворот", "Без эффекта")
    private val speedNames = arrayOf("Быстро", "Обычно", "Плавно")
    private val speedVals = intArrayOf(70, 100, 140)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        if (Repo.apps.isEmpty()) Repo.reload(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.decorView.setBackgroundColor(bg)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(32))
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, s.top, 0, s.bottom)
            ins
        }
        setContentView(scroll)

        // ---- шапка
        col.addView(TextView(this).apply {
            text = "‹"; textSize = 38f; setTextColor(tx)
            setPadding(dp(8), dp(4), dp(16), 0)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(WRAP, WRAP))
        col.addView(TextView(this).apply {
            text = "Настройки"; textSize = 34f; setTextColor(tx); typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(4), dp(8), 0)
        })
        col.addView(TextView(this).apply {
            text = "Мой лаунчер"; textSize = 14f; setTextColor(sub)
            setPadding(dp(8), dp(2), dp(8), dp(14))
        })

        // ---- превью иконок
        previewRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF4A6CF7.toInt(), 0xFF9B5DE5.toInt()))
                .apply { cornerRadius = dp(24).toFloat() }
            setPadding(0, dp(22), 0, dp(22))
        }
        col.addView(previewRow, LinearLayout.LayoutParams(MATCH, WRAP))

        // ---- Рабочий стол
        var card = section(col, "Рабочий стол")
        addSlider(card, "Колонок", 3, 6, Prefs.cols(this), { "$it" }) { Prefs.setCols(this, it) }
        addSlider(card, "Строк", 4, 8, Prefs.rows(this), { "$it" }) { Prefs.setRows(this, it) }
        addSlider(card, "Размер иконок", 40, 100, Prefs.iconDp(this), { "$it dp" }) { Prefs.setIconDp(this, it); refreshPreview() }
        addSwitch(card, "Подписи под иконками", null, Prefs.labels(this)) { Prefs.setLabels(this, it) }
        addNote(col, "Сетка не зависит от размера иконок. Иконка не больше ячейки: для очень больших иконок уменьшите число колонок.")

        // ---- Pixel-стиль
        card = section(col, "Стиль Pixel")
        addSwitch(card, "Дата сверху", "Крупная дата на рабочем столе", Prefs.glance(this)) { Prefs.setGlance(this, it) }
        addSwitch(card, "Строка поиска внизу", "Свайп вниз по столу тоже открывает поиск", Prefs.search(this)) { Prefs.setSearch(this, it) }

        // ---- Иконки
        card = section(col, "Иконки")
        packValue = TextView(this).apply { textSize = 15f; setTextColor(sub) }
        addRow(card, "Набор иконок", "Nova / ADW иконпаки из Google Play", packValue) { choosePack() }
        addRow(card, "Сбросить свои иконки", "Вернуть иконки по умолчанию", null) {
            Icons.clearCustom(this); Prefs.touch(this); refreshPreview()
            Toast.makeText(this, "Готово", Toast.LENGTH_SHORT).show()
        }
        updatePackValue()

        // ---- Анимации
        card = section(col, "Анимации и эффекты")
        fxValue = TextView(this).apply { textSize = 15f; setTextColor(sub) }
        addRow(card, "Переключение страниц", "Как листаются рабочие столы", fxValue) {
            choose("Переключение страниц", fxNames, Prefs.pageFx(this)) { Prefs.setPageFx(this, it); updateFxValues() }
        }
        addSwitch(card, "Параллакс обоев", "Обои смещаются вместе со страницами", Prefs.parallax(this)) { Prefs.setParallax(this, it) }
        addSwitch(card, "Параллакс при наклоне", "Иконки слегка двигаются при наклоне телефона", Prefs.tilt(this)) { Prefs.setTilt(this, it) }
        addSwitch(card, "Размытие при анимациях", "Работает на Android 12 и новее", Prefs.blur(this)) { Prefs.setBlur(this, it) }
        speedValue = TextView(this).apply { textSize = 15f; setTextColor(sub) }
        addRow(card, "Скорость анимаций", null, speedValue) {
            choose("Скорость анимаций", speedNames, speedIndex()) { Prefs.setSpeed(this, speedVals[it]); updateFxValues() }
        }
        updateFxValues()

        // ---- Экран блокировки
        card = section(col, "Экран блокировки")
        addSwitch(card, "Часы после блокировки", "Показывать экран с часами, когда вы возвращаетесь на рабочий стол после блокировки телефона", Prefs.lockAuto(this)) { Prefs.setLockAuto(this, it) }
        styleValue = TextView(this).apply { textSize = 15f; setTextColor(sub) }
        addRow(card, "Стиль часов", "Две строки или одна", styleValue) {
            choose("Стиль часов", styleNames, if (Prefs.clockStacked(this)) 0 else 1) { Prefs.setClockStacked(this, it == 0); updateLockValues() }
        }
        weightValue = TextView(this).apply { textSize = 15f; setTextColor(sub) }
        addRow(card, "Толщина шрифта", null, weightValue) {
            choose("Толщина шрифта", weightNames, weightIndex()) { Prefs.setClockWeight(this, weightVals[it]); updateLockValues() }
        }
        addRow(card, "Сбросить растяжение часов", null, null) {
            Prefs.setClock(this, 1f, 1.3f)
            Toast.makeText(this, "Готово", Toast.LENGTH_SHORT).show()
        }
        addNote(col, "Часы растягиваются щипком двумя пальцами (по ширине и высоте независимо), а потянув вниз, их можно «растянуть» резинкой. " +
            "Это экран внутри лаунчера: настоящий экран блокировки Android сторонние приложения заменить не могут. " +
            "Открыть его: долгое нажатие на пустое место → «Экран блокировки».")
        updateLockValues()

        // ---- О лаунчере
        card = section(col, "О лаунчере")
        addRow(card, "Версия", null, TextView(this).apply { text = "1.3"; textSize = 15f; setTextColor(sub) }, null)
        addRow(card, "Как пользоваться",
            "Долгое нажатие на пустое место — меню. Перетащите приложение на папку, чтобы добавить его. " +
                "Нажмите на точки внизу, чтобы быстро перейти на страницу.", null, null)

        refreshPreview()
    }

    // ------------------------------------------------------------ строительные блоки

    private fun ripple() = RippleDrawable(
        ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x14000000), null, ColorDrawable(Color.WHITE))

    private fun section(parent: LinearLayout, title: String): LinearLayout {
        parent.addView(TextView(this).apply {
            text = title; textSize = 13f; setTextColor(sub)
            setPadding(dp(12), dp(22), dp(12), dp(8))
        })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(cardBg) }
            clipToOutline = true
        }
        parent.addView(card, LinearLayout.LayoutParams(MATCH, WRAP))
        return card
    }

    private fun addNote(parent: LinearLayout, text: String) {
        parent.addView(TextView(this).apply {
            this.text = text; textSize = 12.5f; setTextColor(sub)
            setPadding(dp(14), dp(8), dp(14), 0)
        })
    }

    private fun divider(card: LinearLayout) {
        if (card.childCount > 0) card.addView(View(this).apply { setBackgroundColor(line) },
            LinearLayout.LayoutParams(MATCH, 1).apply { leftMargin = dp(18) })
    }

    private fun addRow(card: LinearLayout, title: String, subtitle: String?, trailing: View?, onClick: (() -> Unit)?): LinearLayout {
        divider(card)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14)); minimumHeight = dp(58)
            if (onClick != null) { background = ripple(); setOnClickListener { onClick() } }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = title; textSize = 16.5f; setTextColor(tx) })
        if (subtitle != null) texts.addView(TextView(this).apply {
            text = subtitle; textSize = 13f; setTextColor(sub); setPadding(0, dp(2), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (trailing != null) row.addView(trailing, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(12) })
        card.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        return row
    }

    private fun addSwitch(card: LinearLayout, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val sw = Switch(this).apply {
            isChecked = checked
            thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, Color.WHITE))
            trackTintList = ColorStateList(states, intArrayOf(accent, if (dark) 0xFF39393D.toInt() else 0xFFD1D1D6.toInt()))
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        addRow(card, title, subtitle, sw) { sw.toggle() }
    }

    private fun addSlider(card: LinearLayout, title: String, lo: Int, hi: Int, value: Int,
                          fmt: (Int) -> String, onChange: (Int) -> Unit) {
        divider(card)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(14), dp(18), dp(8)) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val valueTv = TextView(this).apply { text = fmt(value); textSize = 15f; setTextColor(accent) }
        head.addView(TextView(this).apply { text = title; textSize = 16.5f; setTextColor(tx) },
            LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(valueTv)
        val sb = SeekBar(this).apply {
            max = hi - lo; progress = value - lo
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(line)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    valueTv.text = fmt(lo + p)
                    if (fromUser) onChange(lo + p)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(head)
        box.addView(sb, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
        card.addView(box, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun choose(title: String, options: Array<String>, current: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setSingleChoiceItems(options, current) { d, i -> onPick(i); d.dismiss() }.show()
    }

    // ------------------------------------------------------------ значения

    private fun speedIndex(): Int {
        val v = Prefs.speed(this)
        return speedVals.indices.minByOrNull { kotlin.math.abs(speedVals[it] - v) } ?: 1
    }

    private fun updateFxValues() {
        fxValue?.text = fxNames[Prefs.pageFx(this).coerceIn(0, fxNames.size - 1)] + "  ›"
        speedValue?.text = speedNames[speedIndex()] + "  ›"
    }

    private fun weightIndex(): Int {
        val v = Prefs.clockWeight(this)
        return weightVals.indices.minByOrNull { kotlin.math.abs(weightVals[it] - v) } ?: 2
    }

    private fun updateLockValues() {
        styleValue?.text = styleNames[if (Prefs.clockStacked(this)) 0 else 1] + "  ›"
        weightValue?.text = weightNames[weightIndex()] + "  ›"
    }

    private fun updatePackValue() {
        val p = Prefs.pack(this)
        val name = if (p.isEmpty()) "Системные" else Icons.availablePacks(this).firstOrNull { it.first == p }?.second ?: p
        packValue?.text = "$name  ›"
    }

    private fun refreshPreview() {
        previewRow.removeAllViews()
        val s = dp(Prefs.iconDp(this))
        for (e in Repo.apps.take(3)) {
            previewRow.addView(ImageView(this).apply { setImageDrawable(Icons.load(this@SettingsActivity, e)) },
                LinearLayout.LayoutParams(s, s).apply { setMargins(dp(2), 0, dp(2), 0) })
        }
    }

    private fun choosePack() {
        val packs = Icons.availablePacks(this)
        val names = (listOf("Системные иконки") + packs.map { it.second }).toTypedArray()
        val cur = if (Prefs.pack(this).isEmpty()) 0 else (packs.indexOfFirst { it.first == Prefs.pack(this) } + 1)
        choose("Набор иконок", names, cur) { i ->
            Prefs.setPack(this, if (i == 0) "" else packs[i - 1].first)
            Icons.ensure(this); updatePackValue(); refreshPreview()
        }
    }
}
