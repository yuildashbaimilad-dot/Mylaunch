package com.example.launcher

import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.app.WallpaperManager
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.provider.MediaStore
import android.provider.Settings
import android.util.TypedValue
import android.view.DragEvent
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Лаунчер без меню приложений: все приложения лежат на рабочих столах, есть док,
 * папки 1×1 / 2×1 / 1×2 / 2×2 / 4×4, виджеты, поиск и размытие во время анимаций.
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
    private lateinit var glance: TextClock
    private lateinit var searchPill: TextView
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

    private var overlay: View? = null
    private var searchPanel: LinearLayout? = null
    private var insetTop = 0
    private var insetBottom = 0
    private var imeBottom = 0
    private var blurAnim: ValueAnimator? = null
    private var contentBlur = 0f

    private var lockView: LockScreenView? = null
    private var showLockOnResume = false
    private var resumed = false
    private var sensorMgr: SensorManager? = null
    private var tiltInit = false
    private var bx = 0f
    private var by = 0f
    private var tx = 0f
    private var ty = 0f

    private fun nextId() = ++idSeq

    private fun glass(r: Int, color: Int) = GradientDrawable().apply {
        cornerRadius = dp(r).toFloat(); setColor(color); setStroke(dp(1), 0x22FFFFFF)
    }

    // ------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        mgr = AppWidgetManager.getInstance(this)
        host = LauncherHost(this)
        Repo.reload(this)
        items.addAll(Store.load(this))
        pageCount = max(Prefs.minPages(this), (items.filter { it.page >= 0 }.maxOfOrNull { it.page } ?: 0) + 1)
        lastRev = Prefs.rev(this)
        Fx.load(this)

        root = FrameLayout(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Pixel-стиль: дата сверху
        glance = TextClock(this).apply {
            format12Hour = "EEE, d MMM"; format24Hour = "EEE, d MMM"
            textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER_VERTICAL
            setShadowLayer(10f, 0f, 2f, 0x66000000)
            setPadding(dp(26), dp(6), dp(26), 0)
        }
        content.addView(glance, LinearLayout.LayoutParams(MATCH, dp(56)))

        pager = ViewPager2(this).apply {
            adapter = PageAdapter()
            offscreenPageLimit = pageCount
            setPageTransformer { page, pos -> transformPage(page, pos) }
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = updateDots(position)
                override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                    if (Fx.parallax && pageCount > 1) wallpaperOffset((position + positionOffset) / (pageCount - 1))
                }
            })
        }
        content.addView(pager, LinearLayout.LayoutParams(MATCH, 0, 1f))

        dots = LinearLayout(this).apply { gravity = Gravity.CENTER }
        content.addView(dots, LinearLayout.LayoutParams(MATCH, dp(24)))
        rebuildDots()

        dock = CellLayout(this).apply {
            rows = 1
            background = glass(28, 0x33FFFFFF)
            setOnLongClickListener { showHomeMenu(); true }
        }
        content.addView(dock, LinearLayout.LayoutParams(MATCH, dp(96)).apply { bottomMargin = dp(10) })

        // Pixel-стиль: светлая строка поиска внизу
        searchPill = TextView(this).apply {
            text = "🔍   Поиск приложений"; textSize = 16f; setTextColor(0xFF5F6368.toInt())
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(22), 0, dp(22), 0)
            background = GradientDrawable().apply { cornerRadius = dp(26).toFloat(); setColor(0xF2FFFFFF.toInt()) }
            elevation = dp(3).toFloat()
            setOnClickListener { openSearch() }
            pressAnim()
        }
        content.addView(searchPill, LinearLayout.LayoutParams(MATCH, dp(48)).apply { setMargins(dp(16), 0, dp(16), dp(10)) })
        applyLayoutPrefs()
        root.addView(content, FrameLayout.LayoutParams(MATCH, MATCH))

        removeZone = TextView(this).apply {
            text = "🗑  Удалить"; setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setBackgroundColor(0xCCD32F2F.toInt()); visibility = View.GONE
        }
        root.addView(removeZone, FrameLayout.LayoutParams(MATCH, dp(64)))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, ins ->
            val s = ins.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = ins.getInsets(WindowInsetsCompat.Type.ime())
            val changed = s.top != insetTop || s.bottom != insetBottom
            insetTop = s.top; insetBottom = s.bottom; imeBottom = ime.bottom
            content.setPadding(0, s.top, 0, s.bottom)
            (removeZone.layoutParams as FrameLayout.LayoutParams).topMargin = s.top
            searchPanel?.setPadding(0, s.top + dp(8), 0, max(s.bottom, ime.bottom))
            if (changed) root.post { relayoutGrid() }
            ins
        }
        content.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if (r - l != orr - ol || b - t != ob - ot) root.post { relayoutGrid() }
        }
        root.setOnDragListener(dragListener)
        root.postDelayed({ popIn = false }, 1500)
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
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
        resumed = true
        if (overlay == null && lockView == null) restoreContent()
        startTilt()
        if (showLockOnResume) { showLockOnResume = false; root.post { showLock() } }
        val r = Prefs.rev(this)
        if (r != lastRev) {
            lastRev = r
            Fx.load(this)
            popIn = true
            root.postDelayed({ popIn = false }, 1200)
            relayoutGrid()
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        stopTilt()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(screenReceiver) } catch (e: Exception) { }
    }

    /** После блокировки экрана (если включено в настройках) показываем экран с часами. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (resumed && Prefs.lockAuto(this@MainActivity)) showLockOnResume = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (lockView == null && intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (overlay != null) closeOverlay() else pager.setCurrentItem(0, true)
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (lockView != null) return
        if (overlay != null) closeOverlay() else pager.setCurrentItem(0, true)
    }

    // свайп вниз по рабочему столу -> поиск
    private val gesture by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || overlay != null || lockView != null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (dy > dp(110) && abs(dy) > abs(dx) * 1.5f && vy > 1000) openSearch()
                return false
            }
        })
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

    private fun reloadApps() {
        runOnUiThread { Repo.reload(this); render() }
    }

    // ------------------------------------------------------------ экран блокировки (внутри лаунчера)

    private fun showLock() {
        if (lockView != null || overlay != null) return
        val v = LockScreenView(this) { dismissLock() }
        v.setInsets(insetTop, insetBottom)
        root.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
        lockView = v
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(fx(320)).start()
        v.playIntro()
        dimContent(1.12f, 0f, 24f, 380)      // рабочий стол «уезжает» вглубь и размывается
    }

    private fun dismissLock() {
        val v = lockView ?: return
        lockView = null
        root.removeView(v)
        restoreContent()
    }

    // ------------------------------------------------------------ параллакс при наклоне

    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val ax = (-e.values[0] / 9.81f).coerceIn(-1f, 1f)
            val ay = (e.values[2] / 9.81f).coerceIn(-1f, 1f)
            if (!tiltInit) { bx = ax; by = ay; tx = 0f; ty = 0f; tiltInit = true }
            bx += (ax - bx) * 0.004f; by += (ay - by) * 0.004f      // «нулевой» наклон = как вы держите телефон
            tx += ((ax - bx) - tx) * 0.15f; ty += ((ay - by) - ty) * 0.15f
            applyTilt(tx.coerceIn(-0.5f, 0.5f) * 2f, ty.coerceIn(-0.5f, 0.5f) * 2f)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun applyTilt(x: Float, y: Float) {
        val m = dp(10).toFloat()
        pager.translationX = x * m * 0.7f; pager.translationY = y * m * 0.5f
        dock.translationX = x * m * 1.3f; dock.translationY = y * m * 0.9f
        glance.translationX = x * m * 0.4f; glance.translationY = y * m * 0.3f
        searchPill.translationX = x * m * 1.1f; searchPill.translationY = y * m * 0.8f
        lockView?.setTilt(x, y)
    }

    private fun startTilt() {
        if (!Fx.tilt) { applyTilt(0f, 0f); return }
        val sm = getSystemService(SensorManager::class.java) ?: return
        val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensorMgr = sm
        tiltInit = false
        sm.registerListener(tiltListener, s, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopTilt() {
        sensorMgr?.unregisterListener(tiltListener)
        sensorMgr = null
    }

    // ------------------------------------------------------------ page effects / parallax

    /** Эффекты перелистывания: 0 параллакс, 1 Pixel, 2 3D-поворот, 3 без эффекта. */
    private fun transformPage(page: View, pos: Float) {
        val a = min(abs(pos), 1f)
        val p = pos.coerceIn(-1f, 1f)
        var shift = false
        when (Fx.pageFx) {
            0 -> {
                page.alpha = 1f - a * 0.45f
                val s = 1f - a * 0.06f
                page.scaleX = s; page.scaleY = s; page.rotationY = 0f
                shift = true
            }
            1 -> {
                page.alpha = 1f - a * 0.3f
                val s = 1f - a * 0.03f
                page.scaleX = s; page.scaleY = s; page.rotationY = 0f
            }
            2 -> {
                page.alpha = 1f - a * 0.55f
                val s = 1f - a * 0.1f
                page.scaleX = s; page.scaleY = s
                page.cameraDistance = 9000f * resources.displayMetrics.density
                page.rotationY = -pos * 12f
            }
            else -> { page.alpha = 1f; page.scaleX = 1f; page.scaleY = 1f; page.rotationY = 0f }
        }
        // глубина: иконки в разных колонках едут с разной скоростью
        val cl = page as? CellLayout
        if (cl != null) for (i in 0 until cl.childCount) {
            val ch = cl.getChildAt(i)
            val lp = ch.layoutParams as? CellLp ?: continue
            ch.translationX = if (shift) {
                val depth = (lp.cx + lp.sx / 2f) / max(1, cols) - 0.5f
                p * cl.width * (0.12f + depth * 0.3f)
            } else 0f
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val blurred = (Fx.pageFx == 0 || Fx.pageFx == 2) && a >= 0.03f
            page.setBlur(if (blurred) (a * 16f).roundToInt().toFloat() else 0f)
        }
    }

    /** Параллакс обоев: фон смещается вместе со страницами. */
    private fun wallpaperOffset(x: Float) {
        val tok = root.windowToken ?: return
        try { WallpaperManager.getInstance(this).setWallpaperOffsets(tok, x.coerceIn(0f, 1f), 0.5f) } catch (e: Exception) { }
    }

    private fun applyLayoutPrefs() {
        glance.visibility = if (Prefs.glance(this)) View.VISIBLE else View.GONE
        searchPill.visibility = if (Prefs.search(this)) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------ blur / dim animations

    private fun blurContent(to: Float, dur: Long) {
        if (Build.VERSION.SDK_INT < 31) return
        blurAnim?.cancel()
        blurAnim = ValueAnimator.ofFloat(contentBlur, to).apply {
            duration = dur
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { contentBlur = it.animatedValue as Float; content.setBlur(contentBlur) }
            start()
        }
    }

    private fun dimContent(scale: Float, alpha: Float, blur: Float, dur: Long = 280) {
        content.animate().scaleX(scale).scaleY(scale).alpha(alpha).setStartDelay(0)
            .setDuration(fx(dur)).setInterpolator(Emphasized).start()
        blurContent(blur, fx(dur))
    }

    private fun restoreContent() = dimContent(1f, 1f, 0f, 300)

    // ------------------------------------------------------------ grid / render

    private fun relayoutGrid() { computeGrid(); render() }

    /** Сетка зависит только от колонок/строк и размера экрана, но не от размера иконки. */
    private fun computeGrid() {
        applyLayoutPrefs()
        if (!Fx.parallax) wallpaperOffset(0.5f)
        val w = content.width
        val h = content.height - content.paddingTop - content.paddingBottom
        if (w <= 0 || h <= 0) return
        cols = Prefs.cols(this)
        rows = Prefs.rows(this)
        cellW = w / cols
        val fixed = (if (glance.visibility == View.VISIBLE) dp(56) else 0) + dp(24) + dp(10) +
                (if (searchPill.visibility == View.VISIBLE) dp(58) else 0)
        cellH = max(dp(40), (h - fixed) / (rows + 1))
        val labelH = if (Prefs.labels(this)) dp(22) else 0
        val maxIcon = min(cellW - dp(8), cellH - labelH - dp(6))
        iconDp = (min(dp(Prefs.iconDp(this)), maxIcon) / resources.displayMetrics.density).toInt().coerceAtLeast(24)
        (dock.layoutParams as LinearLayout.LayoutParams).height = cellH
        dock.requestLayout()
        gridReady = true
    }

    private fun render() {
        if (!gridReady) return
        initDock()
        syncApps()
        normalize()
        setPageCount(max(Prefs.minPages(this), (items.filter { it.page >= 0 }.maxOfOrNull { it.page } ?: 0) + 1))
        for ((p, cl) in pages.toMap()) fill(cl, p)
        fill(dock, -1)
    }

    private fun defaultPackages(): List<String> {
        val pm = packageManager
        val res = ArrayList<String>()
        fun add(i: Intent) {
            val pkg = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            if (pkg != null && pkg != "android" && pkg !in res) res.add(pkg)
        }
        add(Intent(Intent.ACTION_DIAL))
        add(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING))
        add(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")))
        add(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
        return res
    }

    /** При первом запуске кладём в док телефон, сообщения, браузер и камеру. */
    private fun initDock() {
        if (Prefs.dockInit(this) || Repo.apps.isEmpty()) return
        Prefs.setDockInit(this, true)
        var x = 0
        for (pkg in defaultPackages()) {
            if (x >= cols) break
            val e = Repo.apps.firstOrNull { it.cn.packageName == pkg } ?: continue
            val key = e.cn.flattenToString()
            items.removeAll { it.type == 0 && it.cn == key }
            if (!free(-1, x, 0, 1, 1, null)) { x++; continue }
            items.add(Item(nextId(), 0, -1, x++, 0, 1, 1, key, -1))
        }
    }

    /** Все установленные приложения автоматически лежат на столах или в папках. */
    private fun syncApps() {
        if (Repo.apps.isEmpty()) return
        items.removeAll { it.type == 0 && Repo.find(it.cn) == null }
        for (f in items) if (f.type == 2) f.kids.removeAll { Repo.find(it) == null }
        val have = HashSet<String>()
        for (i in items) {
            if (i.type == 0) have.add(i.cn) else if (i.type == 2) have.addAll(i.kids)
        }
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
            2 -> makeFolder(item)
            else -> makeWidget(item) ?: return
        }
        cl.addView(v, CellLp(item.x, item.y, item.sx, item.sy))
        if (popIn) {
            v.alpha = 0f; v.scaleX = 0.6f; v.scaleY = 0.6f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(min(index, 20) * 22L).setDuration(fx(300))
                .setInterpolator(OvershootInterpolator(1.4f)).start()
        }
    }

    // ------------------------------------------------------------ folders

    private fun makeFolder(item: Item): View {
        val ctx = this
        val apps = item.kids.mapNotNull { Repo.find(it) }
        val frame = FrameLayout(this).apply { setPadding(dp(3), dp(3), dp(3), dp(3)) }

        if (item.sx == 1 && item.sy == 1) {
            val cell = FolderPreviewCell(this).apply {
                bind(iconDp, Prefs.labels(ctx), item.name, apps.take(4).map { Icons.load(ctx, it) })
                setOnClickListener { openFolder(item) }
                setOnLongClickListener { startDrag(frame, item); true }
            }
            frame.addView(cell, FrameLayout.LayoutParams(MATCH, MATCH))
            return frame
        }

        val card = FrameLayout(this).apply {
            background = glass(22, 0x40FFFFFF)
            setOnClickListener { openFolder(item) }
            setOnLongClickListener { startDrag(frame, item); true }
        }
        frame.addView(card, FrameLayout.LayoutParams(MATCH, MATCH))
        val slots = item.sx * item.sy
        val overflow = apps.size > slots
        val show = if (overflow) slots - 1 else apps.size
        val inner = CellLayout(this).apply { cols = item.sx; rows = item.sy }
        for (i in 0 until show) {
            val e = apps[i]
            val ic = IconCell(this).apply {
                setup(max(24, iconDp - 6), Prefs.labels(ctx)); bind(e)
                setOnClickListener { launch(e, it) }
                setOnLongClickListener { startDrag(frame, item); true }
            }
            inner.addView(ic, CellLp(i % item.sx, i / item.sx))
        }
        if (overflow) {
            val more = TextView(this).apply {
                text = "+${apps.size - show}"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setOnClickListener { openFolder(item) }
                setOnLongClickListener { startDrag(frame, item); true }
            }
            inner.addView(more, CellLp(show % item.sx, show / item.sx))
        }
        card.addView(inner, FrameLayout.LayoutParams(MATCH, MATCH))
        if (apps.isEmpty()) card.addView(TextView(this).apply {
            text = "${item.name}\nПеретащите сюда приложения"
            setTextColor(0xAAFFFFFF.toInt()); gravity = Gravity.CENTER; textSize = 13f
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        return frame
    }

    private fun openFolder(item: Item) {
        if (overlay != null) return
        val ctx = this
        val apps = item.kids.mapNotNull { Repo.find(it) }
        val ov = FrameLayout(this).apply { setBackgroundColor(0x55000000); setOnClickListener { closeOverlay() } }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = glass(30, 0xE61C1C26.toInt())
            setPadding(dp(10), dp(16), dp(10), dp(12))
            isClickable = true
        }
        val title = TextView(this).apply {
            text = item.name; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }
        title.setOnClickListener {
            prompt("Название папки", item.name) { n ->
                if (n.isNotEmpty()) { item.name = n; save(); title.text = n; render() }
            }
        }
        card.addView(title, LinearLayout.LayoutParams(MATCH, WRAP))
        val c = min(cols, 4)
        if (apps.isEmpty()) {
            card.addView(TextView(this).apply {
                text = "Пусто. Перетащите приложения на папку на рабочем столе."
                setTextColor(0x99FFFFFF.toInt()); gravity = Gravity.CENTER
                setPadding(dp(16), dp(24), dp(16), dp(24))
            })
        } else {
            val ad = AppAdapter(
                { e, v -> launch(e, v); root.postDelayed({ closeOverlay(false, false) }, 450) },
                { e -> showFolderAppMenu(item, e) })
            ad.list = apps; ad.iconDp = iconDp; ad.labels = Prefs.labels(this); ad.cellH = cellH
            val rowsN = ceil(apps.size / c.toFloat()).toInt()
            val h = min(rowsN * cellH, (root.height * 0.6f).toInt())
            val rv = RecyclerView(this).apply { layoutManager = GridLayoutManager(ctx, c); adapter = ad }
            card.addView(rv, LinearLayout.LayoutParams(MATCH, h))
        }
        ov.addView(card, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER).apply { setMargins(dp(20), 0, dp(20), 0) })
        root.addView(ov, FrameLayout.LayoutParams(MATCH, MATCH))
        overlay = ov
        ov.alpha = 0f; card.scaleX = 0.8f; card.scaleY = 0.8f
        ov.animate().alpha(1f).setDuration(fx(220)).start()
        card.animate().scaleX(1f).scaleY(1f).setDuration(fx(320)).setInterpolator(OvershootInterpolator(1.1f)).start()
        dimContent(0.95f, 0.8f, 16f)
    }

    private fun showFolderAppMenu(folder: Item, e: AppEntry) {
        val l = arrayOf("Убрать из папки", "Сменить иконку…", "Сбросить иконку", "О приложении", "Удалить приложение")
        AlertDialog.Builder(this).setTitle(e.label).setItems(l) { _, i ->
            when (i) {
                0 -> { folder.kids.remove(e.cn.flattenToString()); save(); closeOverlay(false); render(); openFolder(folder) }
                1 -> pickIcon(e)
                2 -> { Icons.customFile(this, e).delete(); closeOverlay(false); render(); openFolder(folder) }
                3 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${e.cn.packageName}")))
                4 -> uninstall(e)
            }
        }.show()
    }

    private fun showFolderMenu(item: Item) {
        val l = arrayOf("Открыть", "Переименовать", "Размер…", "Удалить папку")
        AlertDialog.Builder(this).setTitle(item.name).setItems(l) { _, i ->
            when (i) {
                0 -> openFolder(item)
                1 -> prompt("Название папки", item.name) { n -> if (n.isNotEmpty()) { item.name = n; save(); render() } }
                2 -> chooseSize { sx, sy -> if (!resizeTo(item, sx, sy)) toast("Нет места") }
                3 -> removeItem(item)
            }
        }.show()
    }

    private fun chooseSize(done: (Int, Int) -> Unit) {
        val sizes = arrayOf(1 to 1, 2 to 1, 1 to 2, 2 to 2, 4 to 4)
        val names = sizes.map { "${it.first}×${it.second}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Размер папки").setItems(names) { _, i ->
            done(sizes[i].first, sizes[i].second)
        }.show()
    }

    private fun newFolder() {
        chooseSize { sx, sy ->
            prompt("Название папки", "Папка") { n ->
                val item = Item(nextId(), 2, 0, 0, 0, min(sx, cols), min(sy, rows), "", -1, if (n.isEmpty()) "Папка" else n)
                placeNew(item)
            }
        }
    }

    private fun prompt(title: String, initial: String, ok: (String) -> Unit) {
        val et = EditText(this).apply { setText(initial); setSingleLine(); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle(title).setView(et)
            .setPositiveButton("OK") { _, _ -> ok(et.text.toString().trim()) }
            .setNegativeButton("Отмена", null).show()
    }

    // ------------------------------------------------------------ search

    private fun openSearch() {
        if (overlay != null) return
        val ctx = this
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x66080810)
            setPadding(0, insetTop + dp(8), 0, max(insetBottom, imeBottom))
        }
        val et = EditText(this).apply {
            hint = "Поиск приложений"; setHintTextColor(0x99FFFFFF.toInt()); setTextColor(Color.WHITE)
            textSize = 17f; setSingleLine(); imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = glass(26, 0x33FFFFFF)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val hint = TextView(this).apply {
            text = "Введите название приложения"; setTextColor(0x99FFFFFF.toInt()); gravity = Gravity.CENTER
            textSize = 15f; setPadding(0, dp(40), 0, 0)
        }
        val ad = AppAdapter(
            { e, v -> launch(e, v); root.postDelayed({ closeOverlay(false, false) }, 450) },
            { e -> showAppMenu(e) })
        ad.iconDp = iconDp; ad.labels = Prefs.labels(this); ad.cellH = cellH
        val rv = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(ctx, cols)
            adapter = ad
            clipToPadding = false
            setPadding(dp(8), dp(8), dp(8), dp(16))
        }
        et.doAfterTextChanged { t ->
            val q = t?.toString()?.trim()?.lowercase() ?: ""
            ad.list = if (q.isEmpty()) emptyList() else Repo.apps.filter { it.label.lowercase().contains(q) }
            ad.notifyDataSetChanged()
            hint.visibility = if (q.isEmpty()) View.VISIBLE else View.GONE
        }
        et.setOnEditorActionListener { _, _, _ ->
            ad.list.firstOrNull()?.let { launch(it, et); root.postDelayed({ closeOverlay(false, false) }, 450) }
            true
        }
        panel.addView(et, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), dp(8), dp(16), dp(4)) })
        panel.addView(hint, LinearLayout.LayoutParams(MATCH, WRAP))
        panel.addView(rv, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(panel, FrameLayout.LayoutParams(MATCH, MATCH))
        overlay = panel; searchPanel = panel

        panel.alpha = 0f; panel.translationY = dp(28).toFloat()
        panel.animate().alpha(1f).translationY(0f).setDuration(fx(300)).setInterpolator(Emphasized).start()
        dimContent(0.94f, 0.6f, 22f, 300)
        et.requestFocus()
        et.postDelayed({ imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT) }, 150)
    }

    private fun closeOverlay(animate: Boolean = true, restore: Boolean = true) {
        val ov = overlay ?: return
        overlay = null; searchPanel = null
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(root.windowToken, 0)
        if (animate) {
            ov.animate().alpha(0f).setDuration(fx(200)).setInterpolator(Accelerated)
                .withEndAction { root.removeView(ov) }.start()
        } else root.removeView(ov)
        if (restore) restoreContent()
    }

    // ------------------------------------------------------------ widgets view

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

    private fun place(item: Item): Boolean {
        for (p in 0 until 60) {
            val s = firstFree(p, item.sx, item.sy, null) ?: continue
            item.page = p; item.x = s.first; item.y = s.second
            items.add(item)
            return true
        }
        return false
    }

    /** Ставит крупный элемент (виджет/папку) в точку; мешающие иконки переезжают на свободные места. */
    private fun placeWidgetAt(item: Item, page: Int, x: Int, y: Int): Boolean {
        val ov = overlapping(page, x, y, item.sx, item.sy, item)
        if (ov.any { it.type != 0 }) return false
        items.removeAll(ov)
        item.page = page; item.x = x; item.y = y
        if (!items.contains(item)) items.add(item)
        for (o in ov) place(o)
        return true
    }

    private fun placeNew(item: Item) {
        val cur = pager.currentItem
        var page = cur
        var pos: Pair<Int, Int>? = firstFree(cur, item.sx, item.sy, null)
        if (pos == null) {
            loop@ for (y in 0..(rows - item.sy)) for (x in 0..(cols - item.sx)) {
                if (overlapping(cur, x, y, item.sx, item.sy, null).none { it.type != 0 }) { pos = x to y; break@loop }
            }
        }
        if (pos == null) { page = pageCount; pos = 0 to 0 }
        placeWidgetAt(item, page, pos.first, pos.second)
        save(); render()
        root.post { pager.setCurrentItem(page, true) }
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
        try { WallpaperManager.getInstance(this).setWallpaperOffsetSteps(1f / max(1, nn - 1), 1f) } catch (e: Exception) { }
        rebuildDots()
    }

    /** Точки страниц: по нажатию — переход на страницу. */
    private fun rebuildDots() {
        dots.removeAllViews()
        for (i in 0 until pageCount) {
            val cell = FrameLayout(this).apply { setOnClickListener { pager.setCurrentItem(i, true) } }
            cell.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
            }, FrameLayout.LayoutParams(dp(7), dp(7), Gravity.CENTER))
            dots.addView(cell, LinearLayout.LayoutParams(dp(22), dp(24)))
        }
        updateDots(if (::pager.isInitialized) pager.currentItem else 0)
    }

    private fun updateDots(sel: Int) {
        for (i in 0 until dots.childCount) {
            val on = i == sel
            (dots.getChildAt(i) as ViewGroup).getChildAt(0).animate().alpha(if (on) 1f else 0.4f)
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
            dimContent(1.1f, 0.5f, 18f, 260)   // «приближение» и размытие рабочего стола при запуске
        } catch (ex: Exception) { toast("Не удалось открыть приложение") }
    }

    private fun showHomeMenu() {
        val l = arrayOf("Экран блокировки", "Новая папка", "Виджеты", "Добавить страницу",
            "Убрать пустую страницу", "Обои", "Настройки лаунчера")
        AlertDialog.Builder(this).setItems(l) { _, i ->
            when (i) {
                0 -> showLock()
                1 -> newFolder()
                2 -> pickWidget()
                3 -> {
                    Prefs.setMinPages(this, pageCount + 1); render()
                    root.post { pager.setCurrentItem(pageCount - 1, true) }
                }
                4 -> if (pageCount > 1 && items.none { it.page == pageCount - 1 }) {
                    Prefs.setMinPages(this, pageCount - 1); render()
                } else toast("Последняя страница не пустая")
                5 -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SET_WALLPAPER), "Обои"))
                6 -> startActivity(Intent(this, SettingsActivity::class.java))
            }
        }.show()
    }

    private fun showAppMenu(e: AppEntry) {
        val l = arrayOf("Сменить иконку…", "Сбросить иконку", "О приложении", "Удалить приложение")
        AlertDialog.Builder(this).setTitle(e.label).setItems(l) { _, i ->
            when (i) {
                0 -> pickIcon(e)
                1 -> { Icons.customFile(this, e).delete(); render() }
                2 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${e.cn.packageName}")))
                3 -> uninstall(e)
            }
        }.show()
    }

    private fun pickIcon(e: AppEntry) {
        iconTarget = e
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), REQ_ICON)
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

    private fun resizeTo(item: Item, sx: Int, sy: Int): Boolean {
        val osx = item.sx; val osy = item.sy
        val nsx = sx.coerceIn(1, cols)
        val nsy = sy.coerceIn(1, rows)
        val nx = min(item.x, cols - nsx)
        val ny = min(item.y, rows - nsy)
        item.sx = nsx; item.sy = nsy
        if (placeWidgetAt(item, item.page, nx, ny)) { save(); render(); return true }
        item.sx = osx; item.sy = osy
        return false
    }

    private fun resize(item: Item, dx: Int, dy: Int) {
        if (resizeTo(item, item.sx + dx, item.sy + dy)) root.post { showWidgetMenu(item) } else toast("Нет места")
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
            removeZone.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(Emphasized).start()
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
        root.postDelayed(edgeRun, 500)
    }

    private fun cancelEdge() { edgeRun?.let { root.removeCallbacks(it) }; edgeRun = null; edgeDir = 0 }

    private fun handleDrop(item: Item, x: Float, y: Float) {
        if (y <= removeZone.bottom) {
            if (item.type == 0) Repo.find(item.cn)?.let { uninstall(it) } else removeItem(item)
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
            if (occ != null && occ.type == 2) {                 // приложение -> в папку
                occ.kids.add(item.cn); items.remove(item); save()
                toast("В папку «${occ.name}»")
                return
            } else if (occ != null && occ.type == 0) {          // обмен местами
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
            when (item.type) {
                0 -> Repo.find(item.cn)?.let { showAppMenu(it) }
                2 -> showFolderMenu(item)
                else -> showWidgetMenu(item)
            }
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
        pendingId = -1; pendingInfo = null
        placeNew(item)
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
