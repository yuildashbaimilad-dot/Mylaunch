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
import android.view.DragEvent
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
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
    private lateinit var drawer: DrawerView
    private lateinit var removeZone: TextView
    private lateinit var host: LauncherHost
    private lateinit var mgr: AppWidgetManager
    private lateinit var gesture: GestureDetector

    private val items = mutableListOf<Item>()
    private val pages = HashMap<Int, CellLayout>()
    private val pageCount = 3
    private var cols = 4
    private var rows = 5
    private var cellH = 0
    private var gridReady = false
    private var drawerOpen = false
    private var popIn = true
    private var lastRev = -1
    private var pendingId = -1
    private var pendingInfo: AppWidgetProviderInfo? = null
    private var iconTarget: AppEntry? = null
    private var edgeRun: Runnable? = null
    private var edgeDir = 0

    // ------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        mgr = AppWidgetManager.getInstance(this)
        host = LauncherHost(this)
        Repo.reload(this)
        items.addAll(Store.load(this))
        lastRev = Prefs.rev(this)
        cellH = calcCellH()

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
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
                if ((r - l != orr - ol || b - t != ob - ot) && r - l > 0 && b - t > 0) {
                    computeGrid(); render()
                }
            }
        }
        content.addView(pager, LinearLayout.LayoutParams(MATCH, 0, 1f))

        dots = LinearLayout(this).apply { gravity = Gravity.CENTER; setOnClickListener { openDrawer() } }
        for (i in 0 until pageCount) dots.addView(
            View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            },
            LinearLayout.LayoutParams(dp(7), dp(7)).apply { setMargins(dp(4), 0, dp(4), 0) }
        )
        content.addView(dots, LinearLayout.LayoutParams(MATCH, dp(28)))

        dock = CellLayout(this).apply {
            rows = 1
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(0x33000000) }
            setOnLongClickListener { showHomeMenu(); true }
        }
        content.addView(dock, LinearLayout.LayoutParams(MATCH, cellH).apply { bottomMargin = dp(8) })
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        removeZone = TextView(this).apply {
            text = "✕  Убрать"; setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setBackgroundColor(0xCCD32F2F.toInt()); visibility = View.GONE
        }
        root.addView(removeZone, FrameLayout.LayoutParams(MATCH, dp(64)))

        drawer = DrawerView(this,
            { e, v -> launch(e, v); root.postDelayed({ closeDrawer(false) }, 450) },
            { e -> showAppMenu(e, null) })
        drawer.visibility = View.GONE
        drawer.setApps(Repo.apps)
        root.addView(drawer, FrameLayout.LayoutParams(MATCH, MATCH))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = ins.getInsets(WindowInsetsCompat.Type.ime())
            content.setPadding(0, s.top, 0, s.bottom)
            drawer.setPadding(0, s.top, 0, max(s.bottom, ime.bottom))
            (removeZone.layoutParams as FrameLayout.LayoutParams).topMargin = s.top
            ins
        }
        root.setOnDragListener(dragListener)

        gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (!drawerOpen && dy < -dp(80) && abs(dy) > abs(dx) * 1.5f && vy < -800) openDrawer()
                else if (drawerOpen && dy > dp(80) && abs(dy) > abs(dx) && vy > 800 && !drawer.canScrollUp()) closeDrawer()
                return false
            }
        })
        root.postDelayed({ popIn = false }, 1500)
        updateDots(0)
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
            computeGrid(); render(); drawer.refresh()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (drawerOpen) closeDrawer() else pager.setCurrentItem(0, true)
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (drawerOpen) closeDrawer() else pager.setCurrentItem(0, true)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gesture.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private val appCb = object : LauncherApps.Callback() {
        override fun onPackageRemoved(p: String?, u: UserHandle?) = reloadApps()
        override fun onPackageAdded(p: String?, u: UserHandle?) = reloadApps()
        override fun onPackageChanged(p: String?, u: UserHandle?) = reloadApps()
        override fun onPackagesAvailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = reloadApps()
        override fun onPackagesUnavailable(p: Array<out String>?, u: UserHandle?, r: Boolean) = reloadApps()
    }

    private fun reloadApps() = runOnUiThread {
        Repo.reload(this); drawer.setApps(Repo.apps); render()
    }

    // ------------------------------------------------------------ grid / render

    private fun calcCellH(): Int {
        val icon = dp(Prefs.iconDp(this))
        val lab = if (Prefs.labels(this)) dp(24) else 0
        return icon + lab + dp(16)
    }

    private fun computeGrid() {
        if (pager.width <= 0 || pager.height <= 0) return
        cellH = calcCellH()
        val icon = dp(Prefs.iconDp(this))
        cols = max(2, pager.width / (icon + dp(12)))
        rows = max(1, pager.height / cellH)
        (dock.layoutParams as LinearLayout.LayoutParams).height = cellH
        dock.requestLayout()
        drawer.configure(cols, Prefs.iconDp(this), Prefs.labels(this), cellH)
        gridReady = true
    }

    private fun render() {
        if (!gridReady) return
        normalize()
        for ((p, cl) in pages.toMap()) fill(cl, p)
        fill(dock, -1)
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
                    setup(Prefs.iconDp(ctx), Prefs.labels(ctx)); bind(e)
                    setOnClickListener { launch(e, it) }
                    setOnLongClickListener { startDrag(it, item); true }
                }
            }
            else -> makeWidget(item) ?: return
        }
        cl.addView(v, CellLp(item.x, item.y, item.sx, item.sy))
        if (popIn) {
            v.alpha = 0f; v.scaleX = 0.6f; v.scaleY = 0.6f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(index * 25L).setDuration(320)
                .setInterpolator(OvershootInterpolator(1.6f)).start()
        }
    }

    private fun makeWidget(item: Item): View? {
        val info = mgr.getAppWidgetInfo(item.widgetId) ?: return null
        val hv = host.createView(this, item.widgetId, info) as LauncherHostView
        hv.onLong = { startDrag(hv, item) }
        val d = resources.displayMetrics.density
        hv.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 20 * d)
            }
        }
        hv.clipToOutline = true
        val w = (item.sx * pager.width / cols / d).toInt()
        val h = (item.sy * pager.height / rows / d).toInt()
        hv.post { hv.updateAppWidgetSize(null, w, h, w, h) }
        return hv
    }

    private fun rowsOf(page: Int) = if (page == -1) 1 else rows

    private fun free(page: Int, x: Int, y: Int, sx: Int, sy: Int, ignore: Item?) =
        items.none { it !== ignore && it.page == page && x < it.x + it.sx && it.x < x + sx && y < it.y + it.sy && it.y < y + sy }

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

    /** После смены размера иконок/сетки возвращаем элементы в границы. */
    private fun normalize() {
        for (it0 in items.toList()) {
            val mr = rowsOf(it0.page)
            it0.sx = min(it0.sx, cols); it0.sy = min(it0.sy, mr)
            if (it0.x + it0.sx <= cols && it0.y + it0.sy <= mr) continue
            val spot = findFree(it0.page, min(it0.x, cols - it0.sx), min(it0.y, mr - it0.sy), it0.sx, it0.sy, it0)
            if (spot != null) { it0.x = spot.first; it0.y = spot.second; continue }
            var ok = false
            for (p in 0 until pageCount) {
                val sy = min(it0.sy, rows)
                val s = findFree(p, 0, 0, it0.sx, sy, it0) ?: continue
                it0.page = p; it0.sy = sy; it0.x = s.first; it0.y = s.second; ok = true; break
            }
            if (!ok) {
                if (it0.type == 1) host.deleteAppWidgetId(it0.widgetId)
                items.remove(it0)
            }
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

    private fun updateDots(sel: Int) {
        for (i in 0 until dots.childCount) {
            val on = i == sel
            dots.getChildAt(i).animate().alpha(if (on) 1f else 0.4f)
                .scaleX(if (on) 1.5f else 1f).scaleY(if (on) 1.5f else 1f).setDuration(200).start()
        }
    }

    // ------------------------------------------------------------ launch / drawer

    private fun launch(e: AppEntry, v: View) {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(e.cn)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            val o = ActivityOptions.makeScaleUpAnimation(v, 0, 0, v.width, v.height)
            startActivity(i, o.toBundle())
        } catch (ex: Exception) { toast("Не удалось открыть приложение") }
    }

    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        drawer.visibility = View.VISIBLE
        drawer.alpha = 0f
        drawer.translationY = root.height * 0.18f
        drawer.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(340)
            .setInterpolator(DecelerateInterpolator(1.8f)).start()
        content.animate().scaleX(0.9f).scaleY(0.9f).alpha(0f).setStartDelay(0).setDuration(340).start()
        drawer.rv.post {
            for (i in 0 until drawer.rv.childCount) {
                val c = drawer.rv.getChildAt(i)
                c.alpha = 0f; c.scaleX = 0.7f; c.scaleY = 0.7f
                c.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(60L + i * 18L).setDuration(300)
                    .setInterpolator(OvershootInterpolator(1.6f)).start()
            }
        }
    }

    private fun closeDrawer(animate: Boolean = true) {
        if (!drawerOpen) return
        drawerOpen = false
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        val end = Runnable { drawer.visibility = View.GONE; drawer.reset() }
        if (!animate) {
            drawer.animate().cancel(); content.animate().cancel()
            end.run()
            content.alpha = 1f; content.scaleX = 1f; content.scaleY = 1f
            return
        }
        drawer.animate().alpha(0f).translationY(root.height * 0.12f).setStartDelay(0).setDuration(240)
            .setInterpolator(AccelerateInterpolator()).withEndAction(end).start()
        content.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(0).setDuration(260).start()
    }

    // ------------------------------------------------------------ menus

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

    private fun showAppMenu(e: AppEntry, item: Item?) {
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        fun add(l: String, a: () -> Unit) { labels.add(l); acts.add(a) }
        if (item == null) add("На рабочий стол") { addAppToHome(e) }
        else add("Убрать с экрана") { removeItem(item) }
        add("Сменить иконку…") {
            iconTarget = e
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_ICON)
        }
        add("Сбросить иконку") { Icons.customFile(this, e).delete(); refreshAll() }
        add("О приложении") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${e.cn.packageName}")))
        }
        add("Удалить") { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${e.cn.packageName}"))) }
        AlertDialog.Builder(this).setTitle(e.label)
            .setItems(labels.toTypedArray()) { _, i -> acts[i]() }.show()
    }

    private fun showWidgetMenu(item: Item) {
        val l = arrayOf("Шире", "Уже", "Выше", "Ниже", "Убрать")
        AlertDialog.Builder(this).setTitle("Виджет").setItems(l) { _, i ->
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
        val nsx = (item.sx + dx).coerceIn(1, cols)
        val nsy = (item.sy + dy).coerceIn(1, rows)
        val nx = min(item.x, cols - nsx)
        val ny = min(item.y, rows - nsy)
        if (free(item.page, nx, ny, nsx, nsy, item)) {
            item.sx = nsx; item.sy = nsy; item.x = nx; item.y = ny
            save(); render()
        } else toast("Нет места")
    }

    private fun refreshAll() { render(); drawer.refresh() }

    private fun removeItem(item: Item) {
        if (item.type == 1) host.deleteAppWidgetId(item.widgetId)
        items.remove(item); save(); render()
    }

    private fun addAppToHome(e: AppEntry) {
        for (p in (listOf(pager.currentItem) + (0 until pageCount)).distinct()) {
            val s = findFree(p, 0, 0, 1, 1, null) ?: continue
            items.add(Item(System.nanoTime(), 0, p, s.first, s.second, 1, 1, e.cn.flattenToString(), -1))
            save(); render(); closeDrawer(); pager.setCurrentItem(p, false)
            return
        }
        toast("На рабочих столах нет места")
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
            if (n in 0 until pageCount) pager.setCurrentItem(n, true)
        }
        root.postDelayed(edgeRun, 600)
    }

    private fun cancelEdge() { edgeRun?.let { root.removeCallbacks(it) }; edgeRun = null; edgeDir = 0 }

    private fun handleDrop(item: Item, x: Float, y: Float) {
        if (y <= removeZone.bottom) { removeItem(item); return }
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
        val spot = findFree(page, cx, cy, sx, sy, item)
        if (spot == null) { toast("Нет места"); return }
        val same = page == item.page && spot.first == item.x && spot.second == item.y
        item.page = page; item.x = spot.first; item.y = spot.second; item.sy = sy
        save()
        if (same) root.post {
            if (item.type == 0) Repo.find(item.cn)?.let { showAppMenu(it, item) } else showWidgetMenu(item)
        }
    }

    // ------------------------------------------------------------ widgets

    private fun spanFor(p: AppWidgetProviderInfo): Pair<Int, Int> {
        val cw = max(1, pager.width / cols)
        val ch = max(1, pager.height / rows)
        return ceil(p.minWidth.toFloat() / cw).toInt().coerceIn(1, cols) to
                ceil(p.minHeight.toFloat() / ch).toInt().coerceIn(1, rows)
    }

    private fun pickWidget() {
        val pm = packageManager
        val list = mgr.installedProviders.sortedBy { it.loadLabel(pm)?.lowercase() ?: "" }
        val names = list.map { p ->
            val (sx, sy) = spanFor(p)
            val app = try { pm.getApplicationLabel(pm.getApplicationInfo(p.provider.packageName, 0)).toString() }
            catch (e: Exception) { p.provider.packageName }
            "$app · ${p.loadLabel(pm)}  (${sx}×${sy})"
        }
        AlertDialog.Builder(this).setTitle("Выберите виджет")
            .setItems(names.toTypedArray()) { _, i -> addWidget(list[i]) }.show()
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
        var placed = false
        for (page in (listOf(pager.currentItem) + (0 until pageCount)).distinct()) {
            val s = findFree(page, 0, 0, sx, sy, null) ?: continue
            items.add(Item(System.nanoTime(), 1, page, s.first, s.second, sx, sy, p.provider.flattenToString(), pendingId))
            save(); render(); pager.setCurrentItem(page, true)
            placed = true; break
        }
        if (!placed) { toast("Нет места для виджета"); host.deleteAppWidgetId(pendingId) }
        pendingId = -1; pendingInfo = null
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
            refreshAll()
        } catch (ex: Exception) { toast("Не удалось загрузить картинку") }
    }
}
