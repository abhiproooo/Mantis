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
 * Top Tools toolbar with a Draw / Layer page switch, six icons per row.
 *
 * Draw shows the vector point/shape tools and the Fill/Stroke bar; Layer
 * shows Moho's layer tools. Only the active page is visible, and the whole
 * bar folds from its top line so the canvas can take the screen.
 */
class ToolsPanel @JvmOverloads constructor(
    context: Context
) : LinearLayout(context) {

    enum class Page { DRAW, FILL, LAYER, BONE, CAMERA, WORKSPACE }

    enum class Action {
        SHAPES,
        TRANSFORM_LAYER, SET_ORIGIN, ROTATE_LAYER, SHEAR_LAYER, TRANSLATE_Z,
        FOLLOW_CURVE, TEXT, EYEDROPPER,
        ADD_BONE, ROTATE_BONE, SCALE_BONE, MOVE_BONE, SELECT_BONE, BONE_STRENGTH, SMART_BONE,
        BIND_POINTS, ADD_WEIGHT, UNBIND_POINTS, BONE_SETTINGS, REST_POSE,
        DELETE_BONE, CLEAR_BONE_KEYS, DESELECT_BONE,
        CAMERA_TRACK, CAMERA_ZOOM, CAMERA_ROTATE, CAMERA_PAN_TILT, CAMERA_RESET,
        CREATE_SHAPE, DELETE_SHAPE, COLOR_POINTS, STYLES,
        WORKSPACE_FIT, WORKSPACE_RESET, WORKSPACE_ZOOM_IN, WORKSPACE_ZOOM_OUT,
        WORKSPACE_ONION, WORKSPACE_GUIDES
    }

    sealed class Item {
        data class ToolItem(val tool: CanvasView.Tool, val icon: IconButton.Icon) : Item()
        data class ActionItem(val action: Action, val icon: IconButton.Icon) : Item()
    }

    var onToolSelected: ((CanvasView.Tool) -> Unit)? = null
    var onAction: ((Action) -> Unit)? = null
    var onCollapsedChanged: ((Boolean) -> Unit)? = null

    private val toolButtons = mutableMapOf<CanvasView.Tool, IconButton>()
    // Layer/bone/camera entries that select a canvas tool also need the
    // selected highlight, so they are tracked by the tool they stand for.
    /** Notifies the host which tool family is showing. */
    var onPageChanged: ((Page) -> Unit)? = null
    private val actionButtons = mutableMapOf<Action, IconButton>()
    private val actionTool = mapOf(
        Action.TRANSFORM_LAYER to CanvasView.Tool.LAYER_TRANSFORM,
        Action.SET_ORIGIN to CanvasView.Tool.LAYER_ORIGIN,
        Action.ROTATE_LAYER to CanvasView.Tool.LAYER_ROTATE,
        Action.SHEAR_LAYER to CanvasView.Tool.LAYER_SHEAR,
        Action.TRANSLATE_Z to CanvasView.Tool.LAYER_Z,
        Action.ADD_BONE to CanvasView.Tool.BONE_ADD,
        Action.ROTATE_BONE to CanvasView.Tool.BONE_ROTATE,
        Action.SCALE_BONE to CanvasView.Tool.BONE_SCALE,
        Action.MOVE_BONE to CanvasView.Tool.BONE_MOVE,
        Action.CAMERA_TRACK to CanvasView.Tool.CAMERA_TRACK,
        Action.CAMERA_ZOOM to CanvasView.Tool.CAMERA_ZOOM,
        Action.CAMERA_ROTATE to CanvasView.Tool.CAMERA_ROTATE,
        Action.CAMERA_PAN_TILT to CanvasView.Tool.CAMERA_PAN_TILT
    )
    private val tabRow: LinearLayout
    private val bodyColumn: LinearLayout
    private val styleSlot: LinearLayout
    private val optionsRow: LinearLayout
    private val drawTab: TextView
    private val fillTab: TextView
    private val layerTab: TextView
    private val boneTab: TextView
    private val cameraTab: TextView
    private val workspaceTab: TextView
    private val chevron: TextView
    private var page = Page.DRAW
    // Icons per row: six on a phone bar, fewer in a narrow tablet side column.
    var columns: Int = 6
    private var collapsed = false
    private var styleBar: View? = null

    private val drawItems = listOf(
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
    )

    private val fillItems = listOf(
        Item.ToolItem(CanvasView.Tool.LASSO, IconButton.Icon.LASSO),
        Item.ActionItem(Action.CREATE_SHAPE, IconButton.Icon.SHAPE_ADD),
        Item.ToolItem(CanvasView.Tool.PAINT_BUCKET, IconButton.Icon.PAINT_BUCKET),
        Item.ActionItem(Action.DELETE_SHAPE, IconButton.Icon.X_DELETE),
        Item.ToolItem(CanvasView.Tool.LINE_WIDTH, IconButton.Icon.LINE_W),
        Item.ToolItem(CanvasView.Tool.ERASE_EDGE, IconButton.Icon.ERASE_EDGE),
        Item.ToolItem(CanvasView.Tool.STROKE_EXPOSURE, IconButton.Icon.EXPOSURE),
        Item.ActionItem(Action.COLOR_POINTS, IconButton.Icon.COLOR_POINTS),
        Item.ActionItem(Action.STYLES, IconButton.Icon.STYLES)
    )

    private val workspaceItems = listOf(
        Item.ActionItem(Action.WORKSPACE_FIT, IconButton.Icon.FIT_VIEW),
        Item.ActionItem(Action.WORKSPACE_RESET, IconButton.Icon.RESET_VIEW),
        Item.ActionItem(Action.WORKSPACE_ZOOM_IN, IconButton.Icon.ZOOM_IN),
        Item.ActionItem(Action.WORKSPACE_ZOOM_OUT, IconButton.Icon.ZOOM_OUT),
        Item.ActionItem(Action.WORKSPACE_ONION, IconButton.Icon.ONION),
        Item.ActionItem(Action.WORKSPACE_GUIDES, IconButton.Icon.HANDLE)
    )

    private val boneItems = listOf(
        Item.ActionItem(Action.ADD_BONE, IconButton.Icon.BONE),
        Item.ActionItem(Action.ROTATE_BONE, IconButton.Icon.BONE_ROTATE),
        Item.ActionItem(Action.SCALE_BONE, IconButton.Icon.BONE_SCALE),
        Item.ActionItem(Action.MOVE_BONE, IconButton.Icon.MOVE),
        Item.ActionItem(Action.SELECT_BONE, IconButton.Icon.BONE_SELECT),
        Item.ActionItem(Action.BONE_STRENGTH, IconButton.Icon.MAGNET),
        Item.ActionItem(Action.SMART_BONE, IconButton.Icon.CURVE),
        Item.ToolItem(CanvasView.Tool.BIND_POINTS, IconButton.Icon.BONE_BIND),
        Item.ActionItem(Action.ADD_WEIGHT, IconButton.Icon.SHAPE_ADD),
        Item.ActionItem(Action.UNBIND_POINTS, IconButton.Icon.BONE_UNBIND),
        Item.ActionItem(Action.BONE_SETTINGS, IconButton.Icon.OPTIONS),
        Item.ActionItem(Action.REST_POSE, IconButton.Icon.BONE_REST),
        Item.ActionItem(Action.DELETE_BONE, IconButton.Icon.DELETE),
        Item.ActionItem(Action.CLEAR_BONE_KEYS, IconButton.Icon.DIAMOND),
        Item.ActionItem(Action.DESELECT_BONE, IconButton.Icon.CLOSE)
    )

    private val cameraItems = listOf(
        Item.ActionItem(Action.CAMERA_TRACK, IconButton.Icon.CAMERA_TRACK),
        Item.ActionItem(Action.CAMERA_ZOOM, IconButton.Icon.CAMERA_ZOOM),
        Item.ActionItem(Action.CAMERA_ROTATE, IconButton.Icon.CAMERA_ROTATE),
        Item.ActionItem(Action.CAMERA_PAN_TILT, IconButton.Icon.CAMERA_TILT),
        Item.ActionItem(Action.CAMERA_RESET, IconButton.Icon.RESET_VIEW)
    )

    private val layerItems = listOf(
        Item.ActionItem(Action.TRANSFORM_LAYER, IconButton.Icon.TRANSFORM),
        Item.ActionItem(Action.SET_ORIGIN, IconButton.Icon.PLUS_CIRCLE),
        Item.ActionItem(Action.ROTATE_LAYER, IconButton.Icon.REDO),
        Item.ActionItem(Action.SHEAR_LAYER, IconButton.Icon.PERSPECTIVE_POINTS),
        Item.ActionItem(Action.TRANSLATE_Z, IconButton.Icon.Z_AXIS),
        Item.ActionItem(Action.FOLLOW_CURVE, IconButton.Icon.CURVE),
        Item.ActionItem(Action.TEXT, IconButton.Icon.TEXT),
        Item.ActionItem(Action.EYEDROPPER, IconButton.Icon.EYEDROPPER)
    )

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#F21E1E1E"))
            setStroke(dp(2), Color.parseColor("#FFFF6D00"))
            cornerRadius = dp(6).toFloat()
        }
        setPadding(dp(4), dp(2), dp(4), dp(2))

        // Blank one-line header, kept free for future features. The chevron
        // on the right folds the bar.
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { toggleCollapsed() }
        }
        // Contextual tool options live in the top line.
        val optionsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(0, dp(22), 1f)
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
        }
        header.addView(chevron, LayoutParams(dp(18), dp(22)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(22)))

        tabRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
        }
        drawTab = tab("Draw") { page = Page.DRAW; updatePage() }
        fillTab = tab("Fill") { page = Page.FILL; updatePage() }
        layerTab = tab("Layer") { page = Page.LAYER; updatePage() }
        boneTab = tab("Bone") { page = Page.BONE; updatePage() }
        cameraTab = tab("Camera") { page = Page.CAMERA; updatePage() }
        workspaceTab = tab("Work") { page = Page.WORKSPACE; updatePage() }
        for (t in listOf(drawTab, fillTab, layerTab, boneTab, cameraTab, workspaceTab))
            tabRow.addView(t, LayoutParams(LayoutParams.WRAP_CONTENT, dp(24)))
        // Six families do not fit a phone width, so the tab strip scrolls.
        addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabRow)
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(24)))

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

        updatePage()
    }

    private fun tab(name: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = name
            textSize = 10f
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            setTextColor(Color.WHITE)
            setOnClickListener { onClick() }
        }

    private fun updatePage() {
        for ((view, pg) in listOf(drawTab to Page.DRAW, fillTab to Page.FILL,
                layerTab to Page.LAYER, boneTab to Page.BONE,
                cameraTab to Page.CAMERA, workspaceTab to Page.WORKSPACE)) {
            view.setBackgroundColor(
                if (page == pg) Color.parseColor("#FFFF6D00") else Color.TRANSPARENT)
        }
        bodyColumn.removeAllViews()
        // The grid is rebuilt, so old buttons must not linger in the maps.
        toolButtons.clear()
        actionButtons.clear()
        grid(when (page) {
            Page.DRAW -> drawItems
            Page.FILL -> fillItems
            Page.LAYER -> layerItems
            Page.BONE -> boneItems
            Page.CAMERA -> cameraItems
            Page.WORKSPACE -> workspaceItems
        })
        styleSlot.removeAllViews()
        if (page == Page.DRAW && styleBar != null && !collapsed) styleSlot.addView(styleBar)
        styleSlot.visibility = if (page == Page.DRAW && !collapsed) View.VISIBLE else View.GONE
        onPageChanged?.invoke(page)
    }

    private fun grid(items: List<Item>) {
        items.chunked(columns.coerceAtLeast(1)).forEach { rowItems ->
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
            repeat(columns - rowItems.size) {
                row.addView(View(context), LayoutParams(0, 1, 1f))
            }
            bodyColumn.addView(row)
        }
        bodyColumn.addView(View(context).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1))
        })
    }

    /** Fill/Stroke controls are built by the editor and dropped in here. */
    fun setStyleBar(view: View?) {
        styleBar = view
        styleSlot.removeAllViews()
        if (view != null && page == Page.DRAW && !collapsed) styleSlot.addView(view)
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
        actionButtons.forEach { (action, button) ->
            button.active = actionTool[action] == tool
            button.invalidate()
        }
    }

    fun collapse() = setCollapsed(true)

    fun expand() = setCollapsed(false)

    private fun toggleCollapsed() = setCollapsed(!collapsed)

    private fun setCollapsed(value: Boolean) {
        if (collapsed == value) return
        collapsed = value
        tabRow.visibility = if (collapsed) View.GONE else View.VISIBLE
        bodyColumn.visibility = if (collapsed) View.GONE else View.VISIBLE
        styleSlot.visibility =
            if (!collapsed && page == Page.DRAW) View.VISIBLE else View.GONE
        chevron.text = if (collapsed) "▸" else "▾"
        onCollapsedChanged?.invoke(collapsed)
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
        }.also { actionButtons[item.action] = it }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
