package com.firefly.opendtbo.device

import kotlin.math.abs

/** 单项校验结果：名称由 check type 表达，这里只放通过与否、期望与实际读数。 */
data class VerifyEval(
    val passed: Boolean,
    val expected: String,
    val actual: String,
)

/**
 * profile verify.checks 的纯解析/判定函数，与 root 脚本里的校验逻辑同构，
 * 便于离线单测喂样例文本断言通过/失败（不依赖真机与 su）。
 */
object LiveOcVerifyEvaluator {
    private val NUMBER = Regex("""[0-9]+(?:\.[0-9]+)?""")
    private val ACTIVE_MODE_VSYNC = Regex("""activeMode[^\n]*?vsyncRate\s*=\s*([0-9]+(?:\.[0-9]+)?)""")
    private val VSYNC_RATE = Regex("""vsyncRate\s*=\s*([0-9]+(?:\.[0-9]+)?)""")
    private val RENDER_RANGE = Regex("""render:\s*\(\s*[0-9.]+\s+([0-9.]+)""")
    private val FPS_CUR = Regex("""FPS\s+min:\s*[0-9.]+\s+max:\s*[0-9.]+\s+cur:\s*([0-9.]+)""")

    /**
     * toleranceFps 语义（与 profile JSON 一致，为整数数组）：
     * - 2 个及以上元素：取首尾（最小/最大）构成闭区间 [low, high]，读数落在区间内即通过；
     * - 1 个元素：视为相对 expectFps 的对称容差（兼容旧 profile 的标量容差语义）；
     * - 空数组：要求精确等于 expectFps。
     * 任何情况下读数与 expectFps 相等都通过。
     */
    fun fpsWithin(actual: Double, expected: Double, toleranceFps: List<Int>): Boolean {
        if (abs(actual - expected) <= 1e-6) return true
        if (toleranceFps.size >= 2) {
            val first = toleranceFps.first().toDouble()
            val last = toleranceFps.last().toDouble()
            val low = minOf(first, last)
            val high = maxOf(first, last)
            return actual >= low - 1e-6 && actual <= high + 1e-6
        }
        if (toleranceFps.size == 1) {
            return abs(actual - expected) <= toleranceFps[0].toDouble() + 1e-6
        }
        return false
    }

