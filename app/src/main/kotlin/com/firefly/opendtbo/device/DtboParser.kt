package com.firefly.opendtbo.device

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/** One property inside a flattened device tree node. */
data class FdtProperty(val name: String, val value: String)

/** One flattened device tree node, path like `/fragment@0/__overlay__`. */
data class FdtNode(val path: String, val properties: List<FdtProperty>)

/** One overlay entry of the dtbo table. */
data class DtboOverlay(
    val index: Int,
    val id: Int,
    val rev: Int,
    val offset: Long,
    val size: Int,
    val nodes: List<FdtNode>,
    /** Path of the unpacked `.dtb` written next to the dump, or null if not written. */
    val extractedFile: String?,
) {
    val nodeCount: Int get() = nodes.size
    val propertyCount: Int get() = nodes.sumOf { it.properties.size }
    val idText: String get() = "0x%08x".format(id)

    /** Short label for dropdowns: `#0 · 0x1234abcd`. */
    val label: String get() = "#$index · $idText"
}

/** Parsed dtbo image: table header plus every overlay it contains. */
data class DtboTable(
    val magic: Int,
    val totalSize: Long,
    val headerSize: Int,
    val entrySize: Int,
    val entryCount: Int,
    val pageSize: Int,
    val version: Int,
    val overlays: List<DtboOverlay>,
) {
    val magicText: String get() = "0x%08x".format(magic)
    val nodeCount: Int get() = overlays.sumOf { it.nodeCount }
}

/**
 * Minimal dtbo reader: Android `dt_table_header` plus the flattened device
 * trees it points at (same binary layout as a `.dtb`).
 *
 * Format reference: AOSP `libufdt` / `mkdtboimg.py`. The table is big-endian.
 * Parsing works on one shared buffer with explicit offsets so a 24 MB image is
 * never copied per overlay.
 */
object DtboParser {

    private const val DT_TABLE_MAGIC = 0xd7b7ab1e.toInt()
    private const val FDT_MAGIC = 0xd00dfeed.toInt()

    private const val FDT_BEGIN_NODE = 1
    private const val FDT_END_NODE = 2
    private const val FDT_PROP = 3
    private const val FDT_NOP = 4
    private const val FDT_END = 9

    /**
     * 仅解析表头 + 全部 overlay 条目（不展开 FDT 节点树），供启动时静默读取使用。
     * 像小米 13 Ultra 这类 57 overlay / 7 万节点 / 37 万属性的镜像，全量展开会
     * 在 Dalvik 堆上生成数十万字符串对象并触发 OOM 闪退；首页只需表项概要，
     * 因此启动路径只调用本方法。
     */
    fun parseHeader(bytes: ByteArray): DtboTable {
        if (bytes.size < 32) throw IllegalArgumentException("文件过小，不是 dtbo 镜像")
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = buf.int
        if (magic != DT_TABLE_MAGIC) {
            throw IllegalArgumentException("dtbo 表头 magic 不匹配：0x%08x".format(magic))
        }
        val totalSize = buf.int.toUInt().toLong()
        if (totalSize <= 0) throw IllegalArgumentException("dtbo 表头 total_size 异常：$totalSize")
        val headerSize = buf.int
        val entrySize = buf.int
        val entryCount = buf.int
        val entriesOffset = buf.int
        val pageSize = buf.int
        val version = buf.int
        if (entryCount !in 0..4096 || entriesOffset < 0 || entriesOffset >= bytes.size) {
            throw IllegalArgumentException("dtbo 表头字段异常（entryCount=$entryCount）")
        }
        if (totalSize > bytes.size.toLong()) {
            throw IllegalArgumentException(
                "dtbo 镜像不完整：表头声明 %d 字节，实际只有 %d 字节".format(totalSize, bytes.size),
            )
        }
        val declaredTotal = totalSize.coerceAtMost(bytes.size.toLong())
        val stride = if (entrySize >= 32) entrySize.coerceAtMost(256) else 32
        val overlays = (0 until entryCount).map { index ->
            val base = entriesOffset.toLong() + index.toLong() * stride
            if (base < 0 || base + 16 > bytes.size) {
                throw IllegalArgumentException("dtbo 条目越界")
            }
            buf.position(base.toInt())
            val dtSize = buf.int
            val dtOffset = buf.int.toUInt().toLong()
            val id = buf.int
            val rev = buf.int
            val dtLength = dtSize.toUInt().toLong()
            if (dtOffset < 0 || dtLength <= 0 || dtOffset + dtLength > declaredTotal) {
                throw IllegalArgumentException(
                    "dtbo overlay $index 越界（offset=$dtOffset, size=$dtLength, total=$declaredTotal）",
                )
            }
            DtboOverlay(
                index = index,
                id = id,
                rev = rev,
                offset = dtOffset,
                size = dtSize,
                nodes = emptyList(),
                extractedFile = null,
            )
        }
        return DtboTable(
            magic = magic,
            totalSize = totalSize,
            headerSize = headerSize,
            entrySize = entrySize,
            entryCount = entryCount,
            pageSize = pageSize,
            version = version,
            overlays = overlays,
        )
    }

