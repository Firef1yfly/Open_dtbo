package com.firefly.opendtbo

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.firefly.opendtbo.device.AvbInfo
import com.firefly.opendtbo.device.AvbParser
import com.firefly.opendtbo.device.BatteryCollector
import com.firefly.opendtbo.device.DtboBackupManager
import com.firefly.opendtbo.device.BatteryNode
import com.firefly.opendtbo.device.ChargeInfo
import com.firefly.opendtbo.device.ChargeProtocol
import com.firefly.opendtbo.device.ChargeThermalInfo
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
import com.firefly.opendtbo.device.LiveOcCatalog
import java.io.File

/** App-wide singleton holding device info, collected once per app process. */
object AppState {
    /** 临时超频支持检测按欢迎流程完成时预取，页面进入只复用结果。 */
    var liveOcCatalogChecked: Boolean by mutableStateOf(false)
        private set
    var liveOcCatalogLoading: Boolean by mutableStateOf(false)
        private set
    internal var liveOcMatch: LiveOcCatalog.Match? by mutableStateOf(null)
    internal var liveOcCatalogUpdatedAt: String? by mutableStateOf(null)
    internal var liveOcState: OcState by mutableStateOf(OcState.Loading)
    internal var liveOcMessage: String by mutableStateOf("正在检查适配…")
    internal var liveOcSelectedEntry: LiveOcCatalog.Entry? by mutableStateOf(null)
    internal var liveOcCurrentHz: Float? by mutableStateOf(null)
    internal var liveOcBusy: Boolean by mutableStateOf(false)
    internal var liveOcRuntimeStatusChecked: Boolean by mutableStateOf(false)

    var deviceInfo: DeviceInfo? = null
        private set

    /** Display resolution and refresh rate, read once per app process. */
    var screenMetrics: ScreenMetrics? = null
        private set

    /** 启动时静默读取的 dtbo 分区快照，原始字节常驻运行内存。 */
    var dtboDump: DtboDumpInfo? by mutableStateOf(null)

    /** Parsed view of [dtboDump]; null when the dump is missing or unparsable. */
    var dtboTable: DtboTable? by mutableStateOf(null)

    /** AVB verification of [dtboDump], computed at load time from the in-memory bytes. */
    var avbInfo: AvbInfo? by mutableStateOf(null)

    /** 启动时静默读取 dtbo 的状态，供界面展示；null 表示尚未开始。 */
    var dtboLoadState: String? by mutableStateOf(null)

    /** 静默读取是否完成（成功或失败都算完成），供 UI 判断是否还处在加载中。 */
    var dtboLoadDone: Boolean by mutableStateOf(false)

    /** 当前活跃面板的刷新率参数，读自 [dtboDump]。 */
    var panelTuning: PanelTuning? by mutableStateOf(null)

    /** 用户在刷新率页/电池页里做的改动，打包时写进镜像。 */
    var panelPatch: PanelPatch by mutableStateOf(PanelPatch())

    /** 从 dtbo 读到的关机电压节点；随 dtboDump 一起刷新。 */
    var shutdownVoltage: ShutdownVoltageInfo? by mutableStateOf(null)

    /** 从 dtbo 读到的充电功率/电流/温控属性；随 dtboDump 一起刷新。 */
    var chargeInfo: ChargeInfo? by mutableStateOf(null)

    /** 从 dtbo 读到的充电温控墙/温控曲线/满速范围；随 dtboDump 一起刷新。 */
    var chargeThermal: ChargeThermalInfo? by mutableStateOf(null)

    /** 最近一次打包产物；null 表示还没打包。 */
    var packedImage: PackResult? by mutableStateOf(null)

    /** 电池/充电节点分组，进入电池页或刷新时采集，进程内缓存。 */
    var batteryGroups: List<BatteryCollector.Group>? by mutableStateOf(null)

    /** 当前活跃充电协议快照，进入电池页或刷新时采集，进程内缓存。 */
    var chargeProtocol: ChargeProtocol? by mutableStateOf(null)

