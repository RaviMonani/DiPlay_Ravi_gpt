package com.shilapi.xcertplay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// =====================================================================================
//  STATE MODEL  (bind these to your vehicle data; all temperatures are stored in °C)
// =====================================================================================

/** 2010 RX350 damper / mode-door positions. */
enum class VentMode { FACE, BI_LEVEL, FOOT, FOOT_DEFROST, DEFROST }

enum class AirQuality { GOOD, FAIR, POOR }

/** Which control the user touched – passed to [ClimatePopupView.Listener]. */
enum class ClimateField {
    POWER, DRIVER_TEMP, PASSENGER_TEMP, FAN, VENT, AUTO, AC, DUAL, RECIRC, FRONT_DEFROST, REAR_DEFROST, MAX_AC
}

data class ClimateState(
    // --- set points (°C internally; display unit chosen by useFahrenheit) ---
    val driverTempC: Float = 22f,
    val passengerTempC: Float = 22f,
    // --- blower: 0 = off, 1..7 ---
    val fanSpeed: Int = 3,
    val ventMode: VentMode = VentMode.FACE,
    // --- system states ---
    val auto: Boolean = true,
    val acOn: Boolean = true,
    /** true = independent zones (DUAL). false = linked (SYNC): passenger follows driver. */
    val dual: Boolean = false,
    val recirculate: Boolean = false,
    val frontDefrost: Boolean = false,
    val rearDefrost: Boolean = false,
    val maxAc: Boolean = false,
    val pollenFilterActive: Boolean = true,
    val acCompressorOn: Boolean = false,
    // --- environment (null = unknown, shows "--") ---
    val cabinTempC: Float? = null,
    val outsideTempC: Float? = null,
    // --- seats: READ-ONLY. -3..+3, negative = ventilated/cooled (blue), positive = heated (orange), 0 = off ---
    val driverSeatLevel: Float = 0f,
    val passengerSeatLevel: Float = 0f,
    // --- status bar ---
    val airQuality: AirQuality = AirQuality.GOOD,
    val bluetoothConnected: Boolean = false,
    val audioSource: String? = null,
    val clockText: String? = null, // null = use system clock
    val useFahrenheit: Boolean = false
)

// =====================================================================================
//  VIEW
// =====================================================================================

/**
 * Tesla-style climate popup drawn on a stylised 2010 Lexus RX350 interior (driver's point of view).
 * Self-drawn Canvas view: no XML, no Compose, no dependencies. Designed on a 1280x720 grid and
 * scaled uniformly, so it adapts to any head-unit resolution.
 *
 * Binding:
 *   view.state = view.state.copy(driverTempC = 21.5f, ...)     // vehicle -> UI (UI thread)
 *   view.listener = ...                                        // UI -> vehicle
 *   view.optimisticUpdates = false                             // vehicle is the source of truth
 *   view.darkModeOverride = vehicleNightMode                   // null = follow system uiMode
 */