    fun formatFps(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(java.util.Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

    private fun fpsEval(
        actual: Double?,
        expected: Double,
        toleranceFps: List<Int>,
        missingLabel: String = "not_found",
    ): VerifyEval = if (actual == null) {
        VerifyEval(false, formatFps(expected), missingLabel)
    } else {
        VerifyEval(fpsWithin(actual, expected, toleranceFps), formatFps(expected), formatFps(actual))
    }

    /** /proc/modules 首字段精确匹配模块名。 */
    fun moduleLoaded(procModules: String, module: String): VerifyEval {
        val found = procModules.lineSequence().any { line ->
            line.trim().split(Regex("\\s+")).firstOrNull() == module
        }
        return VerifyEval(found, module, if (found) "loaded" else "missing")
    }

    /** dmesg 匹配 pattern（正则，非法正则退化为固定子串）。 */
    fun dmesgContains(dmesg: String, pattern: String): VerifyEval {
        val found = runCatching { Regex(pattern).containsMatchIn(dmesg) }
            .getOrElse { dmesg.contains(pattern) }
        return VerifyEval(found, pattern, if (found) "matched" else "not_found")
    }

    /** DRM modes 文本包含 expect。 */
    fun drmModesContain(modes: String, expect: String): VerifyEval {
        val found = modes.contains(expect)
        return VerifyEval(found, expect, if (found) "matched" else "not_found")
    }

    /** dumpsys display 文本匹配 expect（正则，非法正则退化为固定子串）。 */
    fun dumpsysDisplayContains(dump: String, expect: String): VerifyEval {
        val found = runCatching { Regex(expect).containsMatchIn(dump) }
            .getOrElse { dump.contains(expect) }
        return VerifyEval(found, expect, if (found) "matched" else "not_found")
    }

    /** dumpsys SurfaceFlinger 的 activeMode vsyncRate。 */
    fun activeModeFps(dump: String, expectFps: Double, toleranceFps: List<Int> = emptyList()): VerifyEval {
        val value = ACTIVE_MODE_VSYNC.find(dump)?.groupValues?.get(1)?.toDoubleOrNull()
            ?: VSYNC_RATE.find(dump)?.groupValues?.get(1)?.toDoubleOrNull()
        return fpsEval(value, expectFps, toleranceFps)
    }

    /** dumpsys display 的 mDisplayModeSpecs render 区间上限（多个取最大）。 */
    fun baseModeRenderFps(dump: String, expectFps: Double, toleranceFps: List<Int> = emptyList()): VerifyEval {
        val value = RENDER_RANGE.findAll(dump)
            .mapNotNull { it.groupValues[1].toDoubleOrNull() }
            .maxOrNull()
        return fpsEval(value, expectFps, toleranceFps)
    }

    /** dumpsys SurfaceFlinger 的 "FPS min:.. max:.. cur:.." 当前值。 */
    fun surfaceflingerFpsCur(dump: String, expectFps: Double, toleranceFps: List<Int> = emptyList()): VerifyEval {
        val value = FPS_CUR.find(dump)?.groupValues?.get(1)?.toDoubleOrNull()
        return fpsEval(value, expectFps, toleranceFps)
    }

    /**
     * uiautomator dump 的 XML 文本：找含 pattern 的行，优先从 pattern 命中片段解析数字，
     * 解析不到再取该行首个数字，与 expectFps 在 toleranceFps 区间内比较。
     */
    fun appText(
        xml: String,
        pattern: String,
        expectFps: Double,
        toleranceFps: List<Int> = emptyList(),
    ): VerifyEval {
        val regex = runCatching { Regex(pattern) }.getOrNull()
            ?: return VerifyEval(false, formatFps(expectFps), "invalid_pattern")
        var number: Double? = null
        for (line in xml.lineSequence()) {
            if (!regex.containsMatchIn(line)) continue
            val matched = regex.find(line)?.value
            number = matched?.let { NUMBER.find(it)?.value?.toDoubleOrNull() }
                ?: NUMBER.find(line)?.value?.toDoubleOrNull()
            if (number != null) break
        }
        return fpsEval(number, expectFps, toleranceFps)
    }

    fun countLinesContaining(text: String, needle: String): Int =
        text.lineSequence().count { it.contains(needle) }

    fun commandTransferFailedCount(dmesg: String): Int =
        countLinesContaining(dmesg, "Command transfer failed")

    fun failedModeCount(dmesg: String): Int =
        countLinesContaining(dmesg, "failed to find mode")

    /** Command transfer failed 计数为 0 或相对基线不增长。 */
    fun noCommandTransferFailed(dmesg: String, baseline: Int): VerifyEval {
        val count = commandTransferFailedCount(dmesg)
        val passed = count == 0 || count <= baseline
        return VerifyEval(passed, "<=$baseline", count.toString())
    }

    /** failed to find mode 计数相对流程开始快照不增长。 */
    fun failedModeCountNotGrowing(dmesg: String, baseline: Int): VerifyEval {
        val count = failedModeCount(dmesg)
        return VerifyEval(count <= baseline, "<=$baseline", count.toString())
    }

    /** 毫秒转秒字符串（shell sleep 用）：整秒不带小数，否则保留三位小数并去尾零。 */
    fun msToSeconds(ms: Long): String {
        if (ms <= 0L) return "0"
        if (ms % 1000L == 0L) return (ms / 1000L).toString()
        return String.format(java.util.Locale.US, "%.3f", ms / 1000.0).trimEnd('0').trimEnd('.')
    }
}
