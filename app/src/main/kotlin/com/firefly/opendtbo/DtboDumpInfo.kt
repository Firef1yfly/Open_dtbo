package com.firefly.opendtbo

/**
 * 一次 dtbo 读取的结果：来源节点、落盘位置与大小。
 *
 * 放在独立文件里，避免被页面文件的移动/删除连带影响。
 */
data class DtboDumpInfo(
    val node: String,
    val file: String,
    val sizeBytes: Long,
)
