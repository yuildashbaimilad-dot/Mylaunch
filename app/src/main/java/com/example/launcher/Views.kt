package com.example.launcher

import android.animation.ValueAnimator
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Плавное «быстрое → мягкое» замедление (Material emphasized decelerate). */
val Emphasized = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
val Accelerated = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)

/** Настройки эффектов (читаются из Prefs). */
object Fx {
    var blur = true
    var parallax = true
    var speed = 1f
    var pageFx = 0
    var tilt = true
    fun load(c: Context) {
        blur = Prefs.blur(c); parallax = Prefs.parallax(c)
        speed = Prefs.speed(c) / 100f; pageFx = Prefs.pageFx(c); tilt = Prefs.tilt(c)
    }
}

/** Длительность анимации с учётом настройки скорости. */
fun fx(ms: Long): Long = max(1L, (ms * Fx.speed).toLong())

/** Размытие (Android 12+). На старых версиях ничего не делает. */
fun View.setBlur(r: Float) {
    if (Build.VERSION.SDK_INT >= 31) {
        val rr = if (Fx.blur) r else 0f
        setRenderEffect(if (rr < 0.5f) null else RenderEffect.createBlurEffect(rr, rr, Shader.TileMode.CLAMP))
    }
}

fun View.pressAnim() {
    setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.88f).scaleY(0.88f)
                .setStartDelay(0).setDuration(90).setInterpolator(DecelerateInterpolator()).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f)
                .setStartDelay(0).setDuration(260).setInterpolator(OvershootInterpolator(3f)).start()
        }
        false
    }
}

/** Позиция в сетке: ячейка (cx, cy) и размер в ячейках (sx, sy). */
class CellLp(var cx: Int, var cy: Int, var sx: Int = 1, var sy: Int = 1) :
    ViewGroup.LayoutParams(WRAP, WRAP)

/** Страница рабочего стола — сетка cols x rows. */
class CellLayout(c: Context) : ViewGroup(c) {
    var cols = 4
    var rows = 5

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val h = MeasureSpec.getSize(hSpec)
        setMeasuredDimension(w, h)
        val cw = w / max(cols, 1)
        val ch = h / max(rows, 1)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val lp = v.layoutParams as CellLp
            v.measure(
                MeasureSpec.makeMeasureSpec(cw * lp.sx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch * lp.sy, MeasureSpec.EXACTLY)
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = width / max(cols, 1)
        val ch = height / max(rows, 1)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val lp = v.layoutParams as CellLp
            v.layout(cw * lp.cx, ch * lp.cy, cw * (lp.cx + lp.sx), ch * (lp.cy + lp.sy))
        }
    }

    override fun checkLayoutParams(p: LayoutParams?) = p is CellLp
    override fun generateDefaultLayoutParams(): LayoutParams = CellLp(0, 0)
    override fun generateLayoutParams(p: LayoutParams?): LayoutParams = CellLp(0, 0)
    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams = CellLp(0, 0)
}

private fun styleLabel(t: TextView) {
    t.setTextColor(Color.WHITE); t.textSize = 11.5f; t.maxLines = 1
    t.ellipsize = TextUtils.TruncateAt.END; t.gravity = Gravity.CENTER
    t.setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
    t.setPadding(t.context.dp(3), t.context.dp(3), t.context.dp(3), 0)
}

/** Иконка + подпись, с пружинной анимацией нажатия. */
class IconCell(c: Context) : LinearLayout(c) {
    val img = ImageView(c)
    val label = TextView(c)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        styleLabel(label)
        addView(img, LayoutParams(context.dp(64), context.dp(64)))
        addView(label, LayoutParams(MATCH, WRAP))
        pressAnim()
    }

    fun setup(sizeDp: Int, labels: Boolean) {
        img.layoutParams = LayoutParams(context.dp(sizeDp), context.dp(sizeDp))
        label.visibility = if (labels) VISIBLE else GONE
    }

    fun bind(e: AppEntry) {
        img.setImageDrawable(Icons.load(context, e))
        label.text = e.label
    }
}

/** Папка 1x1: квадрат с мини-иконками 2x2 и названием. */
class FolderPreviewCell(c: Context) : LinearLayout(c) {
    private val box = FrameLayout(c)
    private val label = TextView(c)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        styleLabel(label)
        addView(box, LayoutParams(context.dp(64), context.dp(64)))
        addView(label, LayoutParams(MATCH, WRAP))
        pressAnim()
    }

    fun bind(sizeDp: Int, labels: Boolean, name: String, icons: List<Drawable>) {
        val s = context.dp(sizeDp)
        box.layoutParams = LayoutParams(s, s)
        box.background = GradientDrawable().apply {
            cornerRadius = s * 0.28f; setColor(0x55FFFFFF); setStroke(context.dp(1), 0x33FFFFFF)
        }
        box.removeAllViews()
        val pad = (s * 0.1f).toInt()
        val m = (s - 2 * pad) / 2
        for (i in 0 until min(4, icons.size)) {
            val iv = ImageView(context)
            iv.setImageDrawable(icons[i])
            val lp = FrameLayout.LayoutParams(m - 2, m - 2)
            lp.leftMargin = pad + (i % 2) * m + 1
            lp.topMargin = pad + (i / 2) * m + 1
            box.addView(iv, lp)
        }
        label.visibility = if (labels) VISIBLE else GONE
        label.text = name
    }
}

/** Адаптер сетки приложений (для поиска и окна папки). */
class AppAdapter(
    private val onClick: (AppEntry, View) -> Unit,
    private val onLong: (AppEntry) -> Unit
) : RecyclerView.Adapter<AppAdapter.VH>() {
    var list: List<AppEntry> = emptyList()
    var iconDp = 64
    var labels = true
    var cellH = 0

    class VH(val cell: IconCell) : RecyclerView.ViewHolder(cell)

    override fun getItemCount() = list.size
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(IconCell(parent.context))
    override fun onBindViewHolder(h: VH, pos: Int) {
        val e = list[pos]
        h.cell.layoutParams = RecyclerView.LayoutParams(MATCH, cellH)
        h.cell.setup(iconDp, labels)
        h.cell.bind(e)
        h.cell.setOnClickListener { onClick(e, h.cell) }
        h.cell.setOnLongClickListener { onLong(e); true }
    }
}

class LauncherHost(c: Context) : AppWidgetHost(c, 1024) {
    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo?): AppWidgetHostView =
        LauncherHostView(context)
}

/** Хост виджета, который умеет ловить долгое нажатие (для перетаскивания). */
class LauncherHostView(c: Context) : AppWidgetHostView(c) {
    var onLong: (() -> Unit)? = null
    private var fired = false
    private var sx = 0f
    private var sy = 0f
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private val run = Runnable { fired = true; onLong?.invoke() }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fired = false; sx = ev.x; sy = ev.y
                postDelayed(run, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - sx) > slop || abs(ev.y - sy) > slop) removeCallbacks(run)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(run)
        }
        return fired
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = fired || super.onTouchEvent(event)
}
