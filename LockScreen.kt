package com.example.launcher

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.TextPaint
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextClock
import android.widget.TextView
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Огромные часы, которые можно растягивать (как на экранах блокировки iOS / HyperOS):
 * sx / sy — растяжение по ширине и высоте, rubber — «резинка» при вытягивании вниз.
 */
class StretchClock(c: Context) : View(c) {
    var sx = 1f
    var sy = 1.3f
    var weight = 700
        set(v) { field = v; rebuildTypeface(); invalidate() }
    var stacked = true
        set(v) { field = v; invalidate() }
    var rubber = 0f
        set(v) { field = v; invalidate() }

    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        setShadowLayer(28f, 0f, 8f, 0x55000000)
    }
    private val bounds = Rect()
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            invalidate()
            handler.postDelayed(this, 60000 - System.currentTimeMillis() % 60000 + 50)
        }
    }

    init { rebuildTypeface() }

    private fun rebuildTypeface() {
        paint.typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, weight, false)
        else if (weight >= 600) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); handler.post(tick) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); handler.removeCallbacks(tick) }

    override fun onDraw(c: Canvas) {
        val cal = Calendar.getInstance()
        val is24 = DateFormat.is24HourFormat(context)
        val h = if (is24) cal.get(Calendar.HOUR_OF_DAY) else cal.get(Calendar.HOUR).let { if (it == 0) 12 else it }
        val hh = if (is24) "%02d".format(h) else h.toString()
        val mm = "%02d".format(cal.get(Calendar.MINUTE))
        val w = width.toFloat()
        val hgt = height.toFloat()
        paint.shader = LinearGradient(0f, -hgt / 2, 0f, hgt / 2, 0xFFFFFFFF.toInt(), 0xBFFFFFFF.toInt(), Shader.TileMode.CLAMP)

        c.save()
        c.translate(w / 2f, hgt / 2f)
        c.scale(sx, sy * (1f + rubber))
        if (stacked) {
            paint.textSize = min(w * 0.62f, hgt * 0.5f)
            paint.getTextBounds("0", 0, 1, bounds)
            val cap = bounds.height().toFloat()
            val gap = cap * 0.14f
            c.drawText(hh, 0f, -gap / 2f, paint)
            c.drawText(mm, 0f, cap + gap / 2f, paint)
        } else {
            paint.textSize = min(w * 0.3f, hgt * 0.5f)
            paint.getTextBounds("0", 0, 1, bounds)
            c.drawText("$hh:$mm", 0f, bounds.height() / 2f, paint)
        }
        c.restore()
    }
}

/**
 * Экран «блокировки» внутри лаунчера: дата, растягиваемые часы, свайп вверх — разблокировать.
 * Щипок двумя пальцами растягивает часы по ширине/высоте, вытягивание вниз — «резинка».
 */
class LockScreenView(ctx: Context, private val onUnlock: () -> Unit) : FrameLayout(ctx) {
    val clock = StretchClock(ctx)
    private val date = TextClock(ctx)
    private val hint = TextView(ctx)
    private val torchBtn = TextView(ctx)
    private val camBtn = TextView(ctx)
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downY = 0f
    private var dragging = false
    private var torchOn = false
    private var bounce: ObjectAnimator? = null

