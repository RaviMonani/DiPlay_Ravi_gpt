
package com.shilapi.xcertplay

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class ClimatePreviewActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(9, 15, 22))
        }

        // Simulated CarPlay status/header.
        val header = TextView(this).apply {
            text = "DIPLAY  /  CARPLAY PREVIEW"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
        }

        root.addView(
            header,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(54),
                Gravity.TOP
            )
        )

        // Simulated navigation/map area.
        val map = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.rgb(28, 43, 54))
                cornerRadius = dp(20).toFloat()
            }
        }

        val mapText = TextView(this).apply {
            text = "MAP PREVIEW\n\n"
                .plus("Sacramento  →  Folsom\n\n")
                .plus("Simulated CarPlay content")
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        map.addView(
            mapText,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        root.addView(
            map,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0
            ).apply {
                topMargin = dp(64)
                bottomMargin = dp(76)
                marginStart = dp(14)
                marginEnd = dp(14)
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        )

        // Simulated CarPlay bottom dock.
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            background = GradientDrawable().apply {
                setColor(Color.rgb(25, 32, 40))
                cornerRadius = dp(18).toFloat()
            }

            addView(dockItem("⌂  Home"))
            addView(dockItem("Maps"))
            addView(dockItem("Music"))
            addView(dockItem("Now Playing"))
        }

        root.addView(
            dock,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(58),
                Gravity.BOTTOM
            ).apply {
                setMargins(dp(12), 0, dp(12), dp(8))
            }
        )

        // The same component will later be attached to the real CarPlay host.
        val climateOverlay = ClimateOverlayView(this)

        root.addView(
            climateOverlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
    }

    private fun dockItem(value: String): TextView {
        return TextView(this).apply {
            text = value
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
