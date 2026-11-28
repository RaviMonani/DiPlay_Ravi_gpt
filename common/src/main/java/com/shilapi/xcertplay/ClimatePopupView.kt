
package com.shilapi.xcertplay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Temporary climate information popup.
 *
 * - Gesture: visible for 12 seconds.
 * - Vehicle climate change: visible for 3 seconds.
 * - Outside tap or close button: immediate dismissal.
 *
 * This view is attached to CarPlayHostActivity's existing root. It does not
 * create an Activity or alter the CarPlay session.
 */
class ClimatePopupView(
    context: Context,
    private val onDismissed: (String) -> Unit = {}
) : FrameLayout(context) {

    companion object {
        private const val TAG = "DiPlayClimate"
        private const val GESTURE_TIMEOUT_MS = 12_000L
        private const val CHANGE_TIMEOUT_MS = 3_000L
    }

    private val density = resources.displayMetrics.density

    private fun dp(value: Int): Int = (value * density).toInt()

    private val timeout = Runnable {
        dismiss("timeout")
    }

    private val status = TextView(context).apply {
        text = "Climate information"
        textSize = 12f
        setTextColor(Color.rgb(180, 195, 208))
        gravity = Gravity.CENTER
    }

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(22), dp(16), dp(22), dp(16))
        background = GradientDrawable().apply {
            setColor(Color.rgb(22, 32, 43))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.argb(65, 255, 255, 255))
        }
        elevation = dp(16).toFloat()
        isClickable = true
        isFocusable = true
        // Consume taps inside the card; only taps outside dismiss it.
        setOnClickListener { }
    }

    private val closeButton = TextView(context).apply {
        text = "✕"
        textSize = 20f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        contentDescription = "Close climate popup"
        setPadding(dp(12), dp(8), dp(12), dp(8))
        isClickable = true
        isFocusable = true
        setOnClickListener { dismiss("close-button") }
    }

    private val temperature = TextView(context).apply {
        text = "72°F"
        textSize = 34f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
    }

    private val details = TextView(context).apply {
        text = "AUTO  ·  FAN 3  ·  A/C ON"
        textSize = 14f
        setTextColor(Color.rgb(220, 230, 238))
        gravity = Gravity.CENTER
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        visibility = View.GONE
        isClickable = true
        isFocusable = true

        // A tap on the transparent area outside the card dismisses the popup.
        setOnClickListener { dismiss("outside-tap") }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "CLIMATE"
                    textSize = 14f
                    setTextColor(Color.rgb(180, 195, 208))
                    letterSpacing = 0.08f
                },
                LinearLayout.LayoutParams(0, dp(36), 1f)
            )
            addView(
                closeButton,
                LinearLayout.LayoutParams(dp(44), dp(40))
            )
        }

        card.addView(
            header,
            LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(
            temperature,
            LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        )
        card.addView(
            details,
            LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        )
        card.addView(
            status,
            LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
        )

        addView(
            card,
            LayoutParams(
                minOf(dp(380), resources.displayMetrics.widthPixels - dp(32)),
                LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
    }

    fun showForGesture() {
        show(
            timeoutMs = GESTURE_TIMEOUT_MS,
            reason = "three-finger-swipe-down",
            message = "Swipe opened climate"
        )
    }

    /**
     * Call this when actual vehicle climate data changes.
     * For now, the display still uses demo values.
     */
    fun showForClimateChange(message: String = "Climate settings changed") {
        show(
            timeoutMs = CHANGE_TIMEOUT_MS,
            reason = "vehicle-climate-change",
            message = message
        )
    }

    /**
     * Optional future hook for real vehicle values.
     */
    fun updateClimateValues(
        temperatureText: String,
        detailsText: String
    ) {
        temperature.text = temperatureText
        details.text = detailsText
        Log.i(TAG, "Climate values updated: $temperatureText; $detailsText")
    }

    private fun show(timeoutMs: Long, reason: String, message: String) {
        removeCallbacks(timeout)
        status.text = message
        visibility = View.VISIBLE
        alpha = 1f
        bringToFront()
        postDelayed(timeout, timeoutMs)

        Log.i(TAG, "Popup shown: reason=$reason timeoutMs=$timeoutMs")
    }

    fun dismiss(reason: String) {
        if (visibility != View.VISIBLE) return

        removeCallbacks(timeout)
        visibility = View.GONE
        Log.i(TAG, "Popup dismissed: reason=$reason")
        onDismissed(reason)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeout)
        super.onDetachedFromWindow()
    }
}