    private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val px = d.previousSpanX
            val py = d.previousSpanY
            if (px > 10f) clock.sx = (clock.sx * (d.currentSpanX / px)).coerceIn(0.5f, 1.7f)
            if (py > 10f) clock.sy = (clock.sy * (d.currentSpanY / py)).coerceIn(0.5f, 2.4f)
            clock.invalidate()
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) { Prefs.setClock(context, clock.sx, clock.sy) }
    })

    init {
        scale.isQuickScaleEnabled = false
        isClickable = true
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x44000000, 0x11000000, 0x88000000))

        clock.sx = Prefs.clockSx(ctx)
        clock.sy = Prefs.clockSy(ctx)
        clock.weight = Prefs.clockWeight(ctx)
        clock.stacked = Prefs.clockStacked(ctx)

        date.apply {
            format12Hour = "EEEE, d MMMM"; format24Hour = "EEEE, d MMMM"
            textSize = 20f; setTextColor(0xE6FFFFFF.toInt()); gravity = Gravity.CENTER
            setShadowLayer(10f, 0f, 2f, 0x66000000)
        }
        addView(date, LayoutParams(MATCH, WRAP, Gravity.TOP).apply { topMargin = ctx.dp(70) })
        addView(clock, LayoutParams(MATCH, MATCH).apply { topMargin = ctx.dp(110); bottomMargin = ctx.dp(150) })

        hint.apply {
            text = "Проведите вверх, чтобы разблокировать"
            textSize = 14f; setTextColor(0xCCFFFFFF.toInt()); gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 2f, 0x66000000)
        }
        addView(hint, LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ctx.dp(22) })

        styleRound(torchBtn, "🔦"); styleRound(camBtn, "📷")
        torchBtn.setOnClickListener { toggleTorch() }
        camBtn.setOnClickListener {
            try {
                context.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) { }
        }
        addView(torchBtn, LayoutParams(ctx.dp(54), ctx.dp(54), Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = ctx.dp(40); bottomMargin = ctx.dp(60)
        })
        addView(camBtn, LayoutParams(ctx.dp(54), ctx.dp(54), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = ctx.dp(40); bottomMargin = ctx.dp(60)
        })
    }

    private fun styleRound(t: TextView, emoji: String) {
        t.text = emoji; t.textSize = 22f; t.gravity = Gravity.CENTER
        t.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x44FFFFFF) }
        t.pressAnim()
    }

    fun setInsets(top: Int, bottom: Int) = setPadding(0, top, 0, bottom)

    /** Параллакс при наклоне: часы движутся сильнее, чем дата. */
    fun setTilt(x: Float, y: Float) {
        val d = context.resources.displayMetrics.density
        clock.translationX = x * 14f * d; clock.translationY = y * 10f * d
        date.translationX = x * 8f * d; date.translationY = y * 6f * d
    }

    /** Появление: часы «вытягиваются» и упруго встают на место. */
    fun playIntro() {
        clock.alpha = 0f
        clock.animate().alpha(1f).setDuration(fx(450)).start()
        animateRubber(0.45f, 0f, 750)
    }

    private fun animateRubber(from: Float, to: Float, dur: Long) {
        ValueAnimator.ofFloat(from, to).apply {
            duration = fx(dur)
            interpolator = OvershootInterpolator(2.2f)
            addUpdateListener { clock.rubber = it.animatedValue as Float }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bounce = ObjectAnimator.ofFloat(hint, "translationY", 0f, -context.dp(7).toFloat()).apply {
            duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        bounce?.cancel()
        if (torchOn) toggleTorch()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        if (scale.isInProgress) { dragging = false; return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = e.y; dragging = false; animate().cancel() }
            MotionEvent.ACTION_MOVE -> if (e.pointerCount == 1) {
                val dy = e.y - downY
                if (!dragging && abs(dy) > touchSlop) dragging = true
                if (dragging) {
                    if (dy < 0) {          // вверх: экран уезжает и гаснет
                        translationY = dy
                        alpha = 1f - min(1f, -dy / (height * 0.6f))
                        clock.rubber = 0f
                    } else {               // вниз: часы растягиваются как резинка
                        translationY = 0f; alpha = 1f
                        clock.rubber = 0.38f * (1f - exp(-dy / context.dp(260)))
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                if (e.y - downY < -height * 0.18f) unlock() else springBack()
            }
        }
        return true
    }

    private fun unlock() {
        animate().translationY(-height.toFloat()).alpha(0f).setDuration(fx(240)).setInterpolator(Accelerated)
            .withEndAction { onUnlock() }.start()
    }

    private fun springBack() {
        animate().translationY(0f).alpha(1f).setDuration(fx(420)).setInterpolator(OvershootInterpolator(1.4f)).start()
        animateRubber(clock.rubber, 0f, 600)
    }

    private fun toggleTorch() {
        try {
            val cm = context.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            torchOn = !torchOn
            cm.setTorchMode(id, torchOn)
            (torchBtn.background as GradientDrawable).setColor(if (torchOn) 0xCCFFFFFF.toInt() else 0x44FFFFFF)
        } catch (e: Exception) { }
    }
}
