
package com.shilapi.xcertplay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.util.TypedValue

class ClimateOverlayView(context: Context) : FrameLayout(context) {

    private enum class PanelState {
        HIDDEN, COMPACT, FULL
    }

    private var state = PanelState.HIDDEN

    private val shortcut = TextView(context).apply {
        text = "❄"
        gravity = Gravity.CENTER
        textSize = 27f
        setTextColor(Color.WHITE)
        background = roundedBackground(Color.rgb(36, 55, 72), 28)
        elevation = dp(10).toFloat()
        contentDescription = "Open climate controls"
        isClickable = true
        setOnClickListener {
            state = when (state) {
                PanelState.HIDDEN -> PanelState.COMPACT
                PanelState.COMPACT -> PanelState.FULL
                PanelState.FULL -> PanelState.COMPACT
            }
            render()
        }
    }

    private val compactPanel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(14))
        background = roundedBackground(Color.rgb(27, 39, 51), 20)
        elevation = dp(12).toFloat()
        isClickable = true
        setOnClickListener {
            state = PanelState.FULL
            render()
        }

        addView(label("CLIMATE", 12f, Color.LTGRAY))
        addView(label("72°F", 30f, Color.WHITE))
        addView(label("AUTO  ·  FAN 3  ·  A/C ON", 13f, Color.LTGRAY))
    }

    private val fullPanel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(24), dp(28), dp(24))
        setBackgroundColor(Color.rgb(12, 19, 27))
        isClickable = true

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        header.addView(
            label("CLIMATE CONTROL", 20f, Color.WHITE),
            LinearLayout.LayoutParams(0, dp(48), 1f)
        )

        val close = TextView(context).apply {
            text = "✕"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            isClickable = true
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                state = PanelState.COMPACT
                render()
            }
        }
        header.addView(close)
        addView(header)

        addView(label("72°F", 64f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(12))
        })

        addView(label("TARGET TEMPERATURE", 13f, Color.LTGRAY).apply {
            gravity = Gravity.CENTER
        })

        addView(label("AUTO MODE", 22f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(30), 0, dp(20))
        })

        addView(infoRow("Fan speed", "3"))
        addView(infoRow("A/C", "ON"))
        addView(infoRow("Recirculation", "OFF"))
        addView(infoRow("Front defrost", "OFF"))
        addView(infoRow("Rear defrost", "OFF"))

        addView(label(
            "DEMO VALUES — NOT CONNECTED TO VEHICLE",
            11f,
            Color.rgb(255, 190, 90)
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(30), 0, 0)
        })
    }

    init {
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)

        // Add the full-screen panel first so the shortcut stays above it.
        addView(
            fullPanel,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT
            )
        )

        addView(
            compactPanel,
            LayoutParams(dp(280), LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                setMargins(dp(18), 0, 0, dp(150))
            }
        )

        addView(
            shortcut,
            LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                setMargins(dp(18), 0, 0, dp(78))
            }
        )

        render()
    }

    private fun render() {
        compactPanel.visibility =
            if (state == PanelState.COMPACT) View.VISIBLE else View.GONE

        fullPanel.visibility =
            if (state == PanelState.FULL) View.VISIBLE else View.GONE

        // The shortcut remains visible in every state.
        shortcut.visibility = View.VISIBLE

        // Keep the shortcut above the full-screen panel.
        shortcut.bringToFront()
    }

    private fun label(
        value: String,
        sizeSp: Float,
        color: Int
    ): TextView {
        return TextView(context).apply {
            text = value
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        }
    }

    private fun infoRow(name: String, value: String): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(13), dp(8), dp(13))

            addView(
                label(name, 17f, Color.LTGRAY),
                LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            )

            addView(label(value, 17f, Color.WHITE))
        }
    }

    private fun roundedBackground(color: Int, radiusDp: Int) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.argb(35, 255, 255, 255))
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
