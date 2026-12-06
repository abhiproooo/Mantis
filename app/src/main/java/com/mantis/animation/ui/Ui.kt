package com.mantis.animation.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

object Ui {
    private val PANEL = Color.parseColor("#FF333333")
    private val ACCENT = Color.parseColor("#FFFF6D00")
    private val DARK = Color.parseColor("#FF212121")

    fun dp(ctx: Context, value: Int): Int = (value * ctx.resources.displayMetrics.density).toInt()

    fun rounded(ctx: Context, color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    fun button(ctx: Context, text: String, onClick: (View) -> Unit): Button = Button(ctx).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setBackgroundColor(PANEL)
        isAllCaps = false
        textSize = 13f
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(4, 4, 4, 4) }
        setOnClickListener(onClick)
    }

    fun wideButton(ctx: Context, text: String, onClick: (View) -> Unit): Button =
        button(ctx, text, onClick).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)
            ).apply { setMargins(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6)) }
        }

    /** Compact icon-style button used in top bars, palettes and overlays. */
    fun chip(ctx: Context, text: String, selected: Boolean = false, onClick: (View) -> Unit): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(if (selected) ACCENT else Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 52), dp(ctx, 40)).apply {
                setMargins(dp(ctx, 2), 0, dp(ctx, 2), 0)
            }
            setOnClickListener(onClick)
        }

    /** Small action button for the bottom overlay rows. */
    fun actionButton(ctx: Context, text: String, onClick: (View) -> Unit): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(PANEL)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 36)
            ).apply { setMargins(dp(ctx, 2), 0, dp(ctx, 2), 0) }
            setOnClickListener(onClick)
        }

    /** Fixed-width button for the right-hand docked tool drawer. */
    fun drawerButton(ctx: Context, text: String, onClick: (View) -> Unit): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = false
            textSize = 11f
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 72), dp(ctx, 44))
            setOnClickListener(onClick)
        }

    fun label(ctx: Context, text: String, size: Float = 16f, pink: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(if (pink) ACCENT else Color.WHITE)
            typeface = if (pink) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 4)) }
        }

    fun centeredLabel(ctx: Context, text: String, size: Float = 16f): TextView =
        label(ctx, text, size, true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun column(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun background(): Int = DARK
}
