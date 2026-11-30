package com.mantis.animation.model

import java.util.UUID

data class Pt(val x: Float, val y: Float)

/** Vector primitives. Coordinates are normalized to 0f..1f of the canvas. */
sealed class Shape {
    data class Stroke(val points: List<Pt>, val color: Int, val width: Float) : Shape()
    data class Line(val a: Pt, val b: Pt, val color: Int, val width: Float) : Shape()
    data class Box(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        val color: Int, val width: Float, val fill: Boolean
    ) : Shape()

    data class Oval(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        val color: Int, val width: Float, val fill: Boolean
    ) : Shape()

    data class Text(
        val text: String, val x: Float, val y: Float,
        val size: Float, val color: Int, val font: String
    ) : Shape()
}

data class Frame(
    val id: String = UUID.randomUUID().toString(),
    val durationMs: Long = 83L,
    val shapes: List<Shape> = emptyList()
)

data class Project(
    var name: String = "Untitled",
    var width: Int = 1080,
    var height: Int = 1080,
    var fps: Int = 12,
    var backgroundUri: String = "",
    val frames: MutableList<Frame> = mutableListOf(Frame())
)
