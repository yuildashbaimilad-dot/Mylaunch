package com.example.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ClipData
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Bundle
import android.os.UserHandle
import android.provider.Settings
import android.util.TypedValue
import android.view.DragEvent
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Лаунчер без меню приложений: все приложения лежат на рабочих столах.
 * Сетка (колонки x строки) задаётся в настройках и НЕ зависит от размера иконок.
 */
class MainActivity : Activity() {

    companion object {
        const val REQ_BIND = 1
        const val REQ_CONFIG = 2
        const val REQ_ICON = 3
    }

    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var pager: ViewPager2
    private lateinit var dock: CellLayout
    private lateinit var dots: LinearLayout
    private lateinit var removeZone: TextView
    private lateinit var host: LauncherHost
    private lateinit var mgr: AppWidgetManager

    private val items = mutableListOf<Item>()
    private val pages = HashMap<Int, CellLayout>()
    private var pageCount = 1
    private var cols = 4
    private var rows = 6
    private var cellW = 0
    private var cellH = 0
    private var iconDp = 64
    private var gridReady = false
    private var popIn = true
    private var lastRev = -1
    private var pendingId = -1
    private var pendingInfo: AppWidgetProviderInfo? = null
    private var iconTarget: AppEntry? = null
    private var edgeRun: Runnable? = null
    private var edgeDir = 0
    private var idSeq = System.nanoTime()

    private fun nextId() = ++idSeq

    // ------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        mgr = AppWidgetManager.getInstance(this)
        host = LauncherHost(this)
        Repo.reload(this)
        items.addAll(Store.load(this))
        pageCount = max(1, (items.filter { it.page >= 0 }.maxOfOrNull { it.page } ?: 0) + 1)
        lastRev = Prefs.rev(this)

