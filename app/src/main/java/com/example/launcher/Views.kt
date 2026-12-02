package com.example.launcher

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.max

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

/** Иконка + подпись, с пружинной анимацией нажатия. */
class IconCell(c: Context) : LinearLayout(c) {
    val img = ImageView(c)
    val label = TextView(c)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        label.apply {
            setTextColor(Color.WHITE); textSize = 11.5f; maxLines = 1
            ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 1f, 0xCC000000.toInt())
            setPadding(context.dp(3), context.dp(3), context.dp(3), 0)
        }
        addView(img, LayoutParams(context.dp(64), context.dp(64)))
        addView(label, LayoutParams(MATCH, WRAP))
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.86f).scaleY(0.86f)
                    .setStartDelay(0).setDuration(90).setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f)
                    .setStartDelay(0).setDuration(280).setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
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

/** Список всех приложений с поиском. */
class DrawerView(
    c: Context,
    private val onLaunch: (AppEntry, View) -> Unit,
    private val onMenu: (AppEntry) -> Unit
) : LinearLayout(c) {
    val search = EditText(c)
    val rv = RecyclerView(c)
    private var all = listOf<AppEntry>()
    private var shown = listOf<AppEntry>()
    private var iconDp = 64
    private var labels = true
    private var cellH = c.dp(100)
    private val lm = GridLayoutManager(c, 4)

    private inner class VH(val cell: IconCell) : RecyclerView.ViewHolder(cell)

    private val ad = object : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(IconCell(parent.context))
        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = shown[pos]
            h.cell.layoutParams = RecyclerView.LayoutParams(MATCH, cellH)
            h.cell.setup(iconDp, labels)
            h.cell.bind(e)
            h.cell.setOnClickListener { onLaunch(e, h.cell) }
            h.cell.setOnLongClickListener { onMenu(e); true }
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(0xF0101018.toInt())
        search.apply {
            hint = "Поиск приложений"
            setHintTextColor(0x99FFFFFF.toInt()); setTextColor(Color.WHITE); textSize = 16f
            setSingleLine(); imeOptions = EditorInfo.IME_ACTION_DONE
            background = GradientDrawable().apply { cornerRadius = c.dp(24).toFloat(); setColor(0x26FFFFFF) }
            setPadding(c.dp(18), c.dp(12), c.dp(18), c.dp(12))
            doAfterTextChanged { filter() }
            setOnEditorActionListener { _, _, _ -> shown.firstOrNull()?.let { onLaunch(it, this) }; true }
        }
        addView(search, LayoutParams(MATCH, WRAP).apply { setMargins(c.dp(16), c.dp(12), c.dp(16), c.dp(8)) })
        rv.layoutManager = lm
        rv.adapter = ad
        rv.clipToPadding = false
        rv.setPadding(c.dp(8), 0, c.dp(8), c.dp(16))
        addView(rv, LayoutParams(MATCH, 0, 1f))
    }

    fun configure(cols: Int, iconDp: Int, labels: Boolean, cellH: Int) {
        lm.spanCount = cols; this.iconDp = iconDp; this.labels = labels; this.cellH = cellH
        ad.notifyDataSetChanged()
    }

    fun setApps(a: List<AppEntry>) { all = a; filter() }
    fun refresh() = ad.notifyDataSetChanged()
    fun canScrollUp() = rv.canScrollVertically(-1)

    fun reset() {
        search.setText("")
        rv.scrollToPosition(0)
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(windowToken, 0)
    }

    private fun filter() {
        val q = search.text.toString().trim().lowercase()
        shown = if (q.isEmpty()) all else all.filter { it.label.lowercase().contains(q) }
        ad.notifyDataSetChanged()
    }
}
