package com.firefly.opendtbo.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import java.util.Locale

/** Screen facts shown on the Screen page. */
data class ScreenMetrics(
    val resolution: String,
    val refreshRate: String,
)

object ScreenMetricsCollector {

    /** Reads the current display size and refresh rate. Cheap; call once per process. */
    fun collect(context: Context): ScreenMetrics {
        val dm = context.resources.displayMetrics
        val display: Display? = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display?.mode
        // displayMetrics follows the current rotation, so 宽 × 高 stays natural.
        val width = dm.widthPixels.takeIf { it > 0 } ?: (mode?.physicalWidth ?: 0)
        val height = dm.heightPixels.takeIf { it > 0 } ?: (mode?.physicalHeight ?: 0)
        val hz = mode?.refreshRate?.takeIf { it > 0f } ?: display?.refreshRate ?: 0f
        return ScreenMetrics(
            resolution = if (width > 0 && height > 0) "$width × $height" else "未知",
            refreshRate = formatHz(hz),
        )
    }

    private fun formatHz(hz: Float): String {
        if (hz <= 0f) return "未知"
        val rounded = Math.round(hz * 100f) / 100f
        val text = if (rounded % 1f == 0f) {
            rounded.toInt().toString()
        } else {
            String.format(Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
        }
        return "$text Hz"
    }
}