class ClimatePopupView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onClimateRequest(requested: ClimateState, field: ClimateField)
        fun onSettingsClick() {}
    }

    var listener: Listener? = null

    /** true: UI applies user changes immediately (demo / standalone). false: wait for vehicle feedback via [state]. */
    var optimisticUpdates: Boolean = true

    /** null = follow Configuration.uiMode; true/false = force (use for the vehicle's day/night signal). */
    var darkModeOverride: Boolean? = null
        set(value) { field = value; invalidate() }

    var state: ClimateState = ClimateState()
        set(value) { field = value; working = value; kick() }

    private var working: ClimateState = state

    // ---------------------------------------------------------------- popup lifecycle
    enum class ShowReason { CLIMATE_CHANGE, GESTURE }

    /** Auto-dismiss delays; any touch or user change restarts the timer. 0 = never auto-dismiss. */
    var climateChangeTimeoutMs: Long = 4000L
    var gestureTimeoutMs: Long = 12000L

    /** Fired when the popup becomes visible/hidden through show*()/dismiss(). */
    var onShownChanged: ((shown: Boolean, reason: ShowReason?) -> Unit)? = null

    /** true while visible. A freshly created view counts as shown; call dismiss(false) to start hidden. */
    var isShowing: Boolean = true
        private set

    private var showReason: ShowReason? = null
    private var timerArmed = false
    private val autoDismiss = Runnable { dismiss() }

    /** Brief popup after a hardware/vehicle climate change (knob, steering-wheel button). Short timeout. */
    fun showForClimateChange() = show(ShowReason.CLIMATE_CHANGE)

    /** Popup opened by a swipe/gesture. Longer timeout. */
    fun showForGesture() = show(ShowReason.GESTURE)

    fun show(reason: ShowReason) {
        // a gesture-opened popup keeps its longer timeout even if a knob change arrives while it is open
        if (!(isShowing && timerArmed && showReason == ShowReason.GESTURE && reason == ShowReason.CLIMATE_CHANGE)) showReason = reason
        timerArmed = true
        animate().cancel()
        val wasShowing = isShowing && visibility == VISIBLE
        isShowing = true
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = 24f * resources.displayMetrics.density
            visibility = VISIBLE
        }
        animate().alpha(1f).translationY(0f).setDuration(if (wasShowing) 120L else 180L).start()
        if (!wasShowing) onShownChanged?.invoke(true, showReason)
        kick()
        restartIdleTimer()
    }

    fun dismiss(animated: Boolean = true) {
        removeCallbacks(autoDismiss)
        timerArmed = false
        val was = isShowing && visibility == VISIBLE
        val reason = showReason
        isShowing = false
        showReason = null
        animate().cancel()
        if (animated && was && isAttachedToWindow) {
            animate().alpha(0f).translationY(16f * resources.displayMetrics.density).setDuration(160L)
                .withEndAction { if (!isShowing) { visibility = GONE; translationY = 0f } }
                .start()
        } else {
            alpha = 0f; translationY = 0f; visibility = GONE
        }
        if (was) onShownChanged?.invoke(false, reason)
    }

    /** Reset the auto-dismiss countdown (called on touch and on every user change). */
    fun restartIdleTimer() {
        if (!timerArmed || !isShowing) return
        removeCallbacks(autoDismiss)
        val t = if (showReason == ShowReason.GESTURE) gestureTimeoutMs else climateChangeTimeoutMs
        if (t > 0L) postDelayed(autoDismiss, t)
    }

    // ---------------------------------------------------------------- palette / ramps
    private class Palette(
        val bg: Int, val surface: Int, val line: Int, val text: Int, val textDim: Int,
        val dashTop: Int, val dashLow: Int, val panel: Int, val floor: Int, val hi: Int,
        val wheel: Int, val wood: Int, val seatBase: Int, val seatInner: Int, val seatEdge: Int, val screen: Int
    )

    private val darkPal = Palette(
        0xFF0B0C0F.toInt(), 0x14FFFFFF.toInt(), 0x26FFFFFF.toInt(), 0xFFF2F4F7.toInt(), 0x99F2F4F7.toInt(),
        0xFF23262C.toInt(), 0xFF2D3138.toInt(), 0xFF14161A.toInt(), 0xFF17191D.toInt(), 0x38FFFFFF.toInt(),
        0xFF1A1C20.toInt(), 0xFF4E3D30.toInt(), 0xFF2A2E35.toInt(), 0xFF343942.toInt(), 0xFF444A55.toInt(), 0xFF08090B.toInt()
    )
    private val lightPal = Palette(
        0xFFF1F2F4.toInt(), 0x0F000000.toInt(), 0x1F000000.toInt(), 0xFF15181D.toInt(), 0x9915181D.toInt(),
        0xFFCDD0D5.toInt(), 0xFFE3E5E9.toInt(), 0xFFB4B8BF.toInt(), 0xFFDADDE2.toInt(), 0x99FFFFFF.toInt(),
        0xFFA9ADB5.toInt(), 0xFFB7A48F.toInt(), 0xFFE6E8EC.toInt(), 0xFFF1F2F5.toInt(), 0xFFC3C7CE.toInt(), 0xFF9EA2AA.toInt()
    )

    private fun isDark(): Boolean = darkModeOverride
        ?: ((resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig); invalidate()
    }

    private companion object {
        const val MIN_C = 16f
        const val MAX_C = 30f
        val TEMP_STOPS = floatArrayOf(16f, 18.5f, 20.5f, 22f, 24.5f, 27.5f, 30f)
        val TEMP_COLORS = intArrayOf(
            0xFF00B7FF.toInt(), // icy cyan / electric blue
            0xFF2FD6C9.toInt(), // soft teal
            0xFFBCDDF5.toInt(), // crisp white-blue
            0xFF7C83D6.toInt(), // slate-indigo (neutral)
            0xFFFFB45E.toInt(), // amber / golden-peach
            0xFFFF7A1A.toInt(), // fiery orange
            0xFFE5243B.toInt()  // deep crimson
        )
        val SEAT_STOPS = floatArrayOf(-3f, -2f, -1f, 0f, 1f, 2f, 3f)
        val SEAT_COLORS = intArrayOf(
            0xFF0A5CFF.toInt(), 0xFF2E9BFF.toInt(), 0xFF7CC8FF.toInt(), 0xFF6A7283.toInt(),
            0xFFFFC266.toInt(), 0xFFFF8A2B.toInt(), 0xFFFF4A1A.toInt()
        )
        const val WHITE = -1
        val GREEN = 0xFF3DDC84.toInt()

        // control ids (hit rects)
        const val C_POWER = 1; const val C_AUTO = 2; const val C_AC = 3
        const val C_VENT_D = 4; const val C_VENT_F = 5; const val C_VENT_FT = 6
        const val C_SYNC = 7; const val C_DUAL = 8; const val C_MAX = 9; const val C_GEAR = 10
        const val C_FDEF = 11; const val C_RDEF = 12; const val C_RECIRC = 13
        const val C_FAN_DN = 14; const val C_FAN_UP = 15
        const val C_T0_UP = 16; const val C_T0_DN = 17; const val C_T1_UP = 18; const val C_T1_DN = 19
        const val C_TD0 = 20; const val C_TD1 = 21
    }

    private fun withA(color: Int, a: Float): Int =
        (color and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255f).roundToInt() shl 24)

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(s: Int): Int = ((((a shr s) and 0xFF) * (1f - k)) + (((b shr s) and 0xFF) * k)).roundToInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun ramp(stops: FloatArray, colors: IntArray, v: Float): Int {
        if (v <= stops.first()) return colors.first()
        if (v >= stops.last()) return colors.last()
        var i = 0
        while (v > stops[i + 1]) i++
        return lerpColor(colors[i], colors[i + 1], (v - stops[i]) / (stops[i + 1] - stops[i]))
    }

    private fun tempColor(c: Float) = ramp(TEMP_STOPS, TEMP_COLORS, c)
    private fun seatColor(level: Float) = ramp(SEAT_STOPS, SEAT_COLORS, level)

    // ---------------------------------------------------------------- paints & helpers
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tfMed: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tfBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val tfLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val tmpR = RectF()
    private val tmpR2 = RectF()
    private val tmpPath = Path()

    private fun fillP(color: Int): Paint {
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = color; return p
    }

    private fun strokeP(color: Int, w: Float): Paint {
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = w
        p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = color; return p
    }

    /** weight: 0 medium, 1 bold, 2 light */
    private fun txt(
        c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
        weight: Int = 0, align: Paint.Align = Paint.Align.CENTER, spacing: Float = 0f
    ): Float {
        tp.style = Paint.Style.FILL; tp.shader = null
        tp.textSize = size; tp.color = color
        tp.typeface = when (weight) { 1 -> tfBold; 2 -> tfLight; else -> tfMed }
        tp.textAlign = align; tp.letterSpacing = spacing
        c.drawText(s, x, y, tp)
        return tp.measureText(s)
    }

    private fun measure(s: String, size: Float, weight: Int, spacing: Float): Float {
        tp.textSize = size
        tp.typeface = when (weight) { 1 -> tfBold; 2 -> tfLight; else -> tfMed }
        tp.letterSpacing = spacing
        return tp.measureText(s)
    }

    // ---------------------------------------------------------------- layout (design units, ~1280x720)
    private var u = 1f
    private var dw = 1280f
    private var dh = 720f
    private val ctl = Array(22) { RectF() }
    private val sceneRect = RectF()
    private val seatR = Array(2) { RectF() }
    private var numCy = 0f

    private fun sx(f: Float) = sceneRect.left + f * sceneRect.width()
    private fun sy(f: Float) = sceneRect.top + f * sceneRect.height()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w <= 0 || h <= 0) return
        u = min(w / 1280f, h / 720f)
        dw = w / u; dh = h / u
        layoutAll()
    }

    private fun layoutAll() {
        val pad = 48f
        // control row (top)
        val ry = 100f; val rh = 56f
        fun box(id: Int, l: Float, w: Float) = ctl[id].set(l, ry - rh / 2, l + w, ry + rh / 2)
        box(C_POWER, pad, 56f)
        box(C_AUTO, 128f, 92f)
        box(C_AC, 232f, 80f)
        box(C_VENT_D, 340f, 64f); box(C_VENT_F, 416f, 64f); box(C_VENT_FT, 492f, 64f)
        box(C_SYNC, dw / 2 - 118f, 100f); box(C_DUAL, dw / 2 + 18f, 100f)
        box(C_MAX, dw - 252f, 100f); box(C_GEAR, dw - pad - 56f, 56f)
        // function row (bottom)
        val by = dh - 48f; val bh = 64f
        fun bbox(id: Int, l: Float, w: Float) = ctl[id].set(l, by - bh / 2, l + w, by + bh / 2)
        bbox(C_FDEF, 214f, 64f); bbox(C_RDEF, 288f, 64f); bbox(C_RECIRC, 362f, 64f)
        bbox(C_FAN_DN, dw / 2 - 150f, 64f); bbox(C_FAN_UP, dw / 2 + 86f, 64f)

        sceneRect.set(170f, 134f, dw - 170f, dh - 98f)
        numCy = (sceneRect.top + sceneRect.bottom) / 2f - 6f
        val cxs = floatArrayOf(112f, dw - 112f)
        for (i in 0..1) {
            ctl[C_T0_UP + 2 * i].set(cxs[i] - 44f, numCy - 122f, cxs[i] + 44f, numCy - 62f)
            ctl[C_T0_DN + 2 * i].set(cxs[i] - 44f, numCy + 56f, cxs[i] + 44f, numCy + 116f)
            ctl[C_TD0 + i].set(cxs[i] - 80f, numCy - 62f, cxs[i] + 80f, numCy + 56f)
        }
        seatR[0].set(sx(0.04f), sy(0.80f), sx(0.36f), sy(1.08f))
        seatR[1].set(sx(0.64f), sy(0.80f), sx(0.96f), sy(1.08f))
    }

    // ---------------------------------------------------------------- animation state
    private var dispDrv = 22f
    private var dispPas = 22f
    private var dispSeatD = 0f
    private var dispSeatP = 0f
    private var dispFan = 3f
    private var inited = false
    private var time = 0f
    private var lastNs = 0L
    private var accent = TEMP_COLORS[3]
    private var ui = TEMP_COLORS[3]  // accent adjusted for contrast on the current background

    private fun kick() { postInvalidateOnAnimation() }

    private fun step(dt: Float): Boolean {
        val s = state
        val tD = s.driverTempC
        val tP = if (s.dual) s.passengerTempC else s.driverTempC
        if (!inited) {
            dispDrv = tD; dispPas = tP; dispSeatD = s.driverSeatLevel; dispSeatP = s.passengerSeatLevel
            dispFan = s.fanSpeed.toFloat(); inited = true
        }
        val k = 1f - exp(-dt * 5f)
        dispDrv += (tD - dispDrv) * k
        dispPas += (tP - dispPas) * k
        dispSeatD += (s.driverSeatLevel - dispSeatD) * k
        dispSeatP += (s.passengerSeatLevel - dispSeatP) * k
        dispFan += (s.fanSpeed - dispFan) * (1f - exp(-dt * 8f))
        time += dt

        var busy = abs(tD - dispDrv) > 0.01f || abs(tP - dispPas) > 0.01f ||
            abs(s.driverSeatLevel - dispSeatD) > 0.01f || abs(s.passengerSeatLevel - dispSeatP) > 0.01f ||
            abs(s.fanSpeed - dispFan) > 0.01f
        if (dispFan > 0.05f || abs(s.driverSeatLevel) > 0.05f || abs(s.passengerSeatLevel) > 0.05f || s.frontDefrost) busy = true
        return busy
    }

    // ---------------------------------------------------------------- temperature helpers
    private fun toF(c: Float) = c * 9f / 5f + 32f
    private fun toC(f: Float) = (f - 32f) * 5f / 9f

    private fun shiftTemp(c: Float, n: Int, fahrenheit: Boolean): Float? =
        if (fahrenheit) {
            val f = toF(c).roundToInt() + n
            if (f < 60 || f > 86) null else toC(f.toFloat())
        } else {
            val v = Math.round(c * 2f) / 2f + n * 0.5f
            if (v < MIN_C - 1e-3f || v > MAX_C + 1e-3f) null else v
        }

    private fun fmtBig(c: Float, fahrenheit: Boolean): String =
        if (fahrenheit) {
            val v = toF(c).roundToInt()
            if (v <= 60) "LO" else if (v >= 86) "HI" else v.toString()
        } else {
            val v = Math.round(c * 2f) / 2f
            if (v <= MIN_C) "LO" else if (v >= MAX_C) "HI" else String.format(Locale.US, "%.1f", v)
        }

    private fun fmtShort(c: Float?, f: Boolean): String =
        if (c == null) "--" else if (f) "${toF(c).roundToInt()}°" else String.format(Locale.US, "%.1f°", c)

    private var lastMinute = -1L
    private var clockCache = ""
    private fun clockString(): String {
        state.clockText?.let { return it }
        val m = System.currentTimeMillis() / 60000L
        if (m != lastMinute) {
            lastMinute = m
            clockCache = DateFormat.getTimeFormat(context).format(Date())
        }
        return clockCache
    }

    // vent mode <-> flags (1 defrost, 2 face, 4 foot)
    private fun ventFlags(m: VentMode) = when (m) {
        VentMode.FACE -> 2; VentMode.BI_LEVEL -> 6; VentMode.FOOT -> 4
        VentMode.FOOT_DEFROST -> 5; VentMode.DEFROST -> 1
    }

    private fun modeFromFlags(f: Int): VentMode? = when (f) {
        2 -> VentMode.FACE; 6 -> VentMode.BI_LEVEL; 4 -> VentMode.FOOT
        5 -> VentMode.FOOT_DEFROST; 1 -> VentMode.DEFROST; else -> null
    }

    // =================================================================================
    //  DRAWING
    // =================================================================================
    private var bgCd = 0; private var bgCp = 0; private var bgDark = false; private var bgW = 0f; private var bgH = 0f
    private var shL: Shader? = null; private var shR: Shader? = null
    private var flowSpeed = 0f
    private var flowAlpha = 0f
    private var flowDark = true
    private var px = 0f
    private var py = 0f

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else min((now - lastNs) / 1e9f, 0.05f)
        lastNs = now
        val busy = step(dt)
        val dark = isDark()
        val pal = if (dark) darkPal else lightPal
        accent = tempColor((dispDrv + dispPas) / 2f)
        ui = if (dark) accent else lerpColor(accent, 0xFF0B1B33.toInt(), 0.45f)

        c.save(); c.scale(u, u)
        drawBackground(c, pal, dark)
        drawScene(c, pal, dark)
        drawTopBar(c, pal)
        drawControlRow(c, pal)
        drawTempColumns(c, pal)
        drawBottomRow(c, pal)
        c.restore()

        if (busy) postInvalidateOnAnimation() else lastNs = 0L
    }

    private fun drawBackground(c: Canvas, pal: Palette, dark: Boolean) {
        c.drawRect(0f, 0f, dw, dh, fillP(pal.bg))
        val cd = tempColor(dispDrv); val cp = tempColor(dispPas)
        if (cd != bgCd || cp != bgCp || dark != bgDark || dw != bgW || dh != bgH) {
            bgCd = cd; bgCp = cp; bgDark = dark; bgW = dw; bgH = dh
            val a = if (dark) 0.22f else 0.18f
            shL = RadialGradient(dw * 0.10f, dh * 0.80f, dw * 0.55f, withA(cd, a), withA(cd, 0f), Shader.TileMode.CLAMP)
            shR = RadialGradient(dw * 0.90f, dh * 0.80f, dw * 0.55f, withA(cp, a), withA(cp, 0f), Shader.TileMode.CLAMP)
        }
        for (sh in arrayOf(shL, shR)) {
            val q = fillP(0); q.shader = sh; c.drawRect(0f, 0f, dw, dh, q)
        }
    }

    // ---- stylised 2010 Lexus RX350 interior (driver's view): dash, wheel, center stack, console, two seats
    private fun drawScene(c: Canvas, pal: Palette, dark: Boolean) {
        val r = sceneRect
        val sw = r.width(); val sh = r.height()
        fun X(f: Float) = r.left + f * sw
        fun Y(f: Float) = r.top + f * sh
        fun W(f: Float) = f * sw
        fun H(f: Float) = f * sh
        val s = state
        val flags = ventFlags(s.ventMode)
        val colD = tempColor(dispDrv); val colP = tempColor(dispPas)
        val faceOn = (flags and 2) != 0

        c.save(); c.clipRect(r)

        // windshield glass, tinted by the two zone colors (brighter while front defrost is on)
        val gA = if (s.frontDefrost) 0.18f + 0.07f * sin(time * 3f) else 0.05f
        val gq = fillP(0)
        gq.shader = LinearGradient(r.left, 0f, r.right, 0f, withA(colD, gA), withA(colP, gA), Shader.TileMode.CLAMP)
        c.drawRect(r.left, r.top, r.right, Y(0.45f), gq)

        // A-pillars + mirror
        tmpPath.reset(); tmpPath.moveTo(X(0f), Y(0f)); tmpPath.lineTo(X(0.07f), Y(0f)); tmpPath.lineTo(X(0f), Y(0.42f)); tmpPath.close()
        c.drawPath(tmpPath, fillP(withA(pal.dashTop, 0.7f)))
        tmpPath.reset(); tmpPath.moveTo(X(1f), Y(0f)); tmpPath.lineTo(X(0.93f), Y(0f)); tmpPath.lineTo(X(1f), Y(0.42f)); tmpPath.close()
        c.drawPath(tmpPath, fillP(withA(pal.dashTop, 0.7f)))
        tmpR.set(X(0.46f), Y(-0.02f), X(0.54f), Y(0.045f))
        c.drawRoundRect(tmpR, 10f, 10f, fillP(pal.dashTop))

        // dashboard body
        tmpPath.reset()
        tmpPath.moveTo(X(0f), Y(0.43f)); tmpPath.quadTo(X(0.25f), Y(0.27f), X(0.5f), Y(0.27f))
        tmpPath.quadTo(X(0.75f), Y(0.27f), X(1f), Y(0.43f))
        tmpPath.lineTo(X(1f), Y(0.76f)); tmpPath.lineTo(X(0f), Y(0.76f)); tmpPath.close()
        c.drawPath(tmpPath, fillP(pal.dashTop))
        // lower trim (the lighter two-tone panel)
        tmpPath.reset()
        tmpPath.moveTo(X(0f), Y(0.56f)); tmpPath.quadTo(X(0.5f), Y(0.46f), X(1f), Y(0.56f))
        tmpPath.lineTo(X(1f), Y(0.76f)); tmpPath.lineTo(X(0f), Y(0.76f)); tmpPath.close()
        c.drawPath(tmpPath, fillP(pal.dashLow))
        // floor
        val fq = fillP(0)
        fq.shader = LinearGradient(0f, Y(0.76f), 0f, Y(1.1f), pal.floor, lerpColor(pal.floor, pal.bg, 0.5f), Shader.TileMode.CLAMP)
        c.drawRect(r.left, Y(0.76f), r.right, Y(1.1f), fq)
        c.drawLine(X(0f), Y(0.76f), X(1f), Y(0.76f), strokeP(pal.line, 1.4f))

        // dash top edge highlight (glows with the defrost slot when front/windshield vent is on)
        tmpPath.reset()
        tmpPath.moveTo(X(0f), Y(0.43f)); tmpPath.quadTo(X(0.25f), Y(0.27f), X(0.5f), Y(0.27f))
        tmpPath.quadTo(X(0.75f), Y(0.27f), X(1f), Y(0.43f))
        c.drawPath(tmpPath, strokeP(pal.hi, 2.2f))
        if ((flags and 1) != 0) {
            c.drawPath(tmpPath, strokeP(withA(ui, 0.25f), 9f))
            c.drawPath(tmpPath, strokeP(withA(ui, 0.9f), 2.6f))
        }

        // center stack + console
        tmpR.set(X(0.395f), Y(0.275f), X(0.605f), Y(0.755f)); c.drawRoundRect(tmpR, 16f, 16f, fillP(pal.panel))
        tmpR.set(X(0.43f), Y(0.74f), X(0.57f), Y(1.1f)); c.drawRoundRect(tmpR, 18f, 18f, fillP(pal.panel))
        // screen
        tmpR.set(X(0.415f), Y(0.292f), X(0.585f), Y(0.405f))
        c.drawRoundRect(tmpR, 8f, 8f, fillP(pal.screen)); c.drawRoundRect(tmpR, 8f, 8f, strokeP(pal.hi, 1.2f))
        tmpPath.reset(); tmpPath.moveTo(X(0.5f), Y(0.292f)); tmpPath.lineTo(X(0.585f), Y(0.292f)); tmpPath.lineTo(X(0.585f), Y(0.36f)); tmpPath.close()
        c.drawPath(tmpPath, fillP(withA(WHITE, 0.05f)))
        // center vent slot
        tmpR.set(X(0.415f), Y(0.425f), X(0.585f), Y(0.457f))
        c.drawRoundRect(tmpR, 6f, 6f, fillP(pal.screen))
        c.drawRoundRect(tmpR, 6f, 6f, if (faceOn) strokeP(withA(ui, 0.9f), 1.8f) else strokeP(pal.hi, 1.2f))
        for (k in 1..16) {
            val x = lerp(X(0.42f), X(0.58f), k / 17f)
            c.drawLine(x, Y(0.431f), x, Y(0.451f), strokeP(pal.hi, 1f))
        }
        // climate panel + knobs
        tmpR.set(X(0.42f), Y(0.48f), X(0.58f), Y(0.585f))
        c.drawRoundRect(tmpR, 10f, 10f, fillP(pal.dashTop)); c.drawRoundRect(tmpR, 10f, 10f, strokeP(pal.hi, 1.2f))
        for (i in 0..1) {
            val kx = X(if (i == 0) 0.447f else 0.553f)
            c.drawCircle(kx, Y(0.532f), W(0.017f), fillP(pal.panel))
            c.drawCircle(kx, Y(0.532f), W(0.017f), strokeP(pal.hi, 1.2f))
        }
        tmpR.set(X(0.47f), Y(0.50f), X(0.53f), Y(0.565f)); c.drawRoundRect(tmpR, 5f, 5f, fillP(pal.screen))
        // shifter
        tmpR.set(X(0.485f), Y(0.615f), X(0.515f), Y(0.70f)); c.drawRoundRect(tmpR, 8f, 8f, fillP(pal.wood))
        c.drawCircle(X(0.5f), Y(0.612f), W(0.016f), fillP(pal.wood))

        // side vents
        for (i in 0..1) {
            val u0 = if (i == 0) 0.03f else 0.90f
            tmpR.set(X(u0), Y(0.445f), X(u0 + 0.07f), Y(0.505f))
            c.drawRoundRect(tmpR, 7f, 7f, fillP(pal.panel))
            if (faceOn) {
                tmpR2.set(tmpR); tmpR2.inset(-4f, -4f)
                c.drawRoundRect(tmpR2, 10f, 10f, fillP(withA(if (i == 0) colD else colP, 0.18f)))
                c.drawRoundRect(tmpR, 7f, 7f, strokeP(withA(ui, 0.9f), 1.8f))
            } else c.drawRoundRect(tmpR, 7f, 7f, strokeP(pal.hi, 1.2f))
            for (k in 1..4) {
                val y = lerp(tmpR.top, tmpR.bottom, k / 5f)
                c.drawLine(tmpR.left + 6f, y, tmpR.right - 6f, y, strokeP(pal.hi, 1f))
            }
        }

        // instrument cluster
        tmpR.set(X(0.17f), Y(0.30f), X(0.35f), Y(0.405f))
        c.drawRoundRect(tmpR, 20f, 20f, fillP(pal.panel)); c.drawRoundRect(tmpR, 20f, 20f, strokeP(pal.hi, 1.2f))
        c.drawCircle(X(0.225f), Y(0.352f), W(0.027f), strokeP(pal.hi, 1.6f))
        c.drawCircle(X(0.30f), Y(0.352f), W(0.027f), strokeP(pal.hi, 1.6f))

        // steering wheel (wood side trim, three spokes, oval emblem)
        val wx = X(0.26f); val wy = Y(0.61f); val rx = W(0.125f); val ry = H(0.20f)
        tmpR.set(wx - rx, wy - ry, wx + rx, wy + ry)
        c.drawOval(tmpR, strokeP(pal.wheel, 20f))
        c.drawArc(tmpR, 140f, 70f, false, strokeP(pal.wood, 20f))
        c.drawArc(tmpR, -30f, 70f, false, strokeP(pal.wood, 20f))
        tmpR2.set(tmpR); tmpR2.inset(-10f, -10f); c.drawOval(tmpR2, strokeP(pal.hi, 1.4f))
        c.drawLine(wx - W(0.04f), wy + H(0.015f), wx - rx + 8f, wy + H(0.03f), strokeP(pal.wheel, 14f))
        c.drawLine(wx + W(0.04f), wy + H(0.015f), wx + rx - 8f, wy + H(0.03f), strokeP(pal.wheel, 14f))
        c.drawLine(wx, wy + H(0.06f), wx, wy + ry - 8f, strokeP(pal.wheel, 14f))
        tmpR2.set(wx - W(0.05f), wy - H(0.075f), wx + W(0.05f), wy + H(0.075f)); c.drawOval(tmpR2, fillP(pal.wheel))
        tmpR2.set(wx - W(0.022f), wy - H(0.03f), wx + W(0.022f), wy + H(0.03f)); c.drawOval(tmpR2, strokeP(pal.hi, 1.6f))

        // seats (read-only: color + flow follow seat level)
        drawSeatFront(c, pal, 0, dispSeatD)
        drawSeatFront(c, pal, 1, dispSeatP)

        // airflow wisps over the dash
        drawWisps(c, flags, colD, colP, dark)
        c.restore()

        // soften the scene edges into the background
        val fw = 90f
        val bg = pal.bg
        var q = fillP(0); q.shader = LinearGradient(r.left, 0f, r.left + fw, 0f, withA(bg, 1f), withA(bg, 0f), Shader.TileMode.CLAMP)
        c.drawRect(r.left - 1f, r.top, r.left + fw, r.bottom, q)
        q = fillP(0); q.shader = LinearGradient(r.right - fw, 0f, r.right, 0f, withA(bg, 0f), withA(bg, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r.right - fw, r.top, r.right + 1f, r.bottom, q)
        q = fillP(0); q.shader = LinearGradient(0f, r.bottom - 60f, 0f, r.bottom, withA(bg, 0f), withA(bg, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r.left, r.bottom - 60f, r.right, r.bottom + 1f, q)
        q = fillP(0); q.shader = LinearGradient(0f, r.top, 0f, r.top + 40f, withA(bg, 1f), withA(bg, 0f), Shader.TileMode.CLAMP)
        c.drawRect(r.left, r.top - 1f, r.right, r.top + 40f, q)
    }

    /** Seat cushion seen from the driver's view; fill/glow = level color, inside = rising heat waves or sinking cool streaks. */
    private fun drawSeatFront(c: Canvas, pal: Palette, i: Int, level: Float) {
        val r = seatR[i]
        val lv = level.coerceIn(-3f, 3f)
        val mag = abs(lv) / 3f
        val on = abs(lv) > 0.05f
        val col = seatColor(lv)
        val rad = r.width() * 0.22f

        if (on) {
            val pulse = 0.85f + 0.15f * sin(time * 2.2f)
            for ((g, a) in arrayOf(18f to 0.05f, 11f to 0.09f, 5f to 0.15f)) {
                tmpR.set(r); tmpR.inset(-g / 2f, -g / 2f)
                c.drawRoundRect(tmpR, rad + g / 2f, rad + g / 2f, fillP(withA(col, a * (0.5f + mag) * pulse)))
            }
        }
        c.drawRoundRect(r, rad, rad, fillP(pal.seatBase))
        tmpR2.set(r.left + r.width() * 0.14f, r.top + r.height() * 0.16f, r.right - r.width() * 0.14f, r.bottom)
        c.drawRoundRect(tmpR2, rad * 0.7f, rad * 0.7f, fillP(pal.seatInner))

        if (on) {
            val a = 0.30f + 0.60f * mag
            val q = fillP(0)
            q.shader = LinearGradient(0f, r.top, 0f, sceneRect.bottom, withA(lerpColor(col, WHITE, 0.25f), a), withA(col, a), Shader.TileMode.CLAMP)
            c.drawRoundRect(r, rad, rad, q)

            c.save()
            tmpPath.reset(); tmpPath.addRoundRect(r, rad, rad, Path.Direction.CW); c.clipPath(tmpPath)
            val heat = lv > 0f
            val amp = if (heat) 4.5f else 1.2f
            val sp = (if (heat) 0.14f else 0.32f) + 0.08f * abs(lv)
            val lines = 2 + ceil(abs(lv)).toInt()
            val flowCol = lerpColor(col, WHITE, 0.5f)
            val yTop = r.top + 6f; val yBot = min(r.bottom, sceneRect.bottom) - 2f
            for (j in 0 until lines) {
                val x = tmpR2.left + tmpR2.width() * (j + 1) / (lines + 1)
                val yA = if (heat) yBot else yTop      // heat rises, cool air sinks
                val yB = if (heat) yTop else yBot
                for (sidx in 0..1) {
                    val t0 = (time * sp + sidx * 0.5f + j * 0.21f + i * 0.13f) % 1f
                    val len = 0.35f
                    val mid = t0 + len / 2f
                    if (mid >= 1f) continue
                    tmpPath.reset()
                    var first = true
                    for (q2 in 0..6) {
                        val t = t0 + len * q2 / 6f
                        if (t > 1f) break
                        airPoint(x, yA, x, yB, t, 0f, amp, j * 1.7f)
                        if (first) { tmpPath.moveTo(px, py); first = false } else tmpPath.lineTo(px, py)
                    }
                    val al = (0.35f + 0.5f * mag) * sin(PI.toFloat() * mid).coerceAtLeast(0f)
                    c.drawPath(tmpPath, strokeP(withA(flowCol, al), 2.6f))
                }
            }
            c.restore()
        }
        // seams + edge
        for (k in 1..2) {
            val x = tmpR2.left + tmpR2.width() * k / 3f
            c.drawLine(x, tmpR2.top + 14f, x, r.bottom, strokeP(pal.seatEdge, 1.6f))
        }
        c.drawRoundRect(r, rad, rad, strokeP(pal.seatEdge, 2f))
    }

    // ---- airflow
    private fun airPoint(x0: Float, y0: Float, x1: Float, y1: Float, t: Float, lane: Float, amp: Float, ph: Float) {
        val dx = x1 - x0; val dy = y1 - y0
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val nx = -dy / len; val ny = dx / len
        val env = min(1f, t * 5f) * min(1f, (1f - t) * 3f + 0.35f)
        val off = lane * (0.45f + 0.9f * t) + amp * sin((2f * PI.toFloat() * 1.6f * t) - time * 3.2f + ph) * env
        px = x0 + dx * t + nx * off
        py = y0 + dy * t + ny * off
    }

    /** One ribbon of moving air streaks. Speed/opacity come from flowSpeed/flowAlpha (fan level). */
    private fun flow(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, lane: Float, amp: Float, seed: Int, col: Int) {
        val core = if (flowDark) lerpColor(col, WHITE, 0.5f) else col
        for (j in 0 until 3) {
            val t0 = (time * flowSpeed + j / 3f + seed * 0.19f) % 1f
            val len = 0.3f
            val mid = t0 + len / 2f
            if (mid >= 1f) continue
            tmpPath.reset()
            var first = true
            for (q in 0..6) {
                val t = t0 + len * q / 6f
                if (t > 1f) break
                airPoint(x0, y0, x1, y1, t, lane, amp, seed * 1.3f)
                if (first) { tmpPath.moveTo(px, py); first = false } else tmpPath.lineTo(px, py)
            }
            val a = flowAlpha * sin(PI.toFloat() * mid).coerceAtLeast(0f)
            c.drawPath(tmpPath, strokeP(withA(col, a * 0.28f), 9f))
            c.drawPath(tmpPath, strokeP(withA(core, a), 3f))
        }
    }

    private fun drawWisps(c: Canvas, flags: Int, colD: Int, colP: Int, dark: Boolean) {
        if (dispFan <= 0.05f) return
        val fanF = (dispFan / 7f).coerceIn(0f, 1f)
        flowSpeed = 0.16f + 0.50f * fanF
        flowAlpha = ((if (dark) 0.28f else 0.35f) + 0.6f * fanF).coerceAtMost(1f)
        flowDark = dark
        val sh = sceneRect.height()
        fun X(f: Float) = sx(f)
        fun Y(f: Float) = sy(f)

        if ((flags and 1) != 0) for (i in 0 until 9) {          // defrost: up the windshield from the dash edge
            val uu = 0.14f + 0.72f * i / 8f
            val v = 0.27f + 0.16f * (2f * uu - 1f) * (2f * uu - 1f)
            flow(c, X(uu), Y(v) - 2f, X(uu + (uu - 0.5f) * 0.15f), Y(v) - 0.20f * sh, 0f, 3f, i, if (uu < 0.5f) colD else colP)
        }
        if ((flags and 2) != 0) {                                // face: from side + center vents toward the occupants
            for (i in 0..1) {
                val ux = if (i == 0) 0.065f else 0.935f
                val tx = if (i == 0) 0.17f else 0.83f
                for (k in 0..2) flow(c, X(ux), Y(0.505f), X(tx), Y(0.80f), (k - 1) * 12f, 6f, 30 + i * 3 + k, if (i == 0) colD else colP)
            }
            for (i in 0..1) {
                val ux = if (i == 0) 0.46f else 0.54f
                val tx = if (i == 0) 0.30f else 0.70f
                for (k in 0..2) flow(c, X(ux), Y(0.457f), X(tx), Y(0.80f), (k - 1) * 12f, 6f, 40 + i * 3 + k, if (i == 0) colD else colP)
            }
        }
        if ((flags and 4) != 0) for (i in 0..1) {                // foot: from under the dash to the footwells
            val ux = if (i == 0) 0.28f else 0.72f
            for (k in 0..2) flow(c, X(ux + (k - 1) * 0.03f), Y(0.76f), X(ux + (k - 1) * 0.05f), Y(0.84f), 0f, 2.5f, 60 + i * 3 + k, if (i == 0) colD else colP)
        }
    }

    // ---- top status line
    private fun drawTopBar(c: Canvas, pal: Palette) {
        val s = state
        var x = 48f
        x += txt(c, clockString(), x, 40f, 24f, pal.text, 0, Paint.Align.LEFT) + 20f
        val btCol = if (s.bluetoothConnected) ui else pal.textDim
        c.drawCircle(x + 5f, 31f, 5f, fillP(btCol)); x += 16f
        txt(c, if (s.bluetoothConnected && s.audioSource != null) s.audioSource else "BT", x, 37f, 15f,
            if (s.bluetoothConnected) pal.text else pal.textDim, 0, Paint.Align.LEFT, 0.04f)

        // air quality (center)
        val (aq, aqCol) = when (s.airQuality) {
            AirQuality.GOOD -> "Air good" to GREEN
            AirQuality.FAIR -> "Air fair" to 0xFFFFC043.toInt()
            AirQuality.POOR -> "Air poor" to 0xFFFF5A4F.toInt()
        }
        val aw = measure(aq, 15f, 0, 0.04f)
        c.drawCircle(dw / 2 - aw / 2 - 12f, 31f, 5f, fillP(aqCol))
        txt(c, aq, dw / 2 - aw / 2 + 2f, 37f, 15f, pal.textDim, 0, Paint.Align.LEFT, 0.04f)

        // cabin + outside temperature (right)
        var rx = dw - 48f
        fun rightItem(icon: Int, text: String) {
            val w = txt(c, text, rx, 40f, 22f, pal.text, 0, Paint.Align.RIGHT)
            drawFnIcon(c, icon, rx - w - 26f, 30f, 0.62f, pal.textDim)
            rx -= w + 66f
        }
        rightItem(6, fmtShort(s.outsideTempC, s.useFahrenheit))
        rightItem(5, fmtShort(s.cabinTempC, s.useFahrenheit))
    }

    // ---- Tesla-style control row
    private fun drawControlRow(c: Canvas, pal: Palette) {
        val s = state
        val flags = ventFlags(s.ventMode)
        val cy = ctl[C_POWER].centerY()
        fun col(on: Boolean) = if (on) ui else pal.textDim

        drawPowerIcon(c, ctl[C_POWER].centerX(), cy, 1f, col(s.fanSpeed > 0 || s.auto))
        txt(c, "Auto", ctl[C_AUTO].centerX(), cy + 8f, 22f, col(s.auto), if (s.auto) 1 else 0)
        txt(c, "A/C", ctl[C_AC].centerX(), cy + 8f, 22f, col(s.acOn), if (s.acOn) 1 else 0)
        if (s.acCompressorOn) c.drawCircle(ctl[C_AC].right - 4f, cy - 12f, 3.5f, fillP(GREEN))
        c.drawLine(ctl[C_AC].right + 14f, cy - 16f, ctl[C_AC].right + 14f, cy + 16f, strokeP(pal.line, 1.2f))

        for (vi in 0 until 3) {
            val r = ctl[C_VENT_D + vi]
            drawVentIcon(c, vi, r.centerX(), cy, 0.66f, col((flags and (1 shl vi)) != 0))
        }

        // Sync / Dual segmented text
        val syncR = ctl[C_SYNC]; val dualR = ctl[C_DUAL]
        txt(c, "Sync", syncR.centerX(), cy + 8f, 22f, col(!s.dual), if (!s.dual) 1 else 0)
        txt(c, "Dual", dualR.centerX(), cy + 8f, 22f, col(s.dual), if (s.dual) 1 else 0)
        val ur = if (s.dual) dualR else syncR
        tmpR.set(ur.centerX() - 24f, cy + 26f, ur.centerX() + 24f, cy + 29f)
        c.drawRoundRect(tmpR, 1.5f, 1.5f, fillP(ui))

        // Max A/C + settings
        val mr = ctl[C_MAX]
        drawFnIcon(c, 4, mr.left + 26f, cy, 0.8f, col(s.maxAc))
        txt(c, "Max", mr.left + 54f, cy + 8f, 22f, col(s.maxAc), if (s.maxAc) 1 else 0, Paint.Align.LEFT)
        drawGear(c, ctl[C_GEAR].centerX(), cy, pal.textDim)
    }

    // ---- big temperature columns (driver left, passenger right)
    private fun drawTempColumns(c: Canvas, pal: Palette) {
        val s = state
        val f = s.useFahrenheit
        for (i in 0..1) {
            val v = if (i == 0) s.driverTempC else if (s.dual) s.passengerTempC else s.driverTempC
            val cx = ctl[C_T0_UP + 2 * i].centerX()
            val label = fmtBig(v, f)
            val col = lerpColor(pal.text, tempColor(if (i == 0) dispDrv else dispPas), if (isDark()) 0.55f else 0.35f)
            drawChevron(c, cx, ctl[C_T0_UP + 2 * i].centerY(), true, pal.textDim)
            drawChevron(c, cx, ctl[C_T0_DN + 2 * i].centerY(), false, pal.textDim)
            val w = txt(c, label, cx, numCy + 26f, 76f, col, 2)
            if (label != "LO" && label != "HI") txt(c, "°", cx + w / 2f + 2f, numCy - 18f, 34f, col, 2, Paint.Align.LEFT)
        }
    }

    // ---- bottom function row
    private fun drawBottomRow(c: Canvas, pal: Palette) {
        val s = state
        val by = dh - 48f
        fun col(on: Boolean) = if (on) ui else pal.textDim

        drawSeatStatus(c, pal, 48f, by, dispSeatD)
        c.drawLine(196f, by - 16f, 196f, by + 16f, strokeP(pal.line, 1.2f))
        drawFnIcon(c, 2, ctl[C_FDEF].centerX(), by, 0.95f, col(s.frontDefrost))
        drawFnIcon(c, 3, ctl[C_RDEF].centerX(), by, 0.95f, col(s.rearDefrost))
        drawFnIcon(c, if (s.recirculate) 0 else 1, ctl[C_RECIRC].centerX(), by, 0.95f, col(s.recirculate))

        // fan
        val dn = ctl[C_FAN_DN]; val up = ctl[C_FAN_UP]
        drawChevronH(c, dn.centerX(), by, false, if (s.fanSpeed > 0) pal.text else pal.textDim)
        drawChevronH(c, up.centerX(), by, true, if (s.fanSpeed < 7) pal.text else pal.textDim)
        val spin = if (dispFan > 0.05f) (time * (70f + dispFan * 110f)) % 360f else 0f
        drawFan(c, dw / 2 - 34f, by, 17f, spin, if (s.fanSpeed > 0) ui else pal.textDim)
        txt(c, s.fanSpeed.toString(), dw / 2 + 12f, by + 11f, 32f, pal.text, 0, Paint.Align.LEFT)

        c.drawLine(dw - 196f, by - 16f, dw - 196f, by + 16f, strokeP(pal.line, 1.2f))
        drawFnIcon(c, 7, dw - 236f, by, 0.95f, if (s.pollenFilterActive) GREEN else pal.textDim)
        drawSeatStatus(c, pal, dw - 48f - 125f, by, dispSeatP)
    }

    private fun drawSeatStatus(c: Canvas, pal: Palette, x: Float, cy: Float, level: Float) {
        val n = abs(level).roundToInt().coerceIn(0, 3)
        val col = if (n > 0) seatColor(level) else pal.textDim
        drawSeatGlyph(c, x + 16f, cy, 0.95f, col, level >= -0.5f)
        for (k in 0 until 3) {
            val bx = x + 46f + k * 16f; val bh = 9f + k * 6f
            tmpR.set(bx, cy + 11f - bh, bx + 10f, cy + 11f)
            c.drawRoundRect(tmpR, 3f, 3f, fillP(if (k < n) col else pal.line))
        }
        txt(c, if (n > 0) n.toString() else "off", x + 100f, cy + 7f, if (n > 0) 20f else 14f, if (n > 0) pal.text else pal.textDim, 0, Paint.Align.LEFT)
    }

    // ---- symbols
    private fun arrowHead(c: Canvas, x: Float, y: Float, dx: Float, dy: Float, s: Float, w: Float, col: Int) {
        val nx = -dy; val ny = dx
        c.drawLine(x, y, x - dx * s + nx * s * 0.7f, y - dy * s + ny * s * 0.7f, strokeP(col, w))
        c.drawLine(x, y, x - dx * s - nx * s * 0.7f, y - dy * s - ny * s * 0.7f, strokeP(col, w))
    }

    private fun waveUp(c: Canvas, x: Float, yBottom: Float, h: Float, k: Float, w: Float, col: Int) {
        tmpPath.reset()
        tmpPath.moveTo(x, yBottom)
        tmpPath.quadTo(x + 3f * k, yBottom - h * 0.25f, x, yBottom - h * 0.5f)
        tmpPath.quadTo(x - 3f * k, yBottom - h * 0.75f, x, yBottom - h)
        c.drawPath(tmpPath, strokeP(col, w))
        arrowHead(c, x, yBottom - h, 0f, -1f, 3f * k, w, col)
    }

    private fun drawChevron(c: Canvas, cx: Float, cy: Float, up: Boolean, col: Int) {
        val d = if (up) 1f else -1f
        tmpPath.reset()
        tmpPath.moveTo(cx - 14f, cy + 6f * d); tmpPath.lineTo(cx, cy - 6f * d); tmpPath.lineTo(cx + 14f, cy + 6f * d)
        c.drawPath(tmpPath, strokeP(col, 3.4f))
    }

    private fun drawChevronH(c: Canvas, cx: Float, cy: Float, right: Boolean, col: Int) {
        val d = if (right) 1f else -1f
        tmpPath.reset()
        tmpPath.moveTo(cx - 6f * d, cy - 14f); tmpPath.lineTo(cx + 6f * d, cy); tmpPath.lineTo(cx - 6f * d, cy + 14f)
        c.drawPath(tmpPath, strokeP(col, 3.4f))
    }

    private fun drawPowerIcon(c: Canvas, cx: Float, cy: Float, k: Float, col: Int) {
        tmpR.set(cx - 11f * k, cy - 11f * k, cx + 11f * k, cy + 11f * k)
        c.drawArc(tmpR, -55f, 290f, false, strokeP(col, 3f * k))
        c.drawLine(cx, cy - 14f * k, cx, cy - 2f * k, strokeP(col, 3f * k))
    }

    private fun drawGear(c: Canvas, cx: Float, cy: Float, col: Int) {
        c.drawCircle(cx, cy, 8.5f, strokeP(col, 2.6f))
        for (i in 0 until 8) {
            val a = i * PI.toFloat() / 4f
            c.drawLine(cx + 11f * cos(a), cy + 11f * sin(a), cx + 15f * cos(a), cy + 15f * sin(a), strokeP(col, 3.2f))
        }
    }

    /** ids: 0 recirculate, 1 fresh air, 2 front defrost, 3 rear defrost, 4 snowflake, 5 car (cabin), 6 sun (outside), 7 cabin filter */
    private fun drawFnIcon(c: Canvas, id: Int, cx: Float, cy: Float, k: Float, col: Int) {
        val w = 2.8f * k
        when (id) {
            0, 1, 5 -> {
                tmpPath.reset()
                tmpPath.moveTo(cx - 20f * k, cy + 9f * k); tmpPath.lineTo(cx - 20f * k, cy + 1f * k)
                tmpPath.quadTo(cx - 20f * k, cy - 2f * k, cx - 15f * k, cy - 3f * k)
                tmpPath.lineTo(cx - 9f * k, cy - 12f * k); tmpPath.lineTo(cx + 7f * k, cy - 12f * k)
                tmpPath.lineTo(cx + 15f * k, cy - 3f * k)
                tmpPath.quadTo(cx + 20f * k, cy - 2f * k, cx + 20f * k, cy + 1f * k)
                tmpPath.lineTo(cx + 20f * k, cy + 9f * k); tmpPath.close()
                c.drawPath(tmpPath, strokeP(col, w))
                if (id == 0) {
                    tmpR.set(cx - 6f * k, cy - 9f * k, cx + 6f * k, cy + 3f * k)
                    c.drawArc(tmpR, -50f, 270f, false, strokeP(col, w))
                    val th = Math.toRadians(220.0).toFloat()
                    val ex = cx + 6f * k * cos(th); val ey = cy - 3f * k + 6f * k * sin(th)
                    arrowHead(c, ex, ey, -sin(th), cos(th), 3.2f * k, w, col)
                } else if (id == 1) {
                    c.drawLine(cx - 30f * k, cy - 3f * k, cx + 4f * k, cy - 3f * k, strokeP(col, w))
                    arrowHead(c, cx + 4f * k, cy - 3f * k, 1f, 0f, 3.5f * k, w, col)
                }
            }
            2 -> {
                tmpPath.reset()
                tmpPath.moveTo(cx - 18f * k, cy + 1f * k); tmpPath.lineTo(cx - 10f * k, cy - 15f * k)
                tmpPath.quadTo(cx, cy - 18f * k, cx + 10f * k, cy - 15f * k); tmpPath.lineTo(cx + 18f * k, cy + 1f * k); tmpPath.close()
                c.drawPath(tmpPath, strokeP(col, w))
                for (i in -1..1) waveUp(c, cx + i * 8f * k, cy + 18f * k, 14f * k, k, w, col)
            }
            3 -> {
                tmpR.set(cx - 18f * k, cy - 15f * k, cx + 18f * k, cy + 1f * k)
                c.drawRoundRect(tmpR, 5f * k, 5f * k, strokeP(col, w))
                for (i in -1..1) waveUp(c, cx + i * 8f * k, cy + 18f * k, 14f * k, k, w, col)
            }
            4 -> for (i in 0 until 6) {
                val a = Math.toRadians(i * 60.0 + 90.0).toFloat()
                val dx = cos(a); val dy = sin(a)
                c.drawLine(cx, cy, cx + dx * 11f * k, cy + dy * 11f * k, strokeP(col, w))
                val bx = cx + dx * 7f * k; val by = cy + dy * 7f * k
                for (sgn in intArrayOf(-1, 1)) {
                    val b = a + sgn * 0.9f
                    c.drawLine(bx, by, bx + cos(b) * 4.5f * k, by + sin(b) * 4.5f * k, strokeP(col, w * 0.8f))
                }
            }
            6 -> {
                c.drawCircle(cx, cy, 5f * k, strokeP(col, w))
                for (i in 0 until 8) {
                    val a = i * PI.toFloat() / 4f
                    c.drawLine(cx + cos(a) * 8.5f * k, cy + sin(a) * 8.5f * k, cx + cos(a) * 12f * k, cy + sin(a) * 12f * k, strokeP(col, w))
                }
            }
            7 -> {
                tmpR.set(cx - 12f * k, cy - 10f * k, cx + 12f * k, cy + 10f * k)
                c.drawRoundRect(tmpR, 4f * k, 4f * k, strokeP(col, w))
                tmpPath.reset()
                tmpPath.moveTo(cx - 7f * k, cy - 5f * k); tmpPath.lineTo(cx - 3.5f * k, cy + 5f * k); tmpPath.lineTo(cx, cy - 5f * k)
                tmpPath.lineTo(cx + 3.5f * k, cy + 5f * k); tmpPath.lineTo(cx + 7f * k, cy - 5f * k)
                c.drawPath(tmpPath, strokeP(col, w * 0.8f))
            }
        }
    }

    /** Vent-mode symbols: windshield (defrost), occupant with arrows to the face, occupant with arrows to the feet. */
    private fun drawVentIcon(c: Canvas, vi: Int, cx: Float, cy: Float, k: Float, col: Int) {
        val w = 2.8f * k
        if (vi == 0) { drawFnIcon(c, 2, cx, cy - 2f * k, k * 0.95f, col); return }
        val ox = cx - 6f * k
        c.drawCircle(ox - 1f * k, cy - 13f * k, 4f * k, strokeP(col, w))
        tmpPath.reset()
        tmpPath.moveTo(ox - 1f * k, cy - 7f * k); tmpPath.lineTo(ox - 5f * k, cy + 4f * k)
        tmpPath.lineTo(ox + 7f * k, cy + 4f * k); tmpPath.lineTo(ox + 9f * k, cy + 15f * k)
        c.drawPath(tmpPath, strokeP(col, w))
        val ys = if (vi == 1) floatArrayOf(-16f, -11f, -6f) else floatArrayOf(8f, 13f, 18f)
        for (yy in ys) {
            c.drawLine(ox + 22f * k, cy + yy * k, ox + 10f * k, cy + yy * k, strokeP(col, w * 0.8f))
            arrowHead(c, ox + 10f * k, cy + yy * k, -1f, 0f, 3f * k, w * 0.8f, col)
        }
    }

    /** Seat symbol: wavy arrows = heated, straight arrows = ventilated/cooled. */
    private fun drawSeatGlyph(c: Canvas, cx: Float, cy: Float, k: Float, col: Int, heat: Boolean) {
        tmpPath.reset()
        tmpPath.moveTo(cx - 9f * k, cy - 10f * k); tmpPath.lineTo(cx - 5f * k, cy + 5f * k)
        tmpPath.lineTo(cx + 8f * k, cy + 5f * k); tmpPath.lineTo(cx + 8f * k, cy + 10f * k)
        c.drawPath(tmpPath, strokeP(col, 2.4f))
        for (j in 0..2) {
            val x = cx + (j * 4.5f - 1f) * k
            if (heat) waveUp(c, x, cy + 1f * k, 10f * k, k * 0.6f, 1.9f, col)
            else {
                c.drawLine(x, cy + 1f * k, x, cy - 9f * k, strokeP(col, 1.9f))
                arrowHead(c, x, cy - 9f * k, 0f, -1f, 2.6f * k, 1.9f, col)
            }
        }
    }

    private val fanBlade = Path().apply {
        moveTo(0f, 0f); quadTo(-0.55f, -0.45f, 0.1f, -1f); quadTo(0.62f, -0.5f, 0f, 0f); close()
    }

    private fun drawFan(c: Canvas, cx: Float, cy: Float, r: Float, rot: Float, color: Int) {
        c.save(); c.translate(cx, cy); c.scale(r, r); c.rotate(rot)
        for (i in 0 until 4) {
            c.save(); c.rotate(i * 90f)
            c.drawPath(fanBlade, fillP(color))
            c.restore()
        }
        c.drawCircle(0f, 0f, 0.2f, fillP(color))
        c.restore()
    }

    // =================================================================================
    //  REQUESTS / ACTIONS
    // =================================================================================
    private fun request(n: ClimateState, f: ClimateField) {
        working = n
        if (optimisticUpdates) state = n
        listener?.onClimateRequest(n, f)
        restartIdleTimer()
        kick()
    }

    /** returns true when the value actually changed */
    private fun stepTemp(side: Int, n: Int): Boolean {
        val w = working
        val cur = if (side == 0) w.driverTempC else if (w.dual) w.passengerTempC else w.driverTempC
        val dir = if (n > 0) 1 else -1
        var v = cur; var moved = false
        for (i in 0 until abs(n)) { v = shiftTemp(v, dir, w.useFahrenheit) ?: break; moved = true }
        if (!moved) return false
        val nw = when {
            !w.dual -> w.copy(driverTempC = v, passengerTempC = v)
            side == 0 -> w.copy(driverTempC = v)
            else -> w.copy(passengerTempC = v)
        }
        request(nw, if (side == 0) ClimateField.DRIVER_TEMP else ClimateField.PASSENGER_TEMP)
        return true
    }

    private fun setFan(n: Int) {
        if (n != working.fanSpeed) request(working.copy(fanSpeed = n, auto = false), ClimateField.FAN)
    }

    private fun toggleDual() {
        val w = working
        val d = !w.dual
        request(w.copy(dual = d, passengerTempC = if (!d) w.driverTempC else w.passengerTempC), ClimateField.DUAL)
    }

    private fun ventTap(vi: Int) {
        val bit = 1 shl vi
        val nf = ventFlags(working.ventMode) xor bit
        val mode = modeFromFlags(nf) ?: modeFromFlags(bit) ?: return
        if (mode != working.ventMode) request(working.copy(ventMode = mode), ClimateField.VENT)
    }

    private fun perform(id: Int) {
        val w = working
        when (id) {
            C_POWER -> {
                val on = w.fanSpeed > 0 || w.auto
                request(if (on) w.copy(auto = false, fanSpeed = 0) else w.copy(auto = true, fanSpeed = 3), ClimateField.POWER)
            }
            C_AUTO -> request(w.copy(auto = !w.auto), ClimateField.AUTO)
            C_AC -> request(w.copy(acOn = !w.acOn, maxAc = if (w.acOn) false else w.maxAc), ClimateField.AC)
            C_VENT_D -> ventTap(0)
            C_VENT_F -> ventTap(1)
            C_VENT_FT -> ventTap(2)
            C_SYNC -> if (w.dual) toggleDual()
            C_DUAL -> if (!w.dual) toggleDual()
            C_MAX -> request(
                if (!w.maxAc) w.copy(maxAc = true, acOn = true, recirculate = true, fanSpeed = 7, auto = false,
                    ventMode = VentMode.FACE, driverTempC = MIN_C, passengerTempC = MIN_C)
                else w.copy(maxAc = false), ClimateField.MAX_AC
            )
            C_GEAR -> listener?.onSettingsClick()
            C_FDEF -> request(
                if (!w.frontDefrost) w.copy(frontDefrost = true, ventMode = VentMode.DEFROST, acOn = true,
                    recirculate = false, fanSpeed = maxOf(w.fanSpeed, 4))
                else w.copy(frontDefrost = false), ClimateField.FRONT_DEFROST
            )
            C_RDEF -> request(w.copy(rearDefrost = !w.rearDefrost), ClimateField.REAR_DEFROST)
            C_RECIRC -> request(w.copy(recirculate = !w.recirculate), ClimateField.RECIRC)
            C_FAN_DN -> setFan((w.fanSpeed - 1).coerceAtLeast(0))
            C_FAN_UP -> setFan((w.fanSpeed + 1).coerceAtMost(7))
            C_T0_UP -> stepTemp(0, 1)
            C_T0_DN -> stepTemp(0, -1)
            C_T1_UP -> stepTemp(1, 1)
            C_T1_DN -> stepTemp(1, -1)
        }
    }

    // =================================================================================
    //  TOUCH  (chevrons auto-repeat while held; swipe up/down on a temperature to scrub)
    // =================================================================================
    private var downId = 0
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var moved = false
    private var activeRepeat = 0
    private val dragAcc = FloatArray(2)

    private val repeater = object : Runnable {
        override fun run() {
            if (activeRepeat != 0) { perform(activeRepeat); postDelayed(this, 110) }
        }
    }

    private fun isRepeatable(id: Int) = id in C_FAN_DN..C_T1_DN

    private fun hit(x: Float, y: Float): Int {
        for (id in 1..21) if (ctl[id].contains(x, y)) return id
        return 0
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / u; val y = e.y / u
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_UP) restartIdleTimer()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downId = hit(x, y); downX = x; downY = y; lastY = y; moved = false
                if (isRepeatable(downId)) {
                    perform(downId); activeRepeat = downId
                    removeCallbacks(repeater); postDelayed(repeater, 380)
                }
                if (downId == C_TD0 || downId == C_TD1) dragAcc[downId - C_TD0] = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(x - downX) > 14f || abs(y - downY) > 14f) moved = true
                if (downId == C_TD0 || downId == C_TD1) {
                    val i = downId - C_TD0
                    dragAcc[i] += lastY - y
                    while (dragAcc[i] > 34f) { stepTemp(i, 1); dragAcc[i] -= 34f }
                    while (dragAcc[i] < -34f) { stepTemp(i, -1); dragAcc[i] += 34f }
                }
                lastY = y
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(repeater); activeRepeat = 0
                if (!moved && downId != 0 && !isRepeatable(downId) && downId != C_TD0 && downId != C_TD1) perform(downId)
                downId = 0
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(repeater); activeRepeat = 0; downId = 0
            }
        }
        kick()
        return true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(repeater); removeCallbacks(autoDismiss); animate().cancel(); lastNs = 0L
    }
}
