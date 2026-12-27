package com.example.a666.dev.mock

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.a666.ui.Haptics
import kotlin.math.abs
import kotlin.math.roundToInt
import com.example.a666.geo.Geo

/**
 * 悬浮微调按钮：一个能浮在别的应用上面的小方块。
 *
 * 收起态只有 App 的 logo（按你的要求不放文字），拖动它换位置；
 * 点一下展开 3×3 方向键面板，中间的圆钮显示当前步长、点一下换档（1m → 10m → 100m → 1km）。
 * 展开/收起、位置都会记住，下次还在原地。
 */
object MockOverlay {

    private var root: FrameLayout? = null
    private var wm: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null
    private var ball: ImageView? = null
    private var pad: LinearLayout? = null
    private var stepBtn: TextView? = null
    private var appCtx: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private var repeat: Runnable? = null

    val showing: Boolean get() = root != null

    fun canDraw(ctx: Context): Boolean =
        Settings.canDrawOverlays(ctx)

    /** 悬浮窗权限的跳转 Intent（给界面用） */
    fun permissionIntent(ctx: Context) =
        android.content.Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:" + ctx.packageName)
        )

    fun show(ctx: Context): Boolean {
        if (root != null) return true
        if (!canDraw(ctx)) return false
        val c = ctx.applicationContext
        appCtx = c
        val w = c.getSystemService(WindowManager::class.java) ?: return false
        wm = w

        val density = c.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()

        val container = FrameLayout(c)

        // ── 收起态：只有 logo ─────────────────────────────
        val logo = ImageView(c).apply {
            setImageDrawable(runCatching { c.packageManager.getApplicationIcon(c.packageName) }.getOrNull())
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2FFFFFF.toInt())
                setStroke(dp(1), 0x33000000)
            }
            elevation = dp(4).toFloat()
        }
        val logoLp = FrameLayout.LayoutParams(dp(52), dp(52))
        container.addView(logo, logoLp)
        ball = logo

        // ── 展开态：3×3 方向键 ─────────────────────────────
        val panel = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xE616191D.toInt())
                setStroke(dp(1), 0x33FFFFFF)
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        fun arrow(sym: String, north: Int, east: Int): TextView =
            TextView(c).apply {
                text = sym
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
                setOnTouchListener(RepeatPress { move(north, east) })
            }

        val rowTop = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        rowTop.addView(arrow("↖", 1, -1)); rowTop.addView(arrow("↑", 1, 0)); rowTop.addView(arrow("↗", 1, 1))
        val rowMid = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        rowMid.addView(arrow("←", 0, -1))
        stepBtn = TextView(c).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener {
                Haptics.key(this)
                val c2 = appCtx ?: return@setOnClickListener
                val next = when (MockStore.step(c2)) {
                    1 -> 10; 10 -> 100; 100 -> 1000; else -> 1
                }
                MockStore.setStep(c2, next)
                renderStep()
            }
        }
        rowMid.addView(stepBtn)
        rowMid.addView(arrow("→", 0, 1))
        val rowBottom = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        rowBottom.addView(arrow("↙", -1, -1)); rowBottom.addView(arrow("↓", -1, 0)); rowBottom.addView(arrow("↘", -1, 1))

        panel.addView(rowTop); panel.addView(rowMid); panel.addView(rowBottom)
        val padLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(58) }
        container.addView(panel, padLp)
        pad = panel

        // 拖动 / 点击展开
        logo.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var moved = false

            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val p = lp ?: return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startX = p.x; startY = p.y
                        moved = false
                        Haptics.key(v)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (e.rawX - downX).roundToInt()
                        val dy = (e.rawY - downY).roundToInt()
                        if (abs(dx) > dp(4) || abs(dy) > dp(4)) moved = true
                        p.x = startX + dx
                        p.y = startY + dy
                        runCatching { wm?.updateViewLayout(root, p) }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        appCtx?.let { MockStore.setOverlayPos(it, p.x, p.y) }
                        if (!moved && e.actionMasked == MotionEvent.ACTION_UP) {
                            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                            if (panel.visibility == View.VISIBLE) renderStep()
                            Haptics.key(v)
                        }
                    }
                }
                return true
            }
        })

        val pos = MockStore.overlayPos(c)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pos.first
            y = pos.second
        }
        lp = params
        runCatching { w.addView(container, params) }.onFailure { return false }
        root = container
        renderStep()
        return true
    }

    fun hide(ctx: Context) {
        stopRepeat()
        val r = root ?: return
        runCatching { wm?.removeView(r) }
        root = null
        wm = null
        lp = null
        ball = null
        pad = null
        stepBtn = null
    }

    private fun renderStep() {
        val c = appCtx ?: return
        val s = MockStore.step(c)
        stepBtn?.text = when (s) {
            1000 -> "1km"
            else -> "${s}m"
        }
        // 展开时把面板居中到 logo 下面一点；收起时只需要 logo
    }

    private fun move(north: Int, east: Int) {
        val c = appCtx ?: return
        val step = MockStore.step(c).toDouble()
        val (lat, lon) = Geo.offset(MockStore.lat(c), MockStore.lon(c), north * step, east * step)
        MockStore.setTarget(c, lat, lon)
        MockEngine.retarget(c, lat, lon)
    }

    private fun stopRepeat() {
        repeat?.let { handler.removeCallbacks(it) }
        repeat = null
    }

    /** 按下走一格，长按 250ms 后每 120ms 连续走，松手停 */
    private class RepeatPress(private val action: () -> Unit) : View.OnTouchListener {
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    Haptics.key(v)
                    action()
                    v.isPressed = true
                    val r = object : Runnable {
                        override fun run() {
                            action()
                            Haptics.key(v)
                            MockOverlay.handler.postDelayed(this, 120)
                        }
                    }
                    MockOverlay.repeat = r
                    MockOverlay.handler.postDelayed(r, 250)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    MockOverlay.stopRepeat()
                }
            }
            return true
        }
    }
}