    /**
     * Parses [image]. When [extractDir] is given, every overlay is also written
     * out as `<extractDir>/overlay_<index>.dtb`.
     *
     * Throws [IllegalArgumentException] when the file is not a dtbo image.
     */
    fun parse(image: File, extractDir: File? = null): DtboTable =
        parseBytes(image.readBytes(), extractDir)

    /**
     * 解析常驻运行内存的 dtbo 原始字节（启动时静默读取使用）。
     * [extractDir] 给定时仍会把每个 overlay 解出为 `.dtb` 落盘。
     */
    fun parseBytes(bytes: ByteArray, extractDir: File? = null): DtboTable {
        if (bytes.size < 32) throw IllegalArgumentException("文件过小，不是 dtbo 镜像")
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = buf.int
        if (magic != DT_TABLE_MAGIC) {
            throw IllegalArgumentException("dtbo 表头 magic 不匹配：0x%08x".format(magic))
        }
        val totalSize = buf.int.toUInt().toLong()
        if (totalSize <= 0) {
            throw IllegalArgumentException("dtbo 表头 total_size 异常：$totalSize")
        }
        val headerSize = buf.int
        val entrySize = buf.int
        val entryCount = buf.int
        val entriesOffset = buf.int
        val pageSize = buf.int
        val version = buf.int

        if (entryCount !in 0..4096 || entriesOffset < 0 || entriesOffset >= bytes.size) {
            throw IllegalArgumentException("dtbo 表头字段异常（entryCount=$entryCount）")
        }
        if (totalSize > bytes.size.toLong()) {
            throw IllegalArgumentException(
                "dtbo 镜像不完整：表头声明 %d 字节，实际只有 %d 字节".format(totalSize, bytes.size),
            )
        }

        val declaredTotal = totalSize.coerceAtMost(bytes.size.toLong())
        extractDir?.mkdirs()
        // dt_entry_size may be 32 or 48; never step below the 16 known bytes.
        val stride = if (entrySize >= 32) entrySize else 32
        val overlays = (0 until entryCount).map { index ->
            val base = entriesOffset + index * stride
            if (base + 16 > bytes.size) throw IllegalArgumentException("dtbo 条目越界")
            buf.position(base)
            val dtSize = buf.int
            val dtOffset = buf.int.toUInt().toLong()
            val id = buf.int
            val rev = buf.int

            // 严格校验 overlay 区间：越界/负长/零长均视为损坏镜像，不静默截断继续解析。
            val dtLength = dtSize.toUInt().toLong()
            if (dtOffset < 0 || dtLength <= 0 || dtOffset + dtLength > declaredTotal) {
                throw IllegalArgumentException(
                    "dtbo overlay $index 越界（offset=$dtOffset, size=$dtLength, total=$declaredTotal）",
                )
            }
            val start = dtOffset.toInt()
            val length = dtLength.toInt()
            val nodes = parseFdt(bytes, start, length)

            val extracted = if (extractDir != null && length > 0) {
                val out = File(extractDir, "overlay_$index.dtb")
                out.writeBytes(bytes.copyOfRange(start, start + length))
                out.absolutePath
            } else {
                null
            }

            DtboOverlay(
                index = index,
                id = id,
                rev = rev,
                offset = dtOffset,
                size = dtSize,
                nodes = nodes,
                extractedFile = extracted,
            )
        }

        return DtboTable(
            magic = magic,
            totalSize = totalSize,
            headerSize = headerSize,
            entrySize = entrySize,
            entryCount = entryCount,
            pageSize = pageSize,
            version = version,
            overlays = overlays,
        )
    }

