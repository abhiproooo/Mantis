package com.mantis.animation.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Floating Tools palette grouped like the reference workspace:
 * Draw / Fill / Layer / Camera / Workspace.
 *
 * The palette lives over the canvas and can be collapsed to a narrow tab, so
 * the drawing keeps most of the screen on a phone. Tool cells only dispatch
 * commands; all geometry stays in the C++ engine.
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
    private val bodyScroll: ScrollView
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
        setPadding(dp(4), dp(4), dp(4), dp(4))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            setOnClickListener { toggleCollapsed() }
        }
        title = TextView(context).apply {
            text = "Tools"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
        }
        header.addView(title, LayoutParams(0, dp(30), 1f))
        chevron = TextView(context).apply {
            text = "▾"
            setTextColor(Color.parseColor("#FFFF6D00"))
            textSize = 14f
            gravity = Gravity.CENTER
        }
        header.addView(chevron, LayoutParams(dp(22), dp(30)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(34)))

        bodyScroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        bodyColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        bodyScroll.addView(bodyColumn)
        addView(bodyScroll)

        // Draw: point editing, freehand, curve, deforms.
        section("Draw", listOf(
            Item.ToolItem(CanvasView.Tool.SELECT_POINT, IconButton.Icon.POINT_SELECT),
            Item.ToolItem(CanvasView.Tool.TRANSFORM_POINTS, IconButton.Icon.TRANSFORM),
            Item.ToolItem(CanvasView.Tool.INSERT_POINT, IconButton.Icon.POINT_ADD),
            Item.ToolItem(CanvasView.Tool.CURVATURE, IconButton.Icon.CURVATURE),
            Item.ToolItem(CanvasView.Tool.FREEHAND, IconButton.Icon.FREEHAND),
            Item.ToolItem(CanvasView.Tool.BRUSH, IconButton.Icon.BRUSH),
            Item.ToolItem(CanvasView.Tool.CURVE, IconButton.Icon.CURVE),
            Item.ToolItem(CanvasView.Tool.BLOB_BRUSH, IconButton.Icon.BLOB),
            Item.ToolItem(CanvasView.Tool.MAGNET, IconButton.Icon.MAGNET),
            Item.ToolItem(CanvasView.Tool.POINT_REDUCTION, IconButton.Icon.POINT_REDUCTION),
            Item.ToolItem(CanvasView.Tool.SCATTER_BRUSH, IconButton.Icon.SCATTER_BRUSH),
            Item.ToolItem(CanvasView.Tool.ERASE_EDGE, IconButton.Icon.ERASE_EDGE),
            Item.ToolItem(CanvasView.Tool.BEND_POINTS, IconButton.Icon.BEND_POINTS),
            Item.ToolItem(CanvasView.Tool.PERSPECTIVE_POINTS, IconButton.Icon.PERSPECTIVE_POINTS),
            Item.ToolItem(CanvasView.Tool.SHEAR_POINTS, IconButton.Icon.SHEAR_POINTS),
            Item.ToolItem(CanvasView.Tool.NOISE, IconButton.Icon.NOISE)
        ))

        // Fill: create shape fill/stroke, paint bucket, primitives, style.
        section("Fill", listOf(
            Item.ToolItem(CanvasView.Tool.PAINT_BUCKET, IconButton.Icon.PAINT_BUCKET),
            Item.ToolItem(CanvasView.Tool.LASSO, IconButton.Icon.LASSO),
            Item.ActionItem(Action.ADD_FILL, IconButton.Icon.FILL_ADD),
            Item.ActionItem(Action.ADD_STROKE, IconButton.Icon.STROKE_ADD),
            Item.ToolItem(CanvasView.Tool.VECTOR_LINE, IconButton.Icon.SHAPE_LINE),
            Item.ToolItem(CanvasView.Tool.VECTOR_RECT, IconButton.Icon.SHAPE_RECT),
            Item.ToolItem(CanvasView.Tool.VECTOR_ELLIPSE, IconButton.Icon.SHAPE_ELLIPSE),
            Item.ToolItem(CanvasView.Tool.VECTOR_TRIANGLE, IconButton.Icon.SHAPE_TRIANGLE),
            Item.ToolItem(CanvasView.Tool.VECTOR_DIAMOND, IconButton.Icon.SHAPE_DIAMOND),
            Item.ActionItem(Action.STYLE, IconButton.Icon.COLOR),
            Item.ToolItem(CanvasView.Tool.ERASER, IconButton.Icon.ERASER)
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
            Item.ActionItem(Action.ZOOM_IN, IconButton.Icon.ZOOM_IN),
            Item.ActionItem(Action.ZOOM_OUT, IconButton.Icon.ZOOM_OUT),
            Item.ActionItem(Action.FIT_VIEW, IconButton.Icon.FIT_VIEW)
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

    private fun toggleCollapsed() {
        collapsed = !collapsed
        bodyScroll.visibility = if (collapsed) View.GONE else View.VISIBLE
        chevron.text = if (collapsed) "▸" else "▾"
        title.text = if (collapsed) "T" else "Tools"
        val lp = layoutParams
        if (lp != null) {
            lp.width = dp(if (collapsed) 42 else 146)
            layoutParams = lp
        }
        onCollapsedChanged?.invoke(collapsed)
    }

    private fun section(name: String, items: List<Item>) {
        val label = TextView(context).apply {
            text = name
            setTextColor(Color.parseColor("#FFBDBDBD"))
            textSize = 12f
            setPadding(dp(6), dp(5), dp(6), dp(3))
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
        }
        bodyColumn.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        items.chunked(4).forEach { rowItems ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(34))
            }
            rowItems.forEach { item ->
                when (item) {
                    is Item.ToolItem -> row.addView(toolButton(item))
                    is Item.ActionItem -> row.addView(actionButton(item))
                }
            }
            repeat(4 - rowItems.size) {
                row.addView(View(context).apply { layoutParams = LayoutParams(0, 1, 1f) })
            }
            bodyColumn.addView(row)
        }

        bodyColumn.addView(View(context).apply {
            setBackgroundColor(Color.parseColor("#55FFFFFF"))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(4) }
        })
    }

    private fun toolButton(item: Item.ToolItem): IconButton =
        IconButton(context).apply {
            icon = item.icon
            compact = true
            layoutParams = LayoutParams(0, dp(34), 1f)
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
            layoutParams = LayoutParams(0, dp(34), 1f)
            onClick = { onAction?.invoke(item.action) }
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
