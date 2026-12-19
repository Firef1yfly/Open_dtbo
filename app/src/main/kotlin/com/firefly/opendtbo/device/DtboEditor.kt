package com.firefly.opendtbo.device

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * 关机电压在 dtbo 里的位置：节点路径 + 属性名 + 当前原始值（u32）。
 * 同一含义可能出现在多个节点（如 mca_qcom_subpmic_proxy 的 qcom,shutdown-voltage
 * 与 strategy-fg 的 vcutoff_sw/vcutoff_fw），全部列出以便统一改写。
 */
data class ShutdownVoltageProp(
    val node: String,
    val name: String,
    val value: Long,
)

/** 关机电压读取结果。 */
data class ShutdownVoltageInfo(
    val props: List<ShutdownVoltageProp>,
) {
    /** 是否读到至少一个可改属性。 */
    val found: Boolean get() = props.isNotEmpty()

    /** 主要展示值：优先 mca_qcom_subpmic_proxy 的 shutdown-voltage。 */
    val primary: ShutdownVoltageProp? get() =
        props.firstOrNull { it.name == "qcom,shutdown-voltage" } ?: props.firstOrNull()
}

/** 面板上可调的三类数值。 */
data class PanelTuning(
    /** 面板节点路径，例如 `/fragment@113/__overlay__/qcom,mdss_dsi_o10u_42_02_0a_dsc_vid`。 */
    val panelNode: String,
    val panelName: String,
    /** 动态刷新率档位（`qcom,dsi-supported-dfps-list`）。 */
    val dfps: List<Int>,
    /** 最高刷新率（`qcom,mdss-dsi-panel-framerate`）。 */
    val framerate: Int,
    /** 面板频率（`qcom,mdss-dsi-panel-clockrate`，单位 Hz）。 */
    val clockrate: Long,
    /** 面板分辨率，仅用于展示。 */
    val width: Int,
    val height: Int,
) {
    val clockrateMhz: Int get() = if (clockrate > 0) (clockrate / 1_000_000).toInt() else 0
}

/** 修改后的候选值；null 表示保持原值。 */
data class PanelPatch(
    val dfps: List<Int>? = null,
    val framerate: Int? = null,
    val clockrate: Long? = null,
    /** 关机电压目标值（原始 u32，单位 mV，如 0x9c4=2500mV=2.5V）；null 表示不改。 */
    val shutdownVoltage: Long? = null,
) {
    val isEmpty: Boolean get() =
        dfps == null && framerate == null && clockrate == null && shutdownVoltage == null
}

/** 打包结果。 */
data class PackResult(
    val output: String,
    val sizeBytes: Long,
    /** AVB 摘要是否已重算（仅无签名的镜像可重算）。 */
    val avbResealed: Boolean,
    /** 说明文字，用于界面展示。 */
    val detail: String,
)

/**
 * 在 dtbo 镜像里定位当前活跃面板，并改写它的刷新率相关属性。
 *
 * 所有可调属性都是长度固定的 u32（dfps 列表是 N 个 u32，N 不变时长度不变），
 * 因此可以就地改写字节，不需要重建整棵设备树。
 */
object DtboEditor {

    private const val DT_TABLE_MAGIC = 0xd7b7ab1e.toInt()
    private const val FDT_MAGIC = 0xd00dfeed.toInt()

    private const val FDT_BEGIN_NODE = 1
    private const val FDT_END_NODE = 2
    private const val FDT_PROP = 3
    private const val FDT_NOP = 4
    private const val FDT_END = 9

    private const val PROP_DFPS = "qcom,dsi-supported-dfps-list"
    private const val PROP_FRAMERATE = "qcom,mdss-dsi-panel-framerate"
    private const val PROP_CLOCKRATE = "qcom,mdss-dsi-panel-clockrate"
    private const val PROP_WIDTH = "qcom,mdss-dsi-panel-width"
    private const val PROP_HEIGHT = "qcom,mdss-dsi-panel-height"
    private const val PROP_PANEL_NAME = "qcom,mdss-dsi-panel-name"

