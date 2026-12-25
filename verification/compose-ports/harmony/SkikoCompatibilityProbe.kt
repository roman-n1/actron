package com.tencent.compose

import org.jetbrains.skia.Font
import org.jetbrains.skia.Point
import org.jetbrains.skia.shaper.RunHandler
import org.jetbrains.skia.shaper.RunInfo
import org.jetbrains.skia.shaper.Shaper
import org.jetbrains.skia.shaper.ShapingOptions
import org.jetbrains.skia.shaper.TextBlobBuilderRunHandler

private const val SAMPLE = "Actron locale"

private fun verifyNativeHandler() {
    val handler = TextBlobBuilderRunHandler<Unit>(SAMPLE)
    try {
        val empty = handler.makeBlob()
        if (empty != null) {
            empty.close()
            error("Unexpected native blob without runs")
        }
    } finally {
        handler.close()
    }
    println("ActronLocaleProbe empty native handler verified")
}

private fun verifyNativeShape(): Int {
    val font = Font()
    try {
        val shaper = Shaper.make()
        try {
            val blob = shaper.shape(SAMPLE, font, 300f) ?: error("No shaped blob")
            try {
                return blob.glyphs.size
            } finally {
                blob.close()
            }
        } finally {
            shaper.close()
        }
    } finally {
        font.close()
    }
}

private fun verifyDefaultLocaleShape(): Int {
    val font = Font()
    var glyphCount = 0
    var committed = 0
    try {
        val shaper = Shaper.make()
        try {
            shaper.shape(
                SAMPLE,
                font,
                ShapingOptions.DEFAULT,
                300f,
                object : RunHandler {
                    override fun beginLine() = Unit

                    override fun runInfo(info: RunInfo?) = Unit

                    override fun commitRunInfo() = Unit

                    override fun runOffset(info: RunInfo?): Point = Point.ZERO

                    override fun commitRun(
                        info: RunInfo?,
                        glyphs: ShortArray?,
                        positions: Array<Point?>?,
                        clusters: IntArray?,
                    ) {
                        glyphCount += glyphs?.size ?: error("No shaped glyphs")
                        committed++
                    }

                    override fun commitLine() = Unit
                },
            )
        } finally {
            shaper.close()
        }
    } finally {
        font.close()
    }
    check(committed > 0)
    return glyphCount
}

internal fun verifySkikoTextShaping(): String {
    println("ActronLocaleProbe before shaping")
    verifyNativeHandler()
    val native = verifyNativeShape()
    val callback = verifyDefaultLocaleShape()
    check(native == 13)
    check(callback == 13)
    println("ActronLocaleProbe after shaping native=$native callback=$callback")
    return "Shaped glyphs: $native / $callback"
}
