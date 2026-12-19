package com.firefly.opendtbo

/**
 * 一次 dtbo 读取的结果：来源节点、常驻运行内存的原始字节与大小。
 * 启动时静默读取后不再落盘，整个应用生命周期内复用这份内存数据。
 */
data class DtboDumpInfo(
    val node: String,
    val bytes: ByteArray,
    val sizeBytes: Long,
)