    /** 运行时温控快照（档位/温度），进入电池页或刷新时采集，进程内缓存。 */
    var runtimeThermal: BatteryCollector.RuntimeThermal? by mutableStateOf(null)

    /** 首次进入电池页点击前是否弹过警告（进程内，每次启动重置）。 */
    var batteryWarningShown: Boolean by mutableStateOf(false)

    /**
     * 访问级别：由欢迎流程根据 Root 能力决定。
     * - [AccessLevel.FULL]：持久化 Root，全部功能可用；
     * - [AccessLevel.TEMP_OC]：临时 Root，仅允许临时屏幕超频；
     * - [AccessLevel.READ_ONLY]：无可用 Root，只读预览。
     */
    var accessLevel: AccessLevel by mutableStateOf(AccessLevel.FULL)

    /** 只读预览模式：无可用 Root，仅保留查看。 */
    val previewOnly: Boolean get() = accessLevel == AccessLevel.READ_ONLY

    /** 完整分区权限：仅持久化 Root 可用，控制 DTBO 分区/电池节点写入与备份。 */
    val fullAccess: Boolean get() = accessLevel == AccessLevel.FULL

    /** 采集电池/充电节点（IO 线程），可选强制刷新。 */
    suspend fun ensureBatteryGroups(force: Boolean = false): List<BatteryCollector.Group> {
        if (!force && batteryGroups != null) return batteryGroups!!
        val fresh = withContext(Dispatchers.IO) { BatteryCollector.collect() }
        batteryGroups = fresh
        return fresh
    }

    /** 采集活跃充电协议（IO 线程），可选强制刷新。 */
    suspend fun ensureChargeProtocol(force: Boolean = false): ChargeProtocol {
        if (!force && chargeProtocol != null) return chargeProtocol!!
        val fresh = withContext(Dispatchers.IO) { BatteryCollector.collectChargeProtocol() }
        chargeProtocol = fresh
        return fresh
    }

    /** 采集运行时温控快照（IO 线程），可选强制刷新。 */
    suspend fun ensureRuntimeThermal(force: Boolean = false): BatteryCollector.RuntimeThermal {
        if (!force && runtimeThermal != null) return runtimeThermal!!
        val fresh = withContext(Dispatchers.IO) { BatteryCollector.collectRuntimeThermal() }
        runtimeThermal = fresh
        return fresh
    }

    /** 写入一个电池/充电节点（IO 线程）。仅完整模式允许写入。 */
    suspend fun writeBatteryNode(node: BatteryNode, value: String): Boolean {
        if (!fullAccess) return false
        return withContext(Dispatchers.IO) { BatteryCollector.write(node, value) }
    }

    suspend fun ensureDeviceInfo(appVersion: String): DeviceInfo {
        deviceInfo?.let { return it }
        val fresh = withContext(Dispatchers.IO) { DeviceInfoCollector.collect(appVersion) }
        deviceInfo = fresh
        return fresh
    }

    /** 从本地缓存恢复适配结果，全程不访问网络。 */
    suspend fun restoreLiveOcCatalogCache(context: Context): LiveOcCatalog.Match? {
        val catalog = withContext(Dispatchers.IO) { LiveOcCatalog.loadCached(context.applicationContext.cacheDir) }
        val info = ensureDeviceInfo(BuildConfig.VERSION_NAME)
        liveOcCatalogUpdatedAt = catalog?.updatedAt
        liveOcMatch = if (catalog != null) {
            LiveOcCatalog.match(catalog, info.deviceCodename, info.kernelVersion)
        } else {
            LiveOcCatalog.Match(null, "暂无适配缓存，可在临时屏幕超频页面下拉检查更新")
        }
        liveOcCatalogChecked = true
        return liveOcMatch
    }