        root = FrameLayout(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        pager = ViewPager2(this).apply {
            adapter = PageAdapter()
            offscreenPageLimit = pageCount
            setPageTransformer { page, pos ->
                val a = min(abs(pos), 1f)
                page.alpha = 1f - a * 0.6f
                val s = 1f - a * 0.12f
                page.scaleX = s; page.scaleY = s
                page.cameraDistance = 9000f * resources.displayMetrics.density
                page.rotationY = -pos * 14f
            }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = updateDots(position)
            })
        }
        content.addView(pager, LinearLayout.LayoutParams(MATCH, 0, 1f))

        dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
        content.addView(dots, LinearLayout.LayoutParams(MATCH, dp(28)))
        rebuildDots()

        dock = CellLayout(this).apply {
            rows = 1
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(0x33000000) }
            setOnLongClickListener { showHomeMenu(); true }
        }
        content.addView(dock, LinearLayout.LayoutParams(MATCH, dp(96)).apply { bottomMargin = dp(8) })
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        removeZone = TextView(this).apply {
            text = "🗑  Удалить"; setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setBackgroundColor(0xCCD32F2F.toInt()); visibility = View.GONE
        }
        root.addView(removeZone, FrameLayout.LayoutParams(MATCH, dp(64)))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            content.setPadding(0, s.top, 0, s.bottom)
            (removeZone.layoutParams as FrameLayout.LayoutParams).topMargin = s.top
            root.post { relayoutGrid() }
            ins
        }
        content.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if (r - l != orr - ol || b - t != ob - ot) root.post { relayoutGrid() }
        }
        root.setOnDragListener(dragListener)
        root.postDelayed({ popIn = false }, 1500)
    }

    override fun onStart() {
        super.onStart()
        host.startListening()
        getSystemService(LauncherApps::class.java).registerCallback(appCb)
    }

    override fun onStop() {
        super.onStop()
        try { host.stopListening() } catch (e: Exception) { }
        getSystemService(LauncherApps::class.java).unregisterCallback(appCb)
    }

    override fun onResume() {
        super.onResume()
        val r = Prefs.rev(this)
        if (r != lastRev) {
            lastRev = r
            popIn = true
            root.postDelayed({ popIn = false }, 1200)
            relayoutGrid()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) pager.setCurrentItem(0, true)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        pager.setCurrentItem(0, true)
    }

    private val appCb = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String?, u: UserHandle?) = reloadApps()
        override fun onPackageAdded(p: String?, u: UserHandle?) = reloadApps()
        override fun onPackageChanged(p: String?, u: UserHandle?) = reloadApps()
        override fun onPackagesAvailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = reloadApps()
        override fun onPackagesUnavailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = reloadApps()
    }

    private fun reloadApps() {
        runOnUiThread { Repo.reload(this); render() }
    }

    // ------------------------------------------------------------ grid / render

    private fun relayoutGrid() { computeGrid(); render() }

    /** Сетка зависит только от колонок/строк и размера экрана, но не от размера иконки. */
    private fun computeGrid() {
        val w = content.width
        val h = content.height - content.paddingTop - content.paddingBottom
        if (w <= 0 || h <= 0) return
        cols = Prefs.cols(this)
        rows = Prefs.rows(this)
        cellW = w / cols
        cellH = max(dp(40), (h - dp(28) - dp(8)) / (rows + 1))
        val labelH = if (Prefs.labels(this)) dp(22) else 0
        val maxIcon = min(cellW - dp(8), cellH - labelH - dp(6))
        iconDp = (min(dp(Prefs.iconDp(this)), maxIcon) / resources.displayMetrics.density).toInt().coerceAtLeast(24)
        (dock.layoutParams as LinearLayout.LayoutParams).height = cellH
        dock.requestLayout()
        gridReady = true
    }

    private fun render() {
        if (!gridReady) return
        syncApps()
        normalize()
        setPageCount(max(1, (items.filter { it.page >= 0 }.maxOfOrNull { it.page } ?: 0) + 1))
        for ((p, cl) in pages.toMap()) fill(cl, p)
        fill(dock, -1)
    }

    /** Все установленные приложения автоматически лежат на столах; удалённые убираются. */
    private fun syncApps() {
        if (Repo.apps.isEmpty()) return
        items.removeAll { it.type == 0 && Repo.find(it.cn) == null }
        val have = items.filter { it.type == 0 }.map { it.cn }.toHashSet()
        for (e in Repo.apps) {
            val key = e.cn.flattenToString()
            if (key in have) continue
            place(Item(nextId(), 0, 0, 0, 0, 1, 1, key, -1))
        }
    }

    private fun fill(cl: CellLayout, page: Int) {
        if (!gridReady) return
        cl.cols = cols
        cl.rows = rowsOf(page)
        cl.removeAllViews()
        var i = 0
        for (item in items.toList()) if (item.page == page) addItemView(cl, item, i++)
    }

    private fun addItemView(cl: CellLayout, item: Item, index: Int) {
        val ctx = this
        val v: View = when (item.type) {
            0 -> {
                val e = Repo.find(item.cn) ?: return
                IconCell(this).apply {
                    setup(iconDp, Prefs.labels(ctx)); bind(e)
                    setOnClickListener { launch(e, it) }
                    setOnLongClickListener { startDrag(it, item); true }
                }
            }
            else -> makeWidget(item) ?: return
        }
        cl.addView(v, CellLp(item.x, item.y, item.sx, item.sy))
        if (popIn) {
            v.alpha = 0f; v.scaleX = 0.6f; v.scaleY = 0.6f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(min(index, 20) * 25L).setDuration(320)
                .setInterpolator(OvershootInterpolator(1.5f)).start()
        }
    }

    /** Виджет в аккуратной карточке: отступы, скруглённые углы, полупрозрачная подложка. */
    private fun makeWidget(item: Item): View? {
        val info = mgr.getAppWidgetInfo(item.widgetId) ?: return null
        val hv = host.createView(this, item.widgetId, info) as LauncherHostView
        val d = resources.displayMetrics.density
        val frame = FrameLayout(this).apply { setPadding(dp(6), dp(6), dp(6), dp(6)) }
        val card = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(0x59000000) }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(22).toFloat())
                }
            }
            clipToOutline = true
        }
        card.addView(hv, FrameLayout.LayoutParams(MATCH, MATCH))
        frame.addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
        hv.onLong = { startDrag(frame, item) }
        val w = ((item.sx * cellW - dp(12)) / d).toInt()
        val h = ((item.sy * cellH - dp(12)) / d).toInt()
        hv.post { hv.updateAppWidgetSize(null, w, h, w, h) }
        return frame
    }

    // ------------------------------------------------------------ placement

    private fun rowsOf(page: Int) = if (page == -1) 1 else rows

    private fun overlapping(page: Int, x: Int, y: Int, sx: Int, sy: Int, ignore: Item?) =
        items.filter { it !== ignore && it.page == page && x < it.x + it.sx && it.x < x + sx && y < it.y + it.sy && it.y < y + sy }

    private fun free(page: Int, x: Int, y: Int, sx: Int, sy: Int, ignore: Item?) =
        overlapping(page, x, y, sx, sy, ignore).isEmpty()

    private fun findFree(page: Int, cx: Int, cy: Int, sx: Int, sy: Int, ignore: Item?): Pair<Int, Int>? {
        var best: Pair<Int, Int>? = null
        var bd = Int.MAX_VALUE
        for (y in 0..(rowsOf(page) - sy)) for (x in 0..(cols - sx)) {
            if (free(page, x, y, sx, sy, ignore)) {
                val d = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                if (d < bd) { bd = d; best = x to y }
            }
        }
        return best
    }

    private fun firstFree(page: Int, sx: Int, sy: Int, ignore: Item?): Pair<Int, Int>? {
        for (y in 0..(rowsOf(page) - sy)) for (x in 0..(cols - sx)) if (free(page, x, y, sx, sy, ignore)) return x to y
        return null
    }

    /** Добавляет элемент в первую свободную ячейку (по порядку), создавая новые столы при необходимости. */
    private fun place(item: Item): Boolean {
        for (p in 0 until 60) {
            val s = firstFree(p, item.sx, item.sy, null) ?: continue
            item.page = p; item.x = s.first; item.y = s.second
            items.add(item)
            return true
        }
        return false
    }

    /** Ставит виджет в точку; иконки, которые мешают, переезжают на свободные места. */
    private fun placeWidgetAt(item: Item, page: Int, x: Int, y: Int): Boolean {
        val ov = overlapping(page, x, y, item.sx, item.sy, item)
        if (ov.any { it.type != 0 }) return false
        items.removeAll(ov)
        item.page = page; item.x = x; item.y = y
        if (!items.contains(item)) items.add(item)
        for (o in ov) place(o)
        return true
    }

    private fun normalize() {
        for (it0 in items.toList()) {
            val mr = rowsOf(it0.page)
            it0.sx = min(it0.sx, cols); it0.sy = min(it0.sy, mr)
            if (it0.x + it0.sx <= cols && it0.y + it0.sy <= mr) continue
            val spot = findFree(it0.page, min(it0.x, cols - it0.sx), min(it0.y, mr - it0.sy), it0.sx, it0.sy, it0)
            if (spot != null) { it0.x = spot.first; it0.y = spot.second; continue }
            items.remove(it0)
            it0.sy = min(it0.sy, rows)
            if (!place(it0) && it0.type == 1) host.deleteAppWidgetId(it0.widgetId)
        }
        save()
    }

    private fun save() = Store.save(this, items)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------ pages

    private class PageHolder(val v: CellLayout) : RecyclerView.ViewHolder(v)

    private inner class PageAdapter : RecyclerView.Adapter<PageHolder>() {
        override fun getItemCount() = pageCount
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val cl = CellLayout(parent.context)
            cl.layoutParams = RecyclerView.LayoutParams(MATCH, MATCH)
            cl.setOnLongClickListener { showHomeMenu(); true }
            return PageHolder(cl)
        }
        override fun onBindViewHolder(h: PageHolder, position: Int) {
            pages[position] = h.v
            fill(h.v, position)
        }
    }

    private fun setPageCount(n: Int) {
        val nn = max(1, n)
        if (nn == pageCount) return
        pageCount = nn
        pages.keys.retainAll { it < nn }
        pager.adapter?.notifyDataSetChanged()
        pager.offscreenPageLimit = nn
        rebuildDots()
    }

    private fun rebuildDots() {
        dots.removeAllViews()
        for (i in 0 until pageCount) dots.addView(
            View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            },
            LinearLayout.LayoutParams(dp(7), dp(7)).apply { setMargins(dp(4), 0, dp(4), 0) }
        )
        updateDots(if (::pager.isInitialized) pager.currentItem else 0)
    }

    private fun updateDots(sel: Int) {
        for (i in 0 until dots.childCount) {
            val on = i == sel
            dots.getChildAt(i).animate().alpha(if (on) 1f else 0.4f)
                .scaleX(if (on) 1.5f else 1f).scaleY(if (on) 1.5f else 1f).setDuration(200).start()
        }
    }

    // ------------------------------------------------------------ launch / menus

    private fun launch(e: AppEntry, v: View) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(e.cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            val o = ActivityOptions.makeScaleUpAnimation(v, 0, 0, v.width, v.height)
            startActivity(i, o.toBundle())
        } catch (ex: Exception) { toast("Не удалось открыть приложение") }
    }

    private fun showHomeMenu() {
        val l = arrayOf("Виджеты", "Обои", "Настройки лаунчера")
        AlertDialog.Builder(this).setItems(l) { _, i ->
            when (i) {
                0 -> pickWidget()
                1 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Обои"))
                2 -> startActivity(Intent(this, SettingsActivity::class.java))
            }
        }.show()
    }

    private fun showAppMenu(e: AppEntry) {
        val l = arrayOf("Сменить иконку…", "Сбросить иконку", "О приложении", "Удалить приложение")
        AlertDialog.Builder(this).setTitle(e.label).setItems(l) { _, i ->
            when (i) {
                0 -> {
                    iconTarget = e
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_ICON)
                }
                1 -> { Icons.customFile(this, e).delete(); render() }
                2 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${e.cn.packageName}")))
                3 -> uninstall(e)
            }
        }.show()
    }

    private fun uninstall(e: AppEntry) {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${e.cn.packageName}")))
    }

    private fun showWidgetMenu(item: Item) {
        val l = arrayOf("Шире", "Уже", "Выше", "Ниже", "Убрать виджет")
        AlertDialog.Builder(this).setTitle("Виджет ${item.sx}×${item.sy}").setItems(l) { _, i ->
            when (i) {
                0 -> resize(item, 1, 0)
                1 -> resize(item, -1, 0)
                2 -> resize(item, 0, 1)
                3 -> resize(item, 0, -1)
                4 -> removeItem(item)
            }
        }.show()
    }

    private fun resize(item: Item, dx: Int, dy: Int) {
        val osx = item.sx; val osy = item.sy
        val nsx = (osx + dx).coerceIn(1, cols)
        val nsy = (osy + dy).coerceIn(1, rows)
        val nx = min(item.x, cols - nsx)
        val ny = min(item.y, rows - nsy)
        item.sx = nsx; item.sy = nsy
        if (placeWidgetAt(item, item.page, nx, ny)) {
            save(); render(); root.post { showWidgetMenu(item) }
        } else {
            item.sx = osx; item.sy = osy; toast("Нет места")
        }
    }

    private fun removeItem(item: Item) {
        if (item.type == 1) host.deleteAppWidgetId(item.widgetId)
        items.remove(item); save(); render()
    }

    // ------------------------------------------------------------ drag & drop

    private fun startDrag(v: View, item: Item) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        v.startDragAndDrop(ClipData.newPlainText("item", item.id.toString()), View.DragShadowBuilder(v), item, 0)
        v.alpha = 0.3f
    }

    private val dragListener = View.OnDragListener { _, e ->
        val item = e.localState as? Item ?: return@OnDragListener false
        when (e.action) {
            DragEvent.ACTION_DRAG_STARTED -> showRemove(true)
            DragEvent.ACTION_DRAG_LOCATION -> edgeScroll(e.x)
            DragEvent.ACTION_DROP -> handleDrop(item, e.x, e.y)
            DragEvent.ACTION_DRAG_ENDED -> { showRemove(false); cancelEdge(); render() }
        }
        true
    }

    private fun showRemove(show: Boolean) {
        if (show) {
            removeZone.visibility = View.VISIBLE
            removeZone.alpha = 0f; removeZone.translationY = -dp(30).toFloat()
            removeZone.animate().alpha(1f).translationY(0f).setDuration(200).start()
        } else {
            removeZone.animate().alpha(0f).setDuration(150).withEndAction { removeZone.visibility = View.GONE }.start()
        }
    }

    private fun edgeScroll(x: Float) {
        val w = root.width
        val dir = when { x < w * 0.07f -> -1; x > w * 0.93f -> 1; else -> 0 }
        if (dir == 0) { cancelEdge(); return }
        if (edgeRun != null && edgeDir == dir) return
        cancelEdge()
        edgeDir = dir
        edgeRun = Runnable {
            edgeRun = null
            val n = pager.currentItem + dir
            if (n < 0 || n >= 20) return@Runnable
            if (n >= pageCount) setPageCount(n + 1)   // новый пустой стол справа
            pager.setCurrentItem(n, true)
        }
        root.postDelayed(edgeRun, 600)
    }

    private fun cancelEdge() { edgeRun?.let { root.removeCallbacks(it) }; edgeRun = null; edgeDir = 0 }

    private fun handleDrop(item: Item, x: Float, y: Float) {
        if (y <= removeZone.bottom) {
            if (item.type == 1) removeItem(item) else Repo.find(item.cn)?.let { uninstall(it) }
            return
        }
        val ro = IntArray(2); root.getLocationInWindow(ro)
        val dl = IntArray(2); dock.getLocationInWindow(dl)
        val toDock = item.type == 0 && y >= dl[1] - ro[1] - dp(8)
        val page = if (toDock) -1 else pager.currentItem
        val cl: CellLayout = if (toDock) dock else (pages[page] ?: return)
        val pl = IntArray(2); cl.getLocationInWindow(pl)
        val px = x - (pl[0] - ro[0])
        val py = y - (pl[1] - ro[1])
        val cw = cl.width.toFloat() / cols
        val ch = cl.height.toFloat() / cl.rows
        val sx = item.sx
        val sy = if (toDock) 1 else item.sy
        val maxRows = if (toDock) 1 else rows
        val cx = floor(px / cw - (sx - 1) / 2f).toInt().coerceIn(0, max(0, cols - sx))
        val cy = floor(py / ch - (sy - 1) / 2f).toInt().coerceIn(0, max(0, maxRows - sy))
        val oldP = item.page; val oldX = item.x; val oldY = item.y

        if (item.type == 0) {
            val occ = items.firstOrNull {
                it !== item && it.page == page && cx >= it.x && cx < it.x + it.sx && cy >= it.y && cy < it.y + it.sy
            }
            if (occ != null && occ.type == 0) {          // обмен местами
                occ.page = oldP; occ.x = oldX; occ.y = oldY
                item.page = page; item.x = cx; item.y = cy
            } else {
                val spot = findFree(page, cx, cy, 1, 1, item)
                if (spot == null) { toast("Нет места"); return }
                item.page = page; item.x = spot.first; item.y = spot.second
            }
        } else {
            if (!placeWidgetAt(item, page, cx, cy)) {
                val spot = findFree(page, cx, cy, sx, sy, item)
                if (spot == null) { toast("Нет места"); return }
                item.page = page; item.x = spot.first; item.y = spot.second
            }
        }
        save()
        if (item.page == oldP && item.x == oldX && item.y == oldY) root.post {
            if (item.type == 0) Repo.find(item.cn)?.let { showAppMenu(it) } else showWidgetMenu(item)
        }
    }

    // ------------------------------------------------------------ widgets

    private fun spanFor(p: AppWidgetProviderInfo): Pair<Int, Int> {
        val cw = max(1, cellW)
        val ch = max(1, cellH)
        return ceil(p.minWidth.toFloat() / cw).toInt().coerceIn(1, cols) to
                ceil(p.minHeight.toFloat() / ch).toInt().coerceIn(1, rows)
    }

    /** Список виджетов с превью, размером и названием приложения. */
    private fun pickWidget() {
        val pm = packageManager
        val list = mgr.installedProviders.sortedBy { it.loadLabel(pm)?.lowercase() ?: "" }
        val b = AlertDialog.Builder(this)
        val tv = TypedValue()
        b.context.theme.resolveAttribute(android.R.attr.textColorPrimary, tv, true)
        val txt = try { b.context.getColor(tv.resourceId) } catch (e: Exception) { Color.WHITE }
        val ctx = this
        val lv = ListView(this)
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = list.size
            override fun getItem(position: Int): Any = list[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val p = list[position]
                val (sx, sy) = spanFor(p)
                val app = try { pm.getApplicationLabel(pm.getApplicationInfo(p.provider.packageName, 0)).toString() }
                catch (e: Exception) { p.provider.packageName }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                }
                val img = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x22808080) }
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    val prev = try { p.loadPreviewImage(ctx, 0) ?: p.loadIcon(ctx, 0) } catch (e: Exception) { null }
                    setImageDrawable(prev)
                }
                row.addView(img, LinearLayout.LayoutParams(dp(92), dp(68)))
                row.addView(TextView(ctx).apply {
                    text = "${p.loadLabel(pm)}\n$app · ${sx}×${sy}"
                    textSize = 15f; setTextColor(txt)
                    setPadding(dp(14), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, WRAP, 1f))
                return row
            }
        }
        val dlg = b.setTitle("Выберите виджет").setView(lv).create()
        lv.setOnItemClickListener { _, _, i, _ -> dlg.dismiss(); addWidget(list[i]) }
        dlg.show()
    }

    private fun addWidget(p: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        pendingId = id; pendingInfo = p
        if (mgr.bindAppWidgetIdIfAllowed(id, p.provider)) afterBind()
        else {
            val i = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, p.provider)
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_BIND)
        }
    }

    private fun afterBind() {
        val p = pendingInfo ?: return
        if (p.configure != null) host.startAppWidgetConfigureActivityForResult(this, pendingId, 0, REQ_CONFIG, null)
        else finishAdd()
    }

    private fun finishAdd() {
        val p = pendingInfo ?: return
        val (sx, sy) = spanFor(p)
        val item = Item(nextId(), 1, 0, 0, 0, sx, sy, p.provider.flattenToString(), pendingId)
        val cur = pager.currentItem
        var page = cur
        var pos: Pair<Int, Int>? = firstFree(cur, sx, sy, null)
        if (pos == null) {  // стол занят иконками: ищем место, где нет других виджетов, иконки переедут
            loop@ for (y in 0..(rows - sy)) for (x in 0..(cols - sx)) {
                if (overlapping(cur, x, y, sx, sy, null).none { it.type != 0 }) { pos = x to y; break@loop }
            }
        }
        if (pos == null) { page = pageCount; pos = 0 to 0 }
        placeWidgetAt(item, page, pos.first, pos.second)
        pendingId = -1; pendingInfo = null
        save(); render()
        root.post { pager.setCurrentItem(page, true) }
    }

    private fun cancelPending() {
        if (pendingId != -1) host.deleteAppWidgetId(pendingId)
        pendingId = -1; pendingInfo = null
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_BIND -> if (resultCode == RESULT_OK) afterBind() else cancelPending()
            REQ_CONFIG -> if (resultCode == RESULT_OK) finishAdd() else cancelPending()
            REQ_ICON -> if (resultCode == RESULT_OK) data?.data?.let { saveCustomIcon(it) }
        }
    }

    private fun saveCustomIcon(uri: Uri) {
        val e = iconTarget ?: return
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
            val bmp = contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return
            val sq = ThumbnailUtils.extractThumbnail(bmp, 256, 256)
            val f = Icons.customFile(this, e)
            f.parentFile?.mkdirs()
            f.outputStream().use { sq.compress(Bitmap.CompressFormat.PNG, 100, it) }
            render()
        } catch (ex: Exception) { toast("Не удалось загрузить картинку") }
    }
}