    // 关机电压相关属性：电源管理节点 mca_qcom_subpmic_proxy 的
    // qcom,shutdown-voltage，以及电量计 strategy-fg 的 vcutoff_sw / vcutoff_fw。
    private val SHUTDOWN_VOLTAGE_PROPS = listOf(
        "qcom,shutdown-voltage",
        "vcutoff_sw",
        "vcutoff_fw",
    )

    /** 读取当前镜像里活跃面板的可调参数；找不到面板时返回 null。 */
    fun read(image: File, activePanel: String?): PanelTuning? = readBytes(image.readBytes(), activePanel)

    /** 从运行内存中的 dtbo 字节读取活跃面板参数。 */
    fun readBytes(bytes: ByteArray, activePanel: String?): PanelTuning? {
        val overlay = firstOverlayRange(bytes) ?: return null
        val props = collectProperties(bytes, overlay.first, overlay.second)
        if (props.isEmpty()) return null

        val wanted = normalizePanelToken(activePanel)
        // 面板节点是 timing 子节点的父节点：它自己带 dfps 或 panel-name。
        fun isPanelNode(path: String): Boolean {
            if (path.contains("/timing@")) return false
            val list = props[path].orEmpty()
            return list.any { it.name == PROP_DFPS } || list.any { it.name == PROP_PANEL_NAME }
        }
        // `__local_fixups__` / `__symbols__` 是 dtbo 的元数据树，
        // 同名节点下只有 phandle 偏移，不是面板本身。
        fun isMetadataPath(path: String): Boolean =
            path.startsWith("/__local_fixups__") || path.startsWith("/__symbols__")

        val panelNode = props.keys.firstOrNull { path ->
            !isMetadataPath(path) &&
                wanted.isNotEmpty() &&
                path.trimEnd('/').substringAfterLast('/') == wanted
        } ?: return null

        val own = props[panelNode].orEmpty()
        val timings = props.filterKeys { it.startsWith("$panelNode/") }
            .entries
            .firstOrNull { entry -> entry.value.any { it.name == PROP_FRAMERATE } }
            ?.value
            .orEmpty()

        fun valueOf(name: String): Long? = (
            timings.firstOrNull { it.name == name } ?: own.firstOrNull { it.name == name }
            )?.let { prop ->
            if (prop.length == 4) readU32(bytes, prop.valueOffset).toLong() else null
        }

        val dfpsOffsetProp = own.firstOrNull { it.name == PROP_DFPS }
        val dfps = dfpsOffsetProp?.let { prop ->
            (0 until prop.length / 4).map { readU32(bytes, prop.valueOffset + it * 4) }
        }.orEmpty()

        val panelName = own.firstOrNull { it.name == PROP_PANEL_NAME }
            ?.let { readString(bytes, it.valueOffset, it.length) }
            ?: panelNode.substringAfterLast('/')

        return PanelTuning(
            panelNode = panelNode,
            panelName = panelName,
            dfps = dfps,
            framerate = valueOf(PROP_FRAMERATE)?.toInt() ?: 0,
            clockrate = valueOf(PROP_CLOCKRATE) ?: 0L,
            width = valueOf(PROP_WIDTH)?.toInt() ?: 0,
            height = valueOf(PROP_HEIGHT)?.toInt() ?: 0,
        )
    }

    /**
     * 从镜像里读取关机电压相关属性（按属性名全树搜索，不限面板节点）。
     * 这些属性分散在电源管理节点里，用属性名匹配最稳妥。必须在 IO 线程调用。
     */
    fun readShutdownVoltage(image: File): ShutdownVoltageInfo = try {
        readShutdownVoltageBytes(image.readBytes())
    } catch (_: Exception) {
        ShutdownVoltageInfo(emptyList())
    }

