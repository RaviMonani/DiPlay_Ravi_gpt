package com.shilapi.xcertplay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.min
import kotlin.math.sin

/**
 * Full-screen RX350 climate demo. Controls update local demo state only;
 * no vehicle HVAC/CAN commands are sent.
 */
class ClimatePopupView(context: Context, private val onDismissed: (String) -> Unit = {}) : FrameLayout(context) {

    @Preview(widthDp = 1280, heightDp = 720, showBackground = true)
    @Composable
    fun ClimatePopupPreview() {
        YourClimatePopupContent()
    }

    private data class State(
        var driver: Int = 22, var passenger: Int = 22, var fan: Int = 3,
        var vent: Int = 1, var ac: Boolean = true, var auto: Boolean = true,
        var dual: Boolean = false, var recirc: Boolean = true,
        var frontDefrost: Boolean = false, var rearDefrost: Boolean = false,
        var driverHeat: Int = 0, var driverCool: Int = 0,
        var passengerHeat: Int = 0, var passengerCool: Int = 0
    )
    companion object {
        private const val TAG = "DiPlayClimate"
        private const val CHANGE_TIMEOUT_MS = 3000L
        private val NAVY = Color.rgb(8, 14, 39)
        private val WHITE = Color.rgb(239, 245, 255)
        private val MUTED = Color.rgb(147, 164, 198)
        private val BLUE = Color.rgb(105, 174, 255)
    }
    private val s = State()
    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(8), dp(18), dp(6))
    }
    private val backdrop = View(context)
    private val driverTemp = text("", 36f, WHITE)
    private val passengerTemp = text("", 36f, WHITE)
    private val fanValue = text("3", 12f, WHITE)
    private val fanSeek = SeekBar(context)
    private val airflow = AirflowView(context)
    private val vents = mutableListOf<TextView>()
    private val pills = mutableMapOf<String, TextView>()
    private val notice = text("", 13f, WHITE).apply {
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = rounded(Color.rgb(42, 62, 105), 22)
        elevation = dp(12).toFloat()
        visibility = GONE
    }
    private var noticeOnly = false
    private val timeout = Runnable {
        if (noticeOnly) {
            visibility = GONE
            noticeOnly = false
            onDismissed("vehicle-change-timeout")
        }
    }
    private val hideNotice = Runnable { if (!noticeOnly) notice.visibility = GONE }

    init {
        visibility = GONE
        isClickable = true
        backdrop.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(NAVY, Color.rgb(17, 26, 66), Color.rgb(7, 12, 31)))
        addView(backdrop, LayoutParams(-1, -1))
        addView(body, LayoutParams(-1, -1))
        build()
        addView(notice, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(16) })
        setOnClickListener { /* consume touches outside controls */ }
        refresh()
    }

    private fun build() {
        body.addView(topBar(), LinearLayout.LayoutParams(-1, dp(30)))
        body.addView(tabs(), LinearLayout.LayoutParams(-1, dp(36)))
        body.addView(pillRow(), LinearLayout.LayoutParams(-1, dp(42)))
        val hero = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        hero.addView(tempZone(true), LinearLayout.LayoutParams(dp(112), -1))
        val center = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        center.addView(ventColumn(), LinearLayout.LayoutParams(dp(48), -1))
        center.addView(airflow, LinearLayout.LayoutParams(0, -1, 1f))
        hero.addView(center, LinearLayout.LayoutParams(0, -1, 1f))
        hero.addView(tempZone(false), LinearLayout.LayoutParams(dp(112), -1))
        body.addView(hero, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(seatControls(), LinearLayout.LayoutParams(-1, dp(48)))
        body.addView(fanControl(), LinearLayout.LayoutParams(-1, dp(44)))
        body.addView(dock(), LinearLayout.LayoutParams(-1, dp(30)))
    }

    private fun topBar(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(text("15:28    ♪  DAB", 12f, MUTED), LinearLayout.LayoutParams(0, -1, 1f))
        addView(text("● CABIN FILTER", 10f, Color.rgb(126, 218, 196)))
        addView(text("   ⚙", 16f, MUTED))
        addView(text("   ✕", 19f, WHITE).apply {
            contentDescription = "Close climate controls"
            setOnClickListener { dismiss("close-button") }
        })
    }

    private fun tabs(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(text("CLIMATE", 15f, WHITE), LinearLayout.LayoutParams(dp(112), -1))
        addView(text("SEATS", 15f, MUTED).apply {
            setOnClickListener {
                notice.text = "SEAT CONTROLS · Driver and passenger independent"
                notice.visibility = VISIBLE
                notice.removeCallbacks(hideNotice)
                notice.postDelayed(hideNotice, 1800L)
            }
        }, LinearLayout.LayoutParams(dp(112), -1))
    }

    private fun pillRow(): View {
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val items = listOf(
            "A/C ON" to { s.ac = !s.ac },
            "AUTO" to { s.auto = !s.auto },
            "DUAL / SYNC" to { s.dual = !s.dual; if (!s.dual) s.passenger = s.driver },
            "RECIRCULATE" to { s.recirc = !s.recirc },
            "FRONT DEFROST" to { s.frontDefrost = !s.frontDefrost },
            "REAR DEFROST" to { s.rearDefrost = !s.rearDefrost },
            "MAX A/C" to { s.ac = true; s.fan = 7; s.recirc = true }
        )
        items.forEach { (name, action) ->
            val b = text(name, 10f, WHITE).apply {
                setPadding(dp(12), 0, dp(12), 0)
                background = rounded(Color.rgb(55, 91, 166), 20)
                setOnClickListener { action(); refresh() }
            }
            pills[name] = b
            row.addView(b, LinearLayout.LayoutParams(-2, dp(30)).apply { marginEnd = dp(7) })
        }
        scroll.addView(row)
        return scroll
    }

    private fun tempZone(driver: Boolean): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(text(if (driver) "DRIVER" else "PASSENGER", 10f, MUTED))
        val value = if (driver) driverTemp else passengerTemp
        addView(value, LinearLayout.LayoutParams(-1, dp(52)))
        addView(text("°C", 12f, MUTED))
        val controls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(text("−", 24f, WHITE).apply { setOnClickListener { changeTemp(driver, -1) } }, LinearLayout.LayoutParams(dp(38), dp(40)))
            addView(text("+", 24f, WHITE).apply { setOnClickListener { changeTemp(driver, 1) } }, LinearLayout.LayoutParams(dp(38), dp(40)))
        }
        addView(controls)
        if (driver) addView(text("SYNC", 11f, BLUE).apply {
            setOnClickListener { s.dual = false; s.passenger = s.driver; refresh() }
        })
    }

    private fun ventColumn(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        listOf("▤", "➜", "⇩", "▤⇩", "↑").forEachIndexed { index, glyph ->
            val v = text(glyph, 20f, MUTED).apply { setOnClickListener { s.vent = index; refresh() } }
            vents.add(v)
            addView(v, LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    private fun seatControls(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(seatControl(true), LinearLayout.LayoutParams(0, -1, 1f))
        addView(seatControl(false), LinearLayout.LayoutParams(0, -1, 1f))
    }

    private fun seatControl(driver: Boolean): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(text(if (driver) "DRIVER" else "PASSENGER", 9f, MUTED))
        addView(text("  ♨ H", 12f, Color.rgb(255, 151, 116)).apply {
            setOnClickListener {
                if (driver) { s.driverHeat = (s.driverHeat + 1) % 4; s.driverCool = 0 }
                else { s.passengerHeat = (s.passengerHeat + 1) % 4; s.passengerCool = 0 }
                refresh()
            }
        })
        addView(text("  ❄ C", 12f, Color.rgb(113, 190, 255)).apply {
            setOnClickListener {
                if (driver) { s.driverCool = (s.driverCool + 1) % 4; s.driverHeat = 0 }
                else { s.passengerCool = (s.passengerCool + 1) % 4; s.passengerHeat = 0 }
                refresh()
            }
        })
    }

    private fun fanControl(): View = FrameLayout(context).apply {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(Color.rgb(53, 91, 171), 24)
            addView(text("✣", 19f, WHITE))
            fanSeek.max = 7
            fanSeek.progress = s.fan
            fanSeek.progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(216, 231, 255))
            fanSeek.thumbTintList = android.content.res.ColorStateList.valueOf(WHITE)
            fanSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    s.fan = value
                    fanValue.text = if (value == 0) "OFF" else value.toString()
                    airflow.invalidate()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) { refresh() }
            })
            addView(fanSeek, LinearLayout.LayoutParams(0, dp(36), 1f))
            addView(text("✣", 22f, WHITE))
            addView(fanValue)
        }
        addView(row, LayoutParams(dp(420), dp(36), Gravity.CENTER))
    }

    private fun dock(): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        listOf("❄ A/C", "♨ SEATS", "⇧ DEFROST", "↻ AIR", "22°", "▦").forEach {
            addView(text(it, 10f, MUTED), LinearLayout.LayoutParams(0, -1, 1f))
        }
    }

    private fun changeTemp(driver: Boolean, delta: Int) {
        if (driver) {
            s.driver = (s.driver + delta).coerceIn(16, 30)
            if (!s.dual) s.passenger = s.driver
        } else if (s.dual) s.passenger = (s.passenger + delta).coerceIn(16, 30)
        refresh()
    }

    private fun refresh() {
        driverTemp.text = s.driver.toString()
        passengerTemp.text = s.passenger.toString()
        fanValue.text = if (s.fan == 0) "OFF" else s.fan.toString()
        pills["A/C ON"]?.alpha = if (s.ac) 1f else .42f
        pills["AUTO"]?.alpha = if (s.auto) 1f else .42f
        pills["DUAL / SYNC"]?.alpha = if (s.dual) 1f else .55f
        pills["RECIRCULATE"]?.alpha = if (s.recirc) 1f else .55f
        pills["FRONT DEFROST"]?.alpha = if (s.frontDefrost) 1f else .55f
        pills["REAR DEFROST"]?.alpha = if (s.rearDefrost) 1f else .55f
        vents.forEachIndexed { i, v -> v.setTextColor(if (i == s.vent) BLUE else MUTED) }
        fanSeek.progress = s.fan
        updateColor()
        airflow.invalidate()
    }

    private fun updateColor() {
        val left = tempColor(s.driver)
        val right = tempColor(s.passenger)
        backdrop.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(mix(NAVY, left, .24f), mix(NAVY, mix(left, right, .5f), .17f), mix(NAVY, right, .24f)))
    }

    private fun tempColor(temp: Int): Int {
        val stops = intArrayOf(Color.rgb(32,190,255), Color.rgb(65,205,190), Color.rgb(111,133,205), Color.rgb(239,177,112), Color.rgb(229,76,61))
        val p = ((temp - 16).coerceIn(0,14) / 14f) * 4f
        val i = min(3, p.toInt())
        return mix(stops[i], stops[i + 1], p - i)
    }

    private fun mix(a: Int, b: Int, t0: Float): Int {
        val t = t0.coerceIn(0f,1f)
        return Color.rgb((Color.red(a)+(Color.red(b)-Color.red(a))*t).toInt(),
            (Color.green(a)+(Color.green(b)-Color.green(a))*t).toInt(),
            (Color.blue(a)+(Color.blue(b)-Color.blue(a))*t).toInt())
    }

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER; includeFontPadding = false
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), Color.argb(35, 220,235,255))
    }

    fun showForGesture() {
        removeCallbacks(timeout)
        noticeOnly = false
        notice.visibility = GONE
        backdrop.visibility = VISIBLE
        body.visibility = VISIBLE
        visibility = VISIBLE
        refresh()
        Log.i(TAG, "Full climate dashboard opened by gesture")
    }

    /** Changes update the open dashboard, or show a compact three-second notice when closed. */
    fun showForClimateChange(message: String = "Climate settings changed") {
        if (visibility == VISIBLE && !noticeOnly) {
            notice.text = message
            notice.visibility = VISIBLE
            notice.removeCallbacks(hideNotice)
            notice.postDelayed(hideNotice, 1800L)
            return
        }
        removeCallbacks(timeout)
        noticeOnly = true
        notice.text = message
        notice.visibility = VISIBLE
        backdrop.visibility = GONE
        body.visibility = GONE
        visibility = VISIBLE
        postDelayed(timeout, CHANGE_TIMEOUT_MS)
    }

    /** Compatibility hook for a future live vehicle data listener. */
    fun updateClimateValues(temperatureText: String, detailsText: String) {
        Regex("\\\\d+").find(temperatureText)?.value?.toIntOrNull()?.let {
            s.driver = it.coerceIn(16,30)
            if (!s.dual) s.passenger = s.driver
        }
        if (detailsText.contains("A/C OFF", true)) s.ac = false
        if (detailsText.contains("A/C ON", true)) s.ac = true
        if (detailsText.contains("AUTO", true)) s.auto = true
        refresh()
        Log.i(TAG, "Climate values updated: $temperatureText; $detailsText")
    }

    fun dismiss(reason: String) {
        if (visibility != VISIBLE) return
        removeCallbacks(timeout)
        notice.removeCallbacks(hideNotice)
        visibility = GONE
        notice.visibility = GONE
        noticeOnly = false
        onDismissed(reason)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeout)
        notice.removeCallbacks(hideNotice)
        super.onDetachedFromWindow()
    }

    private inner class AirflowView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val seatPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val start = SystemClock.uptimeMillis()
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val time = (SystemClock.uptimeMillis() - start) / 1000f
            drawStreams(canvas,w,h,time)
            drawSeat(canvas,w,h,w*.70f,0)
            drawSeat(canvas,w,h,w*.88f,1)
            if (visibility == VISIBLE && s.fan > 0) postInvalidateDelayed(33L)
        }
        private fun drawStreams(c: Canvas,w: Float,h: Float,time: Float) {
            if (s.fan == 0) return
            val modes = when(s.vent) { 0 -> listOf(0); 1 -> listOf(0,2); 2 -> listOf(2); 3 -> listOf(2,3); else -> listOf(3) }
            val speed = .35f + s.fan*.22f
            modes.forEach { mode ->
                val y = when(mode) { 0 -> h*.39f; 2 -> h*.76f; else -> h*.13f }
                val path = Path().apply {
                    moveTo(w*.05f,y)
                    cubicTo(w*.22f,y-h*.13f,w*.38f,y+h*.12f,w*.61f,y)
                }
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = dp(2+s.fan/2).toFloat()
                paint.alpha = (75+s.fan*24).coerceAtMost(245)
                paint.shader = LinearGradient(0f,y,w*.66f,y,
                    intArrayOf(Color.TRANSPARENT,Color.rgb(80,165,255),Color.rgb(205,232,255),Color.TRANSPARENT),
                    floatArrayOf(0f,.28f,.72f,1f),Shader.TileMode.CLAMP)
                c.drawPath(path,paint); paint.shader = null
                val phase = (time*speed)%1f
                val x = w*(.08f+phase*.48f)
                val py = y+sin((phase*6.28f).toDouble()).toFloat()*h*.025f
                paint.style = Paint.Style.FILL; paint.color = Color.rgb(215,239,255)
                paint.alpha = 210; c.drawCircle(x,py,dp(2+s.fan/3).toFloat(),paint)
            }
        }
        private fun drawSeat(c: Canvas,w: Float,h: Float,x: Float,index: Int) {
            val heat = if(index==0) s.driverHeat else s.passengerHeat
            val cool = if(index==0) s.driverCool else s.passengerCool
            seatPaint.color = when {
                heat>0 -> Color.rgb(170+heat*18,91,91)
                cool>0 -> Color.rgb(75,130+cool*20,190)
                else -> Color.rgb(91,107,151)
            }
            seatPaint.style = Paint.Style.FILL
            val sw = w*.12f; val sh = h*.43f; val base = h*.83f
            val p = Path().apply {
                moveTo(x,base)
                cubicTo(x-sw*.2f,base-sh*.12f,x-sw*.34f,base-sh*.38f,x-sw*.25f,base-sh*.66f)
                cubicTo(x-sw*.18f,base-sh*.9f,x+sw*.3f,base-sh*.9f,x+sw*.25f,base-sh*.62f)
                lineTo(x+sw*.18f,base-sh*.18f); lineTo(x+sw*.7f,base-sh*.12f)
                lineTo(x+sw*.7f,base); close()
            }
            c.drawPath(p,seatPaint)
            paint.shader = null; paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(1).toFloat()
            paint.color = Color.argb(130,205,225,255); c.drawPath(p,paint)
        }
    }
}
