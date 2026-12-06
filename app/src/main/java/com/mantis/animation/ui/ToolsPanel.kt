package com.mantis.animation.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView

/**
 * Top Tools toolbar: a blank header line kept free for future features, the
 * Draw tool grid (six per row, icon only) and a slot for the Fill/Stroke bar.
 *
 * Only Draw tools live here, matching the reference sketch. The whole bar can
 * fold from its header so the canvas can take the screen.
 */
class ToolsPanel @JvmOverloads constructor(
    context: Context
) : LinearLayout(context) {

    enum class Action { SHAPES }

    sealed class Item {
        data class ToolItem(val tool: CanvasView.Tool, val icon: IconButton.Icon) : Item()
        data class ActionItem(val action: Action, val icon: IconButton.Icon) : Item()
    }

    var onToolSelected: ((CanvasView.Tool) -> Unit)? = null
    var onAction: ((Action) -> Unit)? = null
    var onCollapsedChanged: ((Boolean) -> Unit)? = null

    private val toolButtons = mutableMapOf<CanvasView.Tool, IconButton>()
    private val bodyColumn: LinearLayout
    private val styleSlot: LinearLayout
    private val optionsRow: LinearLayout
    private val chevron: TextView
    private var collapsed = false

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#F21E1E1E"))
            setStroke(dp(2), Color.parseColor("#FFFF6D00"))
            cornerRadius = dp(6).toFloat()
        }
        setPadding(dp(4), dp(2), dp(4), dp(2))

        // Contextual tool-options line, like Moho's tool options bar. The
        // editor fills it for the selected tool; the chevron folds the bar.
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val optionsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(0, dp(24), 1f)
        }
        optionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        optionsScroll.addView(optionsRow)
        header.addView(optionsScroll)
        chevron = TextView(context).apply {
            text = "▾"
            setTextColor(Color.parseColor("#FFFF6D00"))
            textSize = 11f
            gravity = Gravity.CENTER
            setOnClickListener { toggleCollapsed() }
        }
        header.addView(chevron, LayoutParams(dp(18), dp(24)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(26)))

        bodyColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(bodyColumn)

        styleSlot = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        addView(styleSlot)

        // Draw: exactly the tools from the reference sketch, six per row.
        section("Draw", listOf(
            Item.ToolItem(CanvasView.Tool.SELECT_POINT, IconButton.Icon.POINT_SELECT),
            Item.ToolItem(CanvasView.Tool.TRANSFORM_POINTS, IconButton.Icon.TRANSFORM),
            Item.ToolItem(CanvasView.Tool.INSERT_POINT, IconButton.Icon.POINT_ADD),
            Item.ToolItem(CanvasView.Tool.CURVATURE, IconButton.Icon.CURVATURE),
            Item.ToolItem(CanvasView.Tool.FREEHAND, IconButton.Icon.FREEHAND),
            Item.ActionItem(Action.SHAPES, IconButton.Icon.SHAPES),
            Item.ToolItem(CanvasView.Tool.ERASE_EDGE, IconButton.Icon.ERASE_EDGE),
            Item.ToolItem(CanvasView.Tool.MAGNET, IconButton.Icon.MAGNET),
            Item.ToolItem(CanvasView.Tool.ERASER, IconButton.Icon.ERASER),
            Item.ToolItem(CanvasView.Tool.PERSPECTIVE_POINTS, IconButton.Icon.PERSPECTIVE_POINTS),
            Item.ToolItem(CanvasView.Tool.POINT_REDUCTION, IconButton.Icon.POINT_REDUCTION)
        ))
    }

    /** Fill/Stroke controls are built by the editor and dropped in here. */
    fun setStyleBar(view: View?) {
        styleSlot.removeAllViews()
        if (view != null) styleSlot.addView(view)
    }

    /** Contextual options for the selected tool, shown in the top line. */
    fun setToolOptions(view: View?) {
        optionsRow.removeAllViews()
        if (view != null) optionsRow.addView(view)
    }

    fun setSelected(tool: CanvasView.Tool) {
        toolButtons.forEach { (t, button) ->
            button.active = t == tool
            button.invalidate()
        }
    }

    fun collapse() = setCollapsed(true)

    fun expand() = setCollapsed(false)

    private fun toggleCollapsed() = setCollapsed(!collapsed)

    private fun setCollapsed(value: Boolean) {
        if (collapsed == value) return
        collapsed = value
        bodyColumn.visibility = if (collapsed) View.GONE else View.VISIBLE
        styleSlot.visibility = if (collapsed) View.GONE else View.VISIBLE
        chevron.text = if (collapsed) "▸" else "▾"
        onCollapsedChanged?.invoke(collapsed)
    }

    private fun section(name: String, items: List<Item>) {
        bodyColumn.addView(TextView(context).apply {
            text = name
            setTextColor(Color.parseColor("#FFBDBDBD"))
            textSize = 10f
            setPadding(dp(4), 0, dp(4), dp(1))
            setBackgroundColor(Color.parseColor("#26FFFFFF"))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        items.chunked(6).forEach { rowItems ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(30))
            }
            rowItems.forEach { item ->
                val cell = when (item) {
                    is Item.ToolItem -> toolButton(item)
                    is Item.ActionItem -> actionButton(item)
                }
                row.addView(cell, LayoutParams(0, dp(28), 1f))
            }
            repeat(6 - rowItems.size) {
                row.addView(View(context), LayoutParams(0, 1, 1f))
            }
            bodyColumn.addView(row)
        }

        bodyColumn.addView(View(context).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1))
        })
    }

    private fun toolButton(item: Item.ToolItem): IconButton =
        IconButton(context).apply {
            icon = item.icon
            compact = true
            onClick = {
                setSelected(item.tool)
                onToolSelected?.invoke(item.tool)
            }
            toolButtons[item.tool] = this
        }

    private fun actionButton(item: Item.ActionItem): IconButton =
        IconButton(context).apply {
            icon = item.icon
            compact = true
            onClick = { onAction?.invoke(item.action) }
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