    /** 首次欢迎检测或页面手动下拉时拉取云端清单并匹配设备。 */
    suspend fun ensureLiveOcCatalog(context: Context, force: Boolean = false): Result<LiveOcCatalog.Match?> {
        if (!force && liveOcCatalogChecked) return Result.success(liveOcMatch)
        if (liveOcCatalogLoading) return Result.success(liveOcMatch)
        liveOcCatalogLoading = true
        return try {
            val result = LiveOcCatalog.load(context.applicationContext.cacheDir).mapCatching { catalog ->
                val info = ensureDeviceInfo(BuildConfig.VERSION_NAME)
                liveOcCatalogUpdatedAt = catalog?.updatedAt
                if (catalog == null) {
                    LiveOcCatalog.Match(null, "无法获取适配清单，请检查网络")
                } else {
                    LiveOcCatalog.match(catalog, info.deviceCodename, info.kernelVersion)
                }
            }
            result.fold(
                onSuccess = { match ->
                    liveOcMatch = match
                    liveOcCatalogChecked = true
                },
                onFailure = { error ->
                    liveOcMatch = LiveOcCatalog.Match(null, error.message ?: "无法检查适配")
                    liveOcCatalogUpdatedAt = null
                    liveOcCatalogChecked = true
                },
            )
            result.map { liveOcMatch }
        } finally {
            liveOcCatalogLoading = false
        }
    }

    suspend fun ensureScreenMetrics(context: Context): ScreenMetrics {
        screenMetrics?.let { return it }
        val appContext = context.applicationContext
        val fresh = withContext(Dispatchers.Default) { ScreenMetricsCollector.collect(appContext) }
        screenMetrics = fresh
        return fresh
    }

