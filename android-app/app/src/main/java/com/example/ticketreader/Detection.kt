package com.example.ticketreader

/**
 * A single detection in the coordinate space of the input bitmap (pixels).
 */
data class Detection(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val confidence: Float
) {
    val width: Float get() = x2 - x1
    val height: Float get() = y2 - y1
}
