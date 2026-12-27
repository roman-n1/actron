package com.tencent.compose

import actron_skiko_native.actron_skiko_locale_probe
import kotlinx.cinterop.ExperimentalForeignApi
import org.jetbrains.skia.Font
import org.jetbrains.skia.shaper.Shaper
import org.jetbrains.skia.shaper.TextBlobBuilderRunHandler

private const val SAMPLE = "Actron locale"

private fun verifyNativeHandler() {
    val handler = TextBlobBuilderRunHandler<Unit>(SAMPLE)
    try {
        handler.makeBlob()?.let { blob ->
            blob.close()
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

@OptIn(ExperimentalForeignApi::class)
internal fun verifySkikoTextShaping(): String {
    println("ActronLocaleProbe before shaping")
    verifyNativeHandler()
    val native = verifyNativeShape()
    check(native == 13)
    val status = actron_skiko_locale_probe()
    check(status == 0) { "Native locale probe failed: $status" }
    println("ActronLocaleProbe after shaping native=$native locale verified")
    return "Shaped glyphs: $native / locale OK"
}
