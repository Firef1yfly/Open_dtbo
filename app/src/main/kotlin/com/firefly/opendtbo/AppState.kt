package com.firefly.opendtbo

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.firefly.opendtbo.device.AvbInfo
import com.firefly.opendtbo.device.BatteryCollector
import com.firefly.opendtbo.device.BatteryNode
import com.firefly.opendtbo.device.DeviceInfo
import com.firefly.opendtbo.device.DeviceInfoCollector
import com.firefly.opendtbo.device.DtboEditor
import com.firefly.opendtbo.device.DtboFlasher
import com.firefly.opendtbo.device.DtboParser
import com.firefly.opendtbo.device.DtboTable
import com.firefly.opendtbo.device.FlashResult
import com.firefly.opendtbo.device.PackResult
import com.firefly.opendtbo.device.PanelPatch
import com.firefly.opendtbo.device.PanelTuning
import com.firefly.opendtbo.device.ScreenMetrics
import com.firefly.opendtbo.device.ShutdownVoltageInfo
import com.firefly.opendtbo.device.ScreenMetricsCollector
import java.io.File

/** App-wide singleton holding device info, collected once per app process. */
object AppState {
    var deviceInfo: DeviceInfo? = null
        private set

    /** Display resolution and refresh rate, read once per app process. */
    var screenMetrics: ScreenMetrics? = null
        private set

    /** Result of the confirmed dtbo dump, or null if never dumped. */
    var dtboDump: DtboDumpInfo? by mutableStateOf(null)

    /** Parsed view of [dtboDump]; null when the dump is missing or unparsable. */
    var dtboTable: DtboTable? by mutableStateOf(null)

    /** AVB verification of [dtboDump], computed lazily on the unpack page. */
    var avbInfo: AvbInfo? by mutableStateOf(null)

    /** 当前活跃面板的刷新率参数，读自 [dtboDump]。 */
    var panelTuning: PanelTuning? by mutableStateOf(null)

    /** 用户在刷新率页/电池页里做的改动，打包时写进镜像。 */
    var panelPatch: PanelPatch by mutableStateOf(PanelPatch())

    /** 从 dtbo 读到的关机电压节点；随 dtboDump 一起刷新。 */
    var shutdownVoltage: ShutdownVoltageInfo? by mutableStateOf(null)

    /** 最近一次打包产物；null 表示还没打包。 */
    var packedImage: PackResult? by mutableStateOf(null)

    /**
     * Whether the "read dtbo" dialog has already been answered in this process.
     * The dialog is shown once on first launch; afterwards the partition is only
     * re-read when the user explicitly asks for it on the DTBO tab.
     */
    var dtboPromptAnswered: Boolean by mutableStateOf(false)

    /** 电池/充电节点分组，进入电池页或刷新时采集，进程内缓存。 */
    var batteryGroups: List<BatteryCollector.Group>? by mutableStateOf(null)

    /** 首次进入电池页点击前是否弹过警告（进程内，每次启动重置）。 */
    var batteryWarningShown: Boolean by mutableStateOf(false)

    /** 采集电池/充电节点（IO 线程），可选强制刷新。 */
    suspend fun ensureBatteryGroups(force: Boolean = false): List<BatteryCollector.Group> {
        if (!force && batteryGroups != null) return batteryGroups!!
        val fresh = withContext(Dispatchers.IO) { BatteryCollector.collect() }
        batteryGroups = fresh
        return fresh
    }

    /** 写入一个电池/充电节点（IO 线程）。 */
    suspend fun writeBatteryNode(node: BatteryNode, value: String): Boolean =
        withContext(Dispatchers.IO) { BatteryCollector.write(node, value) }

    suspend fun ensureDeviceInfo(appVersion: String): DeviceInfo {
        deviceInfo?.let { return it }
        val fresh = withContext(Dispatchers.IO) { DeviceInfoCollector.collect(appVersion) }
        deviceInfo = fresh
        return fresh
    }

    suspend fun ensureScreenMetrics(context: Context): ScreenMetrics {
        screenMetrics?.let { return it }
        val appContext = context.applicationContext
        val fresh = withContext(Dispatchers.Default) { ScreenMetricsCollector.collect(appContext) }
        screenMetrics = fresh
        return fresh
    }

    /**
     * Dumps the dtbo partition into the app cache and parses it.
     * Used both by the first-launch consent dialog and by the manual re-read.
     */
    suspend fun readDtbo(context: Context): Result<Unit> {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            try {
                val image = File(appContext.cacheDir, "tmp/dtbo.img")
                val node = DeviceInfoCollector.dumpDtbo(image)
                val extractDir = File(appContext.cacheDir, "tmp/dtbo")
                val table = DtboParser.parse(image, extractDir)
                val tuning = DtboEditor.read(image, deviceInfo?.panelToken)
                withContext(Dispatchers.Main) {
                    dtboDump = DtboDumpInfo(node, image.absolutePath, image.length())
                    dtboTable = table
                    // A new dump invalidates anything derived from the old one.
                    avbInfo = null
                    panelTuning = tuning
                    shutdownVoltage = DtboEditor.readShutdownVoltage(image)
                    panelPatch = PanelPatch()
                    packedImage = null
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /** 按 [panelPatch] 打包一份新的 dtbo 镜像，输出到缓存目录。 */
    suspend fun packDtbo(context: Context, panelToken: String?): Result<String> {
        val appContext = context.applicationContext
        val source = dtboDump?.file ?: return Result.failure(IllegalStateException("尚未读取 dtbo 分区"))
        return withContext(Dispatchers.IO) {
            val output = File(appContext.cacheDir, "tmp/dtbo_patched.img")
            val result = DtboEditor.pack(
                source = File(source),
                output = output,
                patch = panelPatch,
                activePanel = panelToken,
            )
            result.fold(
                onSuccess = { pack ->
                    withContext(Dispatchers.Main) { packedImage = pack }
                    Result.success("已打包 ${formatBytes(pack.sizeBytes)} · ${pack.detail}")
                },
                onFailure = { Result.failure(it) },
            )
        }
    }

    /** 刷入最近一次打包产物。 */
    suspend fun flashDtbo(context: Context): Result<FlashResult> {
        val appContext = context.applicationContext
        val packed = packedImage
            ?: return Result.failure(IllegalStateException("还没有打包产物"))
        val result = withContext(Dispatchers.IO) {
            DtboFlasher.flash(File(packed.output), File(appContext.filesDir, "dtbo_backup"))
        }
        // 刷入成功后分区内容已变，重新读一遍让界面与实际一致。
        if (result.isSuccess) readDtbo(context)
        return result
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 20 -> "%.2f MB".format(bytes / 1048576.0)
    bytes >= 1L shl 10 -> "%.2f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