    /** 从运行内存中的 dtbo 字节读取关机电压属性。 */
    fun readShutdownVoltageBytes(bytes: ByteArray): ShutdownVoltageInfo {
        val overlay = firstOverlayRange(bytes) ?: return ShutdownVoltageInfo(emptyList())
        val props = collectProperties(bytes, overlay.first, overlay.second)
        val found = mutableListOf<ShutdownVoltageProp>()
        props.forEach { (path, list) ->
            if (path.startsWith("/__local_fixups__") || path.startsWith("/__symbols__")) return@forEach
            list.forEach { prop ->
                if (prop.name in SHUTDOWN_VOLTAGE_PROPS && prop.length == 4) {
                    found.add(
                        ShutdownVoltageProp(
                            node = path,
                            name = prop.name,
                            value = readU32(bytes, prop.valueOffset).toLong() and 0xFFFFFFFFL,
                        ),
                    )
                }
            }
        }
        return ShutdownVoltageInfo(found)
    }

    /**
     * 把 [patch] 应用到 [source]，写出新的 dtbo 镜像到 [output]。
     *
     * 数值类属性只改字节、不改长度；DFPS 档位数量变化时会在 struct 块里
     * 插入或删除 4 字节，后续内容整体位移，位移由 dtbo 表与 vbmeta 之间的
     * 零填充吸收，所以镜像总长不变。若镜像的 AVB 算法是 NONE（只用 hash
     * 描述符），顺带重算摘要；有签名时保留原摘要（无法重签，说明里会写明）。
     */
    fun pack(source: File, output: File, patch: PanelPatch, activePanel: String?): Result<PackResult> =
        try {
            packBytes(source.readBytes(), output, patch, activePanel)
        } catch (e: Exception) {
            Result.failure(e)
        }

