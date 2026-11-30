package com.mantis.animation.ui

import android.content.Context
import android.graphics.Color
import android.view.View
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

object Ui {
    private val PANEL = Color.parseColor("#FF333333")
    private val DARK = Color.parseColor("#FF212121")

    fun button(ctx: Context, text: String, onClick: (View) -> Unit): Button = Button(ctx).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setBackgroundColor(PANEL)
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(4, 4, 4, 4) }
        setOnClickListener(onClick)
    }

    fun wideButton(ctx: Context, text: String, onClick: (View) -> Unit): Button =
        button(ctx, text, onClick).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(8, 8, 8, 8) }
        }

    fun label(ctx: Context, text: String, size: Float = 16f, pink: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(if (pink) Color.parseColor("#FFE91E63") else Color.WHITE)
            typeface = if (pink) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(8, 12, 8, 4) }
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