    /** Parses a flattened device tree blob at [base]..[base]+[length]. */
    private fun parseFdt(bytes: ByteArray, base: Int, length: Int): List<FdtNode> {
        if (length < 40) return emptyList()
        var pos = base
        val end = base + length
        fun intAt(offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)

        if (intAt(base) != FDT_MAGIC) return emptyList()
        val offStruct = intAt(base + 8)
        val offStrings = intAt(base + 12)
        if (offStruct <= 0 || base + offStruct >= end) return emptyList()
        if (offStrings < 0 || base + offStrings >= end) return emptyList()
        val stringsBase = base + offStrings

        fun cString(offset: Int): String {
            if (offset < stringsBase || offset >= end) return ""
            var cursor = offset
            while (cursor < end && bytes[cursor] != 0.toByte()) cursor++
            return String(bytes, offset, cursor - offset, Charsets.UTF_8)
        }

        val nodes = mutableListOf<FdtNode>()
        val path = ArrayDeque<String>()
        // One property list per open node, so a parent keeps its own properties
        // after its children are closed.
        val propsStack = ArrayDeque<MutableList<FdtProperty>>()
        var currentPath = "/"
        pos = base + offStruct

        while (pos + 4 <= end) {
            val token = intAt(pos)
            pos += 4
            when (token) {
                FDT_BEGIN_NODE -> {
                    var nameEnd = pos
                    while (nameEnd < end && bytes[nameEnd] != 0.toByte()) nameEnd++
                    if (nameEnd >= end) return nodes
                    val name = String(bytes, pos, nameEnd - pos, Charsets.UTF_8)
                    // Struct offsets are relative to the FDT header, not to pos.
                    pos = base + align4(nameEnd + 1 - base)
                    if (name.isNotEmpty()) path.addLast(name)
                    currentPath = if (path.isEmpty()) "/" else "/" + path.joinToString("/")
                    propsStack.addLast(mutableListOf())
                }
                FDT_END_NODE -> {
                    val own = propsStack.removeLastOrNull() ?: mutableListOf()
                    nodes += FdtNode(currentPath, own.toList())
                    if (path.isNotEmpty()) path.removeLast()
                    currentPath = if (path.isEmpty()) "/" else "/" + path.joinToString("/")
                }
                FDT_PROP -> {
                    if (pos + 8 > end) return nodes
                    val len = intAt(pos)
                    val nameOff = intAt(pos + 4)
                    pos += 8
                    if (len < 0 || pos + len > end) return nodes
                    val name = cString(stringsBase + nameOff)
                    val value = formatValue(bytes, pos, len, limitHigh = end)
                    // Struct offsets are relative to the FDT header, not to pos.
                    pos = base + align4(pos + len - base)
                    if (name.isNotEmpty()) propsStack.lastOrNull()?.add(FdtProperty(name, value))
                }
                FDT_NOP -> Unit
                FDT_END -> return nodes
                else -> return nodes
            }
        }
        return nodes
    }

    private fun align4(value: Int): Int = (value + 3) and 3.inv()

    /**
     * Renders a property value: printable text stays text, aligned cells become
     * a u32 list, anything else falls back to hex bytes.
     */
    private fun formatValue(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        limitHigh: Int,
    ): String {
        if (length <= 0) return "（空）"
        val safeLength = minOf(length, limitHigh - offset)
        if (safeLength <= 0) return "（越界）"

        var printableEnd = -1
        var printable = true
        for (i in 0 until safeLength) {
            val b = bytes[offset + i].toInt() and 0xff
            if (b == 0) {
                if (printableEnd < 0) printableEnd = i
            } else if (b < 0x20 || b > 0x7e) {
                printable = false
                break
            }
        }
        if (printable && safeLength > 0) {
            val end = if (printableEnd >= 0) printableEnd else safeLength
            val text = String(bytes, offset, end, Charsets.UTF_8)
            if (text.isNotEmpty()) return text
            return "（空）"
        }

        if (safeLength % 4 == 0 && safeLength <= 64) {
            val cells = (0 until safeLength / 4).map { cell ->
                val p = offset + cell * 4
                "0x%08x".format(
                    ((bytes[p].toInt() and 0xff) shl 24) or
                        ((bytes[p + 1].toInt() and 0xff) shl 16) or
                        ((bytes[p + 2].toInt() and 0xff) shl 8) or
                        (bytes[p + 3].toInt() and 0xff),
                )
            }
            return cells.joinToString(" ")
        }

        val shown = minOf(safeLength, 48)
        val hex = (0 until shown).joinToString(" ") {
            String.format(Locale.US, "%02x", bytes[offset + it])
        }
        return hex + if (safeLength > shown) " …" else ""
    }
}
