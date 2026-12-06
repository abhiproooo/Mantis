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
 * Top Tools toolbar grouped like the reference workspace:
 * Draw / Fill / Layer / Camera / Workspace.
 *
 * Each group is a six-wide icon grid in its own column and the columns sit
 * side by side in a horizontal scroller, so the toolbar stays short and the
 * canvas keeps the rest of the screen. Icons only - no text labels in the
 * grids. The whole bar folds away from its header.
 */
class ToolsPanel @JvmOverloads constructor(
    context: Context
) : LinearLayout(context) {

    enum class Action {
        ADD_FILL, ADD_STROKE, STYLE, TEXT,
        ADD_FRAME, DUP_FRAME, DEL_FRAME,
        RESET_VIEW, ZOOM_IN, ZOOM_OUT, FIT_VIEW,
        UNDO, OPTIONS, EXPORT, MORE
    }

    sealed class Item {
        data class ToolItem(val tool: CanvasView.Tool, val icon: IconButton.Icon) : Item()
        data class ActionItem(val action: Action, val icon: IconButton.Icon) : Item()
    }

    var onToolSelected: ((CanvasView.Tool) -> Unit)? = null
    var onAction: ((Action) -> Unit)? = null
    var onCollapsedChanged: ((Boolean) -> Unit)? = null

    private val toolButtons = mutableMapOf<CanvasView.Tool, IconButton>()
    private val bodyColumn: LinearLayout
    private val bodyScroll: HorizontalScrollView
    private val title: TextView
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

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
            setOnClickListener { toggleCollapsed() }
        }
        title = TextView(context).apply {
            text = "Tools"
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(title, LayoutParams(0, dp(22), 1f))
        chevron = TextView(context).apply {
            text = "▾"
            setTextColor(Color.parseColor("#FFFF6D00"))
            textSize = 11f
            gravity = Gravity.CENTER
        }
        header.addView(chevron, LayoutParams(dp(18), dp(22)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(24)))

        bodyScroll = HorizontalScrollView(context).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        bodyColumn = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        bodyScroll.addView(bodyColumn)
        addView(bodyScroll)

        // Draw: points, freehand, curve, shapes, deforms. Icons follow the
        // reference sketch; no text labels inside the grid.
        section("Draw", listOf(
            Item.ToolItem(CanvasView.Tool.SELECT_POINT, IconButton.Icon.POINT_SELECT),
            Item.ToolItem(CanvasView.Tool.TRANSFORM_POINTS, IconButton.Icon.TRANSFORM),
            Item.ToolItem(CanvasView.Tool.INSERT_POINT, IconButton.Icon.POINT_ADD),
            Item.ToolItem(CanvasView.Tool.CURVATURE, IconButton.Icon.CURVATURE),
            Item.ToolItem(CanvasView.Tool.FREEHAND, IconButton.Icon.FREEHAND),
            Item.ToolItem(CanvasView.Tool.BRUSH, IconButton.Icon.BRUSH),
            Item.ToolItem(CanvasView.Tool.CURVE, IconButton.Icon.CURVE),
            Item.ToolItem(CanvasView.Tool.VECTOR_LINE, IconButton.Icon.SHAPE_LINE),
            Item.ToolItem(CanvasView.Tool.VECTOR_RECT, IconButton.Icon.SHAPE_RECT),
            Item.ToolItem(CanvasView.Tool.VECTOR_ELLIPSE, IconButton.Icon.SHAPE_ELLIPSE),
            Item.ToolItem(CanvasView.Tool.VECTOR_TRIANGLE, IconButton.Icon.SHAPE_TRIANGLE),
            Item.ToolItem(CanvasView.Tool.VECTOR_DIAMOND, IconButton.Icon.SHAPE_DIAMOND),
            Item.ToolItem(CanvasView.Tool.ERASE_EDGE, IconButton.Icon.ERASE_EDGE),
            Item.ToolItem(CanvasView.Tool.MAGNET, IconButton.Icon.MAGNET),
            Item.ToolItem(CanvasView.Tool.ERASER, IconButton.Icon.ERASER),
            Item.ToolItem(CanvasView.Tool.PERSPECTIVE_POINTS, IconButton.Icon.PERSPECTIVE_POINTS),
            Item.ToolItem(CanvasView.Tool.POINT_REDUCTION, IconButton.Icon.POINT_REDUCTION),
            Item.ToolItem(CanvasView.Tool.SCATTER_BRUSH, IconButton.Icon.SCATTER_BRUSH),
            Item.ToolItem(CanvasView.Tool.BLOB_BRUSH, IconButton.Icon.BLOB),
            Item.ToolItem(CanvasView.Tool.NOISE, IconButton.Icon.NOISE)
        ))

        // Fill: create fill/stroke, paint bucket, select, style.
        section("Fill", listOf(
            Item.ActionItem(Action.ADD_FILL, IconButton.Icon.FILL_ADD),
            Item.ActionItem(Action.ADD_STROKE, IconButton.Icon.STROKE_ADD),
            Item.ActionItem(Action.STYLE, IconButton.Icon.COLOR),
            Item.ToolItem(CanvasView.Tool.PAINT_BUCKET, IconButton.Icon.PAINT_BUCKET),
            Item.ToolItem(CanvasView.Tool.FILL, IconButton.Icon.FILL),
            Item.ToolItem(CanvasView.Tool.LASSO, IconButton.Icon.LASSO)
        ))

        // Layer: text plus the current single-track timeline operations.
        section("Layer", listOf(
            Item.ActionItem(Action.TEXT, IconButton.Icon.TEXT),
            Item.ActionItem(Action.ADD_FRAME, IconButton.Icon.PLUS),
            Item.ActionItem(Action.DUP_FRAME, IconButton.Icon.COPY),
            Item.ActionItem(Action.DEL_FRAME, IconButton.Icon.DELETE)
        ))

        // Camera: viewport controls.
        section("Camera", listOf(
            Item.ActionItem(Action.RESET_VIEW, IconButton.Icon.RESET_VIEW),
            Item.ActionItem(Action.FIT_VIEW, IconButton.Icon.FIT_VIEW),
            Item.ActionItem(Action.ZOOM_IN, IconButton.Icon.ZOOM_IN),
            Item.ActionItem(Action.ZOOM_OUT, IconButton.Icon.ZOOM_OUT)
        ))

        // Workspace: undo/options/export/more.
        section("Workspace", listOf(
            Item.ActionItem(Action.UNDO, IconButton.Icon.UNDO),
            Item.ActionItem(Action.OPTIONS, IconButton.Icon.OPTIONS),
            Item.ActionItem(Action.EXPORT, IconButton.Icon.SHARE),
            Item.ActionItem(Action.MORE, IconButton.Icon.MORE)
        ))
    }

    fun setSelected(tool: CanvasView.Tool) {
        toolButtons.forEach { (t, button) ->
            button.active = t == tool
            button.invalidate()
        }
    }

    /** Fold the toolbar down to its header so the canvas gets more room. */
    fun collapse() = setCollapsed(true)

    fun expand() = setCollapsed(false)

    private fun toggleCollapsed() = setCollapsed(!collapsed)

    private fun setCollapsed(value: Boolean) {
        if (collapsed == value) return
        collapsed = value
        bodyScroll.visibility = if (collapsed) View.GONE else View.VISIBLE
        chevron.text = if (collapsed) "▸" else "▾"
        onCollapsedChanged?.invoke(collapsed)
    }

    private fun section(name: String, items: List<Item>) {
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(2), 0, dp(2), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }
        column.addView(TextView(context).apply {
            text = name
            setTextColor(Color.parseColor("#FFBDBDBD"))
            textSize = 10f
            setPadding(dp(2), 0, dp(2), dp(1))
            setBackgroundColor(Color.parseColor("#26FFFFFF"))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        items.chunked(6).forEach { rowItems ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(23))
            }
            rowItems.forEach { item ->
                val cell = when (item) {
                    is Item.ToolItem -> toolButton(item)
                    is Item.ActionItem -> actionButton(item)
                }
                row.addView(cell, LayoutParams(dp(22), dp(22)))
            }
            repeat(6 - rowItems.size) {
                row.addView(View(context), LayoutParams(dp(22), dp(1)))
            }
            column.addView(row)
        }
        bodyColumn.addView(column)

        // Single-line divider between groups.
        bodyColumn.addView(View(context).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LayoutParams(dp(1), dp(100)).apply { topMargin = dp(2) }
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
