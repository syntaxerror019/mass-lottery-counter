package com.example.ticketreader

import android.graphics.Rect
import com.google.mlkit.vision.text.Text

data class ParsedTicket(
    val readNumber: String,
    val countedNumber: String
)

object TicketNumberParser {

    private val digitRun = Regex("\\d+")

    private data class Candidate(
        val read: String,
        val box: Rect?
    )

    private data class NumberLine(
        val read: String,
        val box: Rect?
    )

    /**
     * TKT # labels print the number on the line below. Match each label to
     * the nearest numbered line, then prefer the label closest to the crop
     * center. Falls back to the digit run closest to the center.
     */
    fun parse(text: Text, imageWidth: Int, imageHeight: Int): ParsedTicket? {
        val lines = text.textBlocks.flatMap { it.lines }
        val centerX = imageWidth / 2f
        val centerY = imageHeight / 2f

        val numbered = lines.mapNotNull { line ->
            longestRun(line.text)
                ?.takeIf { it.length in 1..12 }
                ?.let { NumberLine(it, line.boundingBox) }
        }

        val labelled = lines.mapNotNull { line ->
            val isLabel = line.text.contains("TKT", ignoreCase = true) ||
                line.text.contains("#")
            if (!isLabel) return@mapNotNull null

            val own = longestRun(line.text)
                ?.takeIf { it.length in 1..12 }
                ?.let { NumberLine(it, line.boundingBox) }
            val numberLine = own ?: nearestNumberLine(line.boundingBox, numbered)
            numberLine?.let { Candidate(it.read, it.box) }
        }

        val chosen = labelled.minByOrNull {
            distanceFromCenter(it.box, centerX, centerY)
        } ?: return null

        val value = chosen.read.toLongOrNull() ?: return null
        val counted = (value + 1).toString().padStart(chosen.read.length, '0')
        return ParsedTicket(readNumber = chosen.read, countedNumber = counted)
    }

    private fun nearestNumberLine(labelBox: Rect?, numbered: List<NumberLine>): NumberLine? {
        if (numbered.isEmpty()) return null
        if (labelBox == null) return numbered.firstOrNull()

        val labelCenterX = labelBox.exactCenterX()
        val labelCenterY = labelBox.exactCenterY()
        val below = numbered.filter { candidate ->
            val box = candidate.box ?: return@filter false
            box.top >= labelCenterY
        }
        val pool = if (below.isNotEmpty()) below else numbered
        return pool.minByOrNull { candidate ->
            val box = candidate.box ?: return@minByOrNull Float.MAX_VALUE
            val dx = box.exactCenterX() - labelCenterX
            val dy = box.exactCenterY() - labelCenterY
            dx * dx + dy * dy
        }
    }

    private fun distanceFromCenter(box: Rect?, centerX: Float, centerY: Float): Float {
        if (box == null) return Float.MAX_VALUE
        val dx = box.exactCenterX() - centerX
        val dy = box.exactCenterY() - centerY
        return dx * dx + dy * dy
    }

    private fun longestRun(raw: String): String? =
        digitRun.findAll(raw)
            .map { it.value }
            .maxByOrNull { it.length }
}
