package com.mantis.animation.nativebridge

/**
 * C++ vector core, reached through JNI. The Studio UI and persistence stay in
 * Kotlin; geometry work runs in libmantis-vector.so.
 */
object NativeVector {
    var available: Boolean = true
        private set

    init {
        try {
            System.loadLibrary("mantis-vector")
        } catch (_: Throwable) {
            available = false
        }
    }

    private external fun nativeSimplify(points: FloatArray, tolerance: Float): FloatArray
    private external fun nativeBounds(points: FloatArray): FloatArray
    private external fun nativeInterpolate(a: FloatArray, b: FloatArray, t: Float): FloatArray

    fun simplify(points: FloatArray, tolerance: Float = 0.004f): FloatArray {
        if (!available || points.size < 6) return points
        return try {
            nativeSimplify(points, tolerance)
        } catch (_: Throwable) {
            available = false
            points
        }
    }

    fun bounds(points: FloatArray): FloatArray {
        if (!available || points.isEmpty()) return fallbackBounds(points)
        return try {
            nativeBounds(points)
        } catch (_: Throwable) {
            available = false
            fallbackBounds(points)
        }
    }

    fun interpolate(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        if (!available) return a
        return try {
            nativeInterpolate(a, b, t)
        } catch (_: Throwable) {
            available = false
            a
        }
    }

    private fun fallbackBounds(points: FloatArray): FloatArray {
        if (points.isEmpty()) return floatArrayOf(0f, 0f, 0f, 0f)
        var minX = points[0]; var minY = points[1]
        var maxX = minX; var maxY = minY
        var i = 2
        while (i + 1 < points.size) {
            minX = minOf(minX, points[i]); maxX = maxOf(maxX, points[i])
            minY = minOf(minY, points[i + 1]); maxY = maxOf(maxY, points[i + 1])
            i += 2
        }
        return floatArrayOf(minX, minY, maxX, maxY)
    }
}