    /**
     * 以运行内存中的 dtbo 字节为源打包，写出到 [output]。
     * [sourceBytes] 不会被就地修改（内部先复制一份）。
     */
    fun packBytes(
        sourceBytes: ByteArray,
        output: File,
        patch: PanelPatch,
        activePanel: String?,
    ): Result<PackResult> {
        if (patch.isEmpty) return Result.failure(IllegalArgumentException("没有任何修改"))
        val bytes = sourceBytes.copyOf()
        val table = readTable(bytes)
            ?: return Result.failure(IllegalArgumentException("不是有效的 dtbo 镜像"))
        val props = collectProperties(bytes, table.blobStart, table.blobEnd)
        fun isMetadataPath(path: String): Boolean =
            path.startsWith("/__local_fixups__") || path.startsWith("/__symbols__")

        // 关机电压：按属性名全树就地改写定长 u32，与面板节点无关，先处理。
        var shutdownCount = 0
        patch.shutdownVoltage?.let { value ->
            if (value < 0 || value > 0xFFFFFFFFL) {
                return Result.failure(IllegalArgumentException("关机电压超出 u32 范围"))
            }
            props.forEach { (path, list) ->
                if (isMetadataPath(path)) return@forEach
                list.forEach { prop ->
                    if (prop.name in SHUTDOWN_VOLTAGE_PROPS && prop.length == 4) {
                        writeU32(bytes, prop.valueOffset, value.toInt())
                        shutdownCount++
                    }
                }
            }
            if (shutdownCount == 0) {
                return Result.failure(IllegalArgumentException("镜像里找不到关机电压节点（qcom,shutdown-voltage / vcutoff_sw / vcutoff_fw）"))
            }
        }

        // 面板相关改动才需要定位面板节点；只改关机电压时跳过。
        val needPanel = patch.dfps != null || patch.framerate != null || patch.clockrate != null
        val wanted = normalizePanelToken(activePanel)
        val panelNode = if (needPanel) {
            props.keys.firstOrNull { path ->
                !isMetadataPath(path) && path.trimEnd('/').substringAfterLast('/') == wanted
            } ?: return Result.failure(IllegalArgumentException("镜像里找不到面板节点：$wanted"))
        } else {
            ""
        }

        val own = props[panelNode].orEmpty()
        val timingNode = props.entries.firstOrNull { (path, list) ->
            path.startsWith("$panelNode/") && list.any { it.name == PROP_FRAMERATE }
        }
        val timingProps = timingNode?.value.orEmpty()

        // 先写定长属性：它们在 struct 块里的位置不变，改档位数量时会被整体搬走。
        patch.framerate?.let { value ->
            val prop = timingProps.firstOrNull { it.name == PROP_FRAMERATE }
                ?: own.firstOrNull { it.name == PROP_FRAMERATE }
                ?: return Result.failure(IllegalArgumentException("面板缺少 $PROP_FRAMERATE"))
            writeU32(bytes, prop.valueOffset, value)
        }
        patch.clockrate?.let { value ->
            val prop = timingProps.firstOrNull { it.name == PROP_CLOCKRATE }
                ?: own.firstOrNull { it.name == PROP_CLOCKRATE }
                ?: return Result.failure(IllegalArgumentException("面板缺少 $PROP_CLOCKRATE"))
            writeU32(bytes, prop.valueOffset, value.coerceAtMost(0xFFFFFFFFL).toInt())
        }

        // 最后处理 DFPS：数量变化会移动后面的字节，必须放在所有定位完成之后。
        var resized = false
        patch.dfps?.let { list ->
            if (list.isEmpty()) return Result.failure(IllegalArgumentException("至少要保留一个档位"))
            if (list.size > MAX_DFPS_SLOTS) {
                return Result.failure(IllegalArgumentException("档位最多 $MAX_DFPS_SLOTS 个"))
            }
            if (list.any { it < RATE_MIN || it > RATE_MAX }) {
                return Result.failure(
                    IllegalArgumentException("档位必须是 $RATE_MIN–$RATE_MAX 之间的整数"),
                )
            }
            val prop = own.firstOrNull { it.name == PROP_DFPS }
                ?: return Result.failure(IllegalArgumentException("面板缺少 $PROP_DFPS"))
            val failure = resizeDfps(bytes, table, prop, list)
            if (failure != null) return Result.failure(IllegalArgumentException(failure))
            resized = list.size != prop.length / 4
        }

        // 档位数量变了，dtbo 表的 total_size 也跟着变，AVB 描述符里的镜像长度要同步。
        val imageSize = if (resized) readU32(bytes, 4).toLong() and 0xFFFFFFFFL else null
        val resealed = try {
            resealAvb(bytes, imageSize)
        } catch (_: Exception) {
            null
        }

        return try {
            output.parentFile?.mkdirs()
            output.writeBytes(bytes)
            val editText = buildString {
                if (shutdownCount > 0) append("已改关机电压 $shutdownCount 处")
                if (patch.dfps != null || patch.framerate != null || patch.clockrate != null) {
                    if (isNotEmpty()) append("、")
                    append(if (resized) "面板属性并调整了档位数量" else "面板属性")
                }
                if (isEmpty()) append("已就地改写属性")
            }
            val detail = when (resealed) {
                true -> "$editText，并重算了 AVB 摘要（ALGORITHM=NONE）"
                false -> "$editText；镜像带签名，AVB 摘要未重算，刷入后校验会失败"
                null -> "$editText；未找到 AVB 元数据"
            }
            Result.success(
                PackResult(output.absolutePath, output.length(), resealed == true, detail),
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- 解析辅助 ----

    private class EditableProp(val name: String, val valueOffset: Int, val length: Int)

    /** dtbo 表里第一个 overlay 的位置信息。 */
    private class DtboTable(
        /** FDT blob 起始绝对偏移。 */
        val blobStart: Int,
        /** FDT blob 结束绝对偏移（不含）。 */
        val blobEnd: Int,
        /** 该 overlay 条目在表里的偏移。 */
        val entryAt: Int,
        /** 表里的 overlay 条目数。 */
        val entryCount: Int,
    )

    /**
     * 解析 dt_table_header，取出第一个 overlay 的位置。
     * dt_table_header: 0 magic, 4 total_size, 8 header_size, 12 entry_size,
     * 16 entry_count, 20 entries_offset, 24 page_size, 28 version.
     */
    private fun readTable(bytes: ByteArray): DtboTable? {
        if (bytes.size < 32) return null
        if (readU32(bytes, 0) != DT_TABLE_MAGIC) return null
        val entryCount = readU32(bytes, 16)
        val entriesOffset = readU32(bytes, 20)
        if (entryCount <= 0 || entriesOffset < 0 || entriesOffset + 16 > bytes.size) return null
        val dtSize = readU32(bytes, entriesOffset)
        val start = readU32(bytes, entriesOffset + 4).coerceIn(0, bytes.size)
        val end = (start + dtSize).coerceIn(start, bytes.size)
        if (end - start < 40) return null
        if (readU32(bytes, start) != FDT_MAGIC) return null
        return DtboTable(start, end, entriesOffset, entryCount)
    }

    /** 返回 dtbo 表里第一个 overlay 的 FDT 范围（[start, end)）。 */
    private fun firstOverlayRange(bytes: ByteArray): Pair<Int, Int>? {
        val table = readTable(bytes) ?: return null
        return table.blobStart to table.blobEnd
    }

    /**
     * 把 [prop] 的值换成 [values]，数量允许和原来不同。
     *
     * FDT 的属性长度是变长的：增删档位相当于在 struct 块里插入/删除 4 字节，
     * 后面的字节整体后移/前移。dtbo 表与真正的 vbmeta 之间通常留了一段零填充，
     * 位移用这段空隙吸收，因此镜像总长不变、vbmeta 位置也不动。
     *
     * @return 失败原因；null 表示成功。
     */
    private fun resizeDfps(
        bytes: ByteArray,
        table: DtboTable,
        prop: EditableProp,
        values: List<Int>,
    ): String? {
        val newLength = values.size * 4
        val delta = newLength - prop.length
        if (delta == 0) {
            values.forEachIndexed { index, value ->
                writeU32(bytes, prop.valueOffset + index * 4, value)
            }
            return null
        }
        if (table.entryCount != 1) {
            return "镜像里有 ${table.entryCount} 个 overlay，暂不支持增删档位"
        }
        // 可用的上界是 vbmeta 起点；没有 AVB 时用镜像末尾。
        val limit = avbVbmetaOffset(bytes)?.takeIf { it > table.blobEnd } ?: bytes.size
        if (limit <= table.blobEnd) return "镜像里没有给新增档位留出空间"
        val oldEnd = prop.valueOffset + prop.length
        if (oldEnd > limit) return "档位属性已贴到镜像末尾，无法调整数量"

        if (delta > 0) {
            val spare = limit - delta
            if (spare < table.blobEnd) {
                val room = (limit - table.blobEnd) / 4
                return "镜像剩余空间不足，最多还能再加 $room 个档位"
            }
            // 被挤掉的 delta 字节必须是空的，否则会覆盖后面的内容。
            if ((spare until limit).any { bytes[it] != 0.toByte() }) {
                return "dtbo 表后面没有空隙，无法扩展档位"
            }
            System.arraycopy(bytes, oldEnd, bytes, oldEnd + delta, limit - delta - oldEnd)
        } else {
            val shift = -delta
            System.arraycopy(bytes, oldEnd, bytes, oldEnd - shift, limit - oldEnd)
            bytes.fill(0, limit - shift, limit)
        }

        values.forEachIndexed { index, value ->
            writeU32(bytes, prop.valueOffset + index * 4, value)
        }
        // FDT_PROP 的 token 后面紧跟长度字段。
        writeU32(bytes, prop.valueOffset - 8, newLength)

        // FDT 头：4 totalsize、12 off_dt_strings、36 size_dt_struct。
        val base = table.blobStart
        writeU32(bytes, base + 4, readU32(bytes, base + 4) + delta)
        writeU32(bytes, base + 36, readU32(bytes, base + 36) + delta)
        val offStrings = readU32(bytes, base + 12)
        if (offStrings >= prop.valueOffset - base) {
            writeU32(bytes, base + 12, offStrings + delta)
        }

        // dtbo 表头 total_size 与该 entry 的 dt_size。
        writeU32(bytes, 4, readU32(bytes, 4) + delta)
        writeU32(bytes, table.entryAt, readU32(bytes, table.entryAt) + delta)
        return null
    }

    /** 遍历 FDT，返回 path -> 属性列表（含属性值在文件中的绝对偏移）。 */
    private fun collectProperties(
        bytes: ByteArray,
        base: Int,
        end: Int,
    ): Map<String, List<EditableProp>> {
        val offStruct = readU32(bytes, base + 8)
        val offStrings = readU32(bytes, base + 12)
        if (offStruct <= 0 || offStrings <= 0) return emptyMap()
        val stringsBase = base + offStrings
        val result = LinkedHashMap<String, MutableList<EditableProp>>()
        val path = ArrayDeque<String>()
        val stack = ArrayDeque<MutableList<EditableProp>>()
        var pos = base + offStruct

        while (pos + 4 <= end) {
            when (val token = readU32(bytes, pos)) {
                FDT_BEGIN_NODE -> {
                    pos += 4
                    var nameEnd = pos
                    while (nameEnd < end && bytes[nameEnd] != 0.toByte()) nameEnd++
                    if (nameEnd >= end) return result
                    val name = String(bytes, pos, nameEnd - pos, Charsets.UTF_8)
                    pos = base + align4(nameEnd + 1 - base)
                    if (name.isNotEmpty()) path.addLast(name)
                    val current = if (path.isEmpty()) "/" else "/" + path.joinToString("/")
                    result[current] = mutableListOf()
                    stack.addLast(result[current]!!)
                }

                FDT_END_NODE -> {
                    pos += 4
                    if (stack.isNotEmpty()) stack.removeLast()
                    if (path.isNotEmpty()) path.removeLast()
                }

                FDT_PROP -> {
                    pos += 4
                    if (pos + 8 > end) return result
                    val length = readU32(bytes, pos)
                    val nameOff = readU32(bytes, pos + 4)
                    pos += 8
                    if (length < 0 || pos + length > end) return result
                    val name = readCString(bytes, stringsBase + nameOff, end)
                    stack.lastOrNull()?.add(EditableProp(name, pos, length))
                    pos = base + align4(pos + length - base)
                }

                FDT_NOP -> pos += 4
                FDT_END -> return result
                else -> return result
            }
        }
        return result
    }

    /** 找 AVB footer（magic `AVBf`），可能不在文件末尾（分区有零填充）。 */
    private fun avbFooterOffset(bytes: ByteArray): Int? {
        if (bytes.size < 64) return null
        var i = bytes.size - 64
        while (i >= 0) {
            if (bytes[i] == 'A'.code.toByte() && bytes[i + 1] == 'V'.code.toByte() &&
                bytes[i + 2] == 'B'.code.toByte() && bytes[i + 3] == 'f'.code.toByte()
            ) {
                return i
            }
            i--
        }
        return null
    }

    /** vbmeta 头的绝对偏移；镜像里没有 AVB 元数据时返回 null。 */
    private fun avbVbmetaOffset(bytes: ByteArray): Int? {
        val footerAt = avbFooterOffset(bytes) ?: return null
        val vbmeta = readU64(bytes, footerAt + 20)
        if (vbmeta <= 0 || vbmeta + 256 > bytes.size) return null
        val vb = vbmeta.toInt()
        if (readU32(bytes, vb) != 0x41564230) return null // "AVB0"
        return vb
    }

    /**
     * 重算 AVB hash 描述符里的摘要（仅算法为 NONE、无签名时可行）。
     *
     * @param imageSize 非 null 表示镜像长度变了，同时改写描述符的 image_size
     *   与 footer 里的原始镜像长度。
     * @return true 表示已更新，false 表示镜像带签名。
     */
    private fun resealAvb(bytes: ByteArray, imageSize: Long?): Boolean? {
        val size = bytes.size
        val footerAt = avbFooterOffset(bytes) ?: return null
        val vbmeta = readU64(bytes, footerAt + 20)
        if (vbmeta <= 0 || vbmeta + 256 > size) return null
        val vb = vbmeta.toInt()
        if (readU32(bytes, vb) != 0x41564230) return null // "AVB0"

        val authBlockSize = readU64(bytes, vb + 12)
        val auxBlockSize = readU64(bytes, vb + 20)
        val algorithm = readU32(bytes, vb + 28)
        if (algorithm != 0) return false // 有签名，无法重签

        val auxStart = (vb + 256 + authBlockSize).toInt()
        val auxEnd = (auxStart + auxBlockSize).toInt().coerceAtMost(size)
        var p = auxStart
        while (p + 16 <= auxEnd) {
            val tag = readU64(bytes, p)
            val numBytes = readU64(bytes, p + 8)
            if (numBytes < 0 || p + 16 + numBytes > auxEnd) break
            if (tag == 2L) { // hash descriptor
                val storedSize = readU64(bytes, p + 16)
                // payload 相对：image_size(8) + alg(32) + 4×u32 + reserved(60) = 116
                val nameLen = readU32(bytes, p + 16 + 40)
                val saltLen = readU32(bytes, p + 16 + 44)
                val digestLen = readU32(bytes, p + 16 + 48)
                val nameAt = p + 16 + 116
                val saltAt = nameAt + nameLen
                val digestAt = saltAt + saltLen
                if (digestLen <= 0 || digestAt + digestLen > size) return null
                val effectiveSize = imageSize ?: storedSize
                if (imageSize != null) {
                    writeU64(bytes, p + 16, imageSize)
                    writeU64(bytes, footerAt + 12, imageSize)
                }
                val salt = bytes.copyOfRange(saltAt, saltAt + saltLen)
                val limit = effectiveSize.coerceIn(0L, size.toLong())
                val digest = MessageDigest.getInstance("SHA-256")
                if (salt.isNotEmpty()) digest.update(salt)
                digest.update(bytes, 0, limit.toInt())
                val computed = digest.digest()
                val copyLen = minOf(computed.size, digestLen)
                System.arraycopy(computed, 0, bytes, digestAt, copyLen)
                return true
            }
            p += 16 + numBytes.toInt()
        }
        return null
    }

    // ---- 基础读写 ----

    private fun readU32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)

    private fun readU64(bytes: ByteArray, offset: Int): Long {
        val high = readU32(bytes, offset).toLong() and 0xFFFFFFFFL
        val low = readU32(bytes, offset + 4).toLong() and 0xFFFFFFFFL
        return (high shl 32) or low
    }

    private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun writeU64(bytes: ByteArray, offset: Int, value: Long) {
        writeU32(bytes, offset, (value ushr 32).toInt())
        writeU32(bytes, offset + 4, value.toInt())
    }

    private fun readCString(bytes: ByteArray, offset: Int, end: Int): String {
        if (offset < 0 || offset >= end) return ""
        var cursor = offset
        while (cursor < end && bytes[cursor] != 0.toByte()) cursor++
        return String(bytes, offset, cursor - offset, Charsets.UTF_8)
    }

    private fun readString(bytes: ByteArray, offset: Int, length: Int): String {
        val safeLength = length.coerceIn(0, bytes.size - offset)
        if (safeLength <= 0) return ""
        val endIndex = (offset until offset + safeLength).firstOrNull { bytes[it] == 0.toByte() }
            ?: offset + safeLength
        return String(bytes, offset, endIndex - offset, Charsets.UTF_8)
    }

    private fun align4(value: Int): Int = (value + 3) and 3.inv()

    /**
     * 把 cmdline 里的面板标识规整成节点名：
     * `qcom,mdss_dsi_o10u_42_02_0a_dsc_vid:` -> `qcom,mdss_dsi_o10u_42_02_0a_dsc_vid`
     */
    fun normalizePanelToken(activePanel: String?): String {
        val raw = activePanel?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        // 活跃面板文本可能被人类化过，取第一段看起来像节点名的内容。
        // cmdline 片段形如 `msm_drm.dsi_display0=qcom,mdss_dsi_..._vid:`，
        // 取等号右侧、去掉结尾冒号才是节点名。
        val candidate = raw.split(' ')
            .firstOrNull { it.contains("mdss_dsi_") || it.contains("dsi_") }
            ?: raw.substringBefore(' ')
        return candidate.substringAfterLast('=').trim().trimEnd(':').trim()
    }

    /** 刷新率/帧率允许的取值范围（Hz）。 */
    const val RATE_MIN = 1
    const val RATE_MAX = 1000

    /** DFPS 档位数量上限，够用且不会把 struct 块撑爆。 */
    const val MAX_DFPS_SLOTS = 16

    fun clockrateLabel(hz: Long): String =
        if (hz <= 0) "未知" else String.format(Locale.US, "%.1f MHz", hz / 1_000_000.0)
}