    /**
     * 启动时静默读取 dtbo 分区：root 读取原始字节到运行内存，解析表项、面板参数、
     * 关机电压与 AVB 校验，全程不落盘。只读预览模式跳过官方备份的自动创建。
     */
    suspend fun readDtbo(context: Context, force: Boolean = false): Result<Unit> {
        if (!force && dtboLoadDone) return Result.success(Unit)
        val appContext = context.applicationContext
        dtboLoadDone = false
        return withContext(Dispatchers.IO) {
            try {
                val snapshot = DeviceInfoCollector.readDtboBytes()
                val bytes = snapshot.bytes
                val table = try {
                    DtboParser.parseHeader(bytes)
                } catch (e: IllegalArgumentException) {
                    // 分区不是标准 dtbo 表（例如部分机型的打包格式不同）：保留原始快照供解包页展示原因，
                    // 其余页面降级为空状态，不让启动流程崩溃。
                    withContext(Dispatchers.Main) {
                        dtboDump = DtboDumpInfo(snapshot.node, bytes, bytes.size.toLong())
                        dtboTable = null
                        avbInfo = AvbParser.parseBytes(bytes)
                        panelTuning = null
                        shutdownVoltage = null
                        chargeInfo = null
                        chargeThermal = null
                        panelPatch = PanelPatch()
                        packedImage = null
                        dtboLoadState = "dtbo 分区格式不受支持：${e.message ?: "解析失败"}"
                        dtboLoadDone = true
                    }
                    return@withContext Result.success(Unit)
                }
                val tuning = DtboEditor.readBytes(bytes, deviceInfo?.panelToken)
                val avb = AvbParser.parseBytes(bytes)
                val shutdown = DtboEditor.readShutdownVoltageBytes(bytes)
                val charge = DtboEditor.readChargeInfoBytes(bytes)
                val thermal = DtboEditor.readChargeThermalBytes(bytes)
                // 首次读取时自动保存一份原版（官方）备份，供后续恢复；只读预览模式跳过。
                if (fullAccess) DtboBackupManager.ensureOfficial(appContext)
                withContext(Dispatchers.Main) {
                    dtboDump = DtboDumpInfo(snapshot.node, bytes, bytes.size.toLong())
                    dtboTable = table
                    avbInfo = avb
                    panelTuning = tuning
                    shutdownVoltage = shutdown
                    chargeInfo = charge
                    chargeThermal = thermal
                    panelPatch = PanelPatch()
                    packedImage = null
                    dtboLoadState = null
                    dtboLoadDone = true
                }
                Result.success(Unit)
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    dtboLoadState = "dtbo 读取失败：${e.message ?: "未知错误"}"
                    dtboLoadDone = true
                }
                Result.failure(e)
            }
        }
    }

    /** 按 [panelPatch] 打包一份新的 dtbo 镜像，输出到缓存目录。源为运行内存中的快照。 */
    suspend fun packDtbo(context: Context, panelToken: String?): Result<String> {
        val appContext = context.applicationContext
        val source = dtboDump?.bytes ?: return Result.failure(IllegalStateException("尚未读取 dtbo 分区"))
        return withContext(Dispatchers.IO) {
            val output = File(appContext.cacheDir, "tmp/dtbo_patched.img")
            val result = DtboEditor.packBytes(
                sourceBytes = source,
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

    /** 刷入指定镜像文件到槽位（回滚 / 打包刷入共用）；slot null 自动用当前槽。 */
    suspend fun flashImage(context: Context, image: File, slot: String? = null): Result<FlashResult> {
        if (!fullAccess) return Result.failure(IllegalStateException("当前权限不支持刷入分区"))
        val appContext = context.applicationContext
        val result = withContext(Dispatchers.IO) {
            DtboFlasher.flash(
                image = image,
                backupDir = File(
                    com.firefly.opendtbo.device.DtboBackupManager.externalRootDir(appContext),
                    "flash_backups",
                ).apply { mkdirs() },
                slot = slot,
            )
        }
        // 刷入成功后分区内容已变，重新读一遍让界面与实际一致。
        if (result.isSuccess) readDtbo(context, force = true)
        return result
    }

    /** 刷入最近一次打包产物；slot 为 "a"/"b" 时写指定槽位，null 自动用当前槽。 */
    suspend fun flashDtbo(context: Context, slot: String? = null): Result<FlashResult> {
        val packed = packedImage
            ?: return Result.failure(IllegalStateException("还没有打包产物"))
        return flashImage(context, File(packed.output), slot)
    }

    /** 回滚到指定历史备份；slot null 自动用当前槽。 */
    suspend fun rollbackBackup(context: Context, record: com.firefly.opendtbo.device.BackupRecord, slot: String? = null): Result<FlashResult> {
        val file = com.firefly.opendtbo.device.DtboBackupManager.file(context, record)
        if (!file.exists()) return Result.failure(IllegalStateException("备份文件不存在"))
        return flashImage(context, file, slot)
    }

    /**
     * 把打包产物导出到内部存储根目录 Open_dtbo，返回目标路径。
     */
    suspend fun exportPackedImage(context: Context): Result<String> {
        val packed = packedImage
            ?: return Result.failure(IllegalStateException("还没有打包产物"))
        return withContext(Dispatchers.IO) {
            try {
                val dir = com.firefly.opendtbo.device.DtboBackupManager.externalRootDir(context.applicationContext)
                val out = File(dir, "dtbo_patched_${System.currentTimeMillis()}.img")
                File(packed.output).copyTo(out, overwrite = true)
                Result.success(out.absolutePath)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /** 主动备份当前 dtbo 分区，附带名称与当时的改动项目。只读预览模式禁止备份。 */
    suspend fun createBackup(context: Context, name: String, changes: String): Result<com.firefly.opendtbo.device.BackupRecord> {
        if (!fullAccess) return Result.failure(IllegalStateException("当前权限不支持备份分区"))
        return withContext(Dispatchers.IO) {
            DtboBackupManager.backup(context.applicationContext, name, changes)
        }
    }

    /** 读取所有 DTBO 备份。 */
    suspend fun listBackups(context: Context) =
        withContext(Dispatchers.IO) { DtboBackupManager.list(context.applicationContext) }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 20 -> "%.2f MB".format(bytes / 1048576.0)
    bytes >= 1L shl 10 -> "%.2f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
