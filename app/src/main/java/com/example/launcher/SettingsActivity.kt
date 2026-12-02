package com.example.launcher

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private lateinit var previewRow: LinearLayout
    private lateinit var packBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Настройки лаунчера"
        if (Repo.apps.isEmpty()) Repo.reload(this)
        val ctx = this

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(16), dp(12), dp(24))
        }
        previewRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF263238.toInt())
            setPadding(0, dp(16), 0, dp(16))
        }
        col.addView(previewRow, LinearLayout.LayoutParams(MATCH, WRAP))

        val sizeText = TextView(this).apply { textSize = 16f; setPadding(dp(8), dp(16), dp(8), 0) }
        val seek = SeekBar(this).apply {
            max = 60
            progress = Prefs.iconDp(ctx) - 40
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    Prefs.setIconDp(ctx, 40 + p)
                    sizeText.text = "Размер иконок: ${40 + p} dp"
                    refreshPreview()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        sizeText.text = "Размер иконок: ${Prefs.iconDp(this)} dp"
        col.addView(sizeText); col.addView(seek)

        col.addView(Switch(this).apply {
            text = "Подписи под иконками"
            isChecked = Prefs.labels(ctx)
            setPadding(dp(8), dp(16), dp(8), dp(16))
            setOnCheckedChangeListener { _, v -> Prefs.setLabels(ctx, v) }
        })

        packBtn = Button(this).apply { setOnClickListener { choosePack() } }
        col.addView(packBtn)
        col.addView(TextView(this).apply {
            text = "Поддерживаются иконпаки формата Nova/ADW из Google Play."
            textSize = 13f; setPadding(dp(8), dp(4), dp(8), dp(12))
        })
        col.addView(Button(this).apply {
            text = "Сбросить все свои иконки"
            setOnClickListener {
                Icons.clearCustom(ctx); Prefs.touch(ctx); refreshPreview()
                Toast.makeText(ctx, "Готово", Toast.LENGTH_SHORT).show()
            }
        })
        col.addView(TextView(this).apply {
            text = "Свою иконку для приложения: долгое нажатие на приложение → «Сменить иконку…»."
            textSize = 13f; setPadding(dp(8), dp(12), dp(8), 0)
        })
        setContentView(ScrollView(this).apply { addView(col) })
        updatePackBtn(); refreshPreview()
    }

    private fun updatePackBtn() {
        val p = Prefs.pack(this)
        val name = if (p.isEmpty()) "Системные" else Icons.availablePacks(this).firstOrNull { it.first == p }?.second ?: p
        packBtn.text = "Набор иконок: $name"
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
        val names = listOf("Системные иконки") + packs.map { it.second }
        AlertDialog.Builder(this).setTitle("Набор иконок")
            .setItems(names.toTypedArray()) { _, i ->
                Prefs.setPack(this, if (i == 0) "" else packs[i - 1].first)
                Icons.ensure(this); updatePackBtn(); refreshPreview()
            }.show()
    }
}
