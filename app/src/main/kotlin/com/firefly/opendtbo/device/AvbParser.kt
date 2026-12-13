package com.firefly.opendtbo.device

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** AVB 校验结果，供解包页展示。 */
data class AvbInfo(
    /** 镜像里是否存在 AVB footer。 */
    val present: Boolean,
    /** `libavb` 要求的版本，如 `1.0`。 */
    val requiredVersion: String = "",
    /** footer 记录的 AVB 版本。 */
    val footerVersion: String = "",
    /** 被校验的原始镜像大小（不含 AVB 元数据）。 */
    val originalImageSize: Long = 0,
    val vbmetaOffset: Long = 0,
    val vbmetaSize: Long = 0,
    /** 签名算法，如 `ALGORITHM=NONE`。 */
    val algorithm: String = "",
    val hashAlgorithm: String = "",
    val partitionName: String = "",
    /** salt + 镜像算出的摘要，十六进制。 */
    val computedDigest: String = "",
    /** 元数据里保存的摘要，十六进制。 */
    val storedDigest: String = "",
    /** true 通过 / false 不匹配 / null 无法验证。 */
    val verified: Boolean? = null,
    val releaseString: String = "",
    val rollbackIndex: Long = 0,
    val flags: Int = 0,
    val properties: List<Pair<String, String>> = emptyList(),
    val chainPartitions: List<String> = emptyList(),
    /** AVB 解析失败的原因，present=false 时也可能有值。 */
    val error: String? = null,
) {
    val statusText: String
        get() = when {
            !present -> "未找到 AVB 元数据"
            verified == true -> "校验通过"
            verified == false -> "校验不匹配"
            else -> "存在元数据，但无法本地校验"
        }

    val algorithmText: String
        get() = when (algorithm) {
            "NONE", "" -> "ALGORITHM=NONE（未签名）"
            else -> algorithm
        }

    val fingerprint: String?
        get() = properties.firstOrNull { it.first == "com.android.build.dtbo.fingerprint" }?.second
}

/**
 * 读取 Android Verified Boot 元数据：footer → vbmeta 头 → 辅助区描述符。
 *
 * 布局参考 AOSP `avbtool` / `libavb`：footer 在分区末尾 64 字节，vbmeta 头固定
 * 256 字节，描述符从 `vbmeta + 256 + auth_block_size + descriptors_offset` 开始。
 */
object AvbParser {

    private const val FOOTER_SIZE = 64
    private const val VBMETA_HEADER_SIZE = 256

    private const val TAG_PROPERTY = 0L
    private const val TAG_HASHTREE = 1L
    private const val TAG_HASH = 2L
    private const val TAG_KERNEL_CMDLINE = 3L
    private const val TAG_CHAIN_PARTITION = 4L

    fun parse(image: File): AvbInfo {
        if (!image.isFile || image.length() < FOOTER_SIZE) {
            return AvbInfo(present = false, error = "镜像过小，无法读取 AVB footer")
        }
        return try {
            RandomAccessFile(image, "r").use { raf ->
                val size = raf.length()
                val footerAt = findFooter(raf, size)
                    ?: return AvbInfo(present = false, error = "镜像中找不到 AVB footer")
                val footer = read(raf, footerAt, FOOTER_SIZE)
                val buf = ByteBuffer.wrap(footer).order(ByteOrder.BIG_ENDIAN)
                buf.position(4)
                val footerMajor = buf.int
                val footerMinor = buf.int
                val originalSize = buf.long
                val vbmetaOffset = buf.long
                val vbmetaSize = buf.long

                if (vbmetaOffset <= 0 || vbmetaOffset + VBMETA_HEADER_SIZE > size) {
                    return AvbInfo(
                        present = false,
                        footerVersion = "$footerMajor.$footerMinor",
                        error = "footer 指向的 vbmeta 偏移越界",
                    )
                }

                val header = read(raf, vbmetaOffset, VBMETA_HEADER_SIZE)
                if (String(header, 0, 4, Charsets.US_ASCII) != "AVB0") {
                    return AvbInfo(
                        present = false,
                        footerVersion = "$footerMajor.$footerMinor",
                        error = "vbmeta 头 magic 不是 AVB0",
                    )
                }
                // AVB 头是 packed 结构，字段没有对齐填充。
                val h = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
                h.position(4)
                val requiredMajor = h.int
                val requiredMinor = h.int
                h.position(12)
                val authBlockSize = h.long
                val auxBlockSize = h.long
                val algorithmType = h.int
                h.position(96) // descriptors_offset（相对辅助块）
                val descriptorsOffset = h.long
                h.position(104)
                val descriptorsSize = h.long
                h.position(112)
                val rollbackIndex = h.long
                h.position(120)
                val flags = h.int
                val release = String(header, 128, 48, Charsets.UTF_8)
                    .substringBefore('\u0000').trim()

                val auxStart = vbmetaOffset + VBMETA_HEADER_SIZE + authBlockSize
                val aux = readInRange(raf, auxStart, auxBlockSize, descriptorsOffset, descriptorsSize)

                var hashAlgorithm = ""
                var partitionName = ""
                var storedDigest = ""
                var computedDigest = ""
                var imageSizeVerified = 0L
                val properties = mutableListOf<Pair<String, String>>()
                val chains = mutableListOf<String>()

                var pos = 0
                while (pos + 16 <= aux.size) {
                    val ab = ByteBuffer.wrap(aux).order(ByteOrder.BIG_ENDIAN)
                    ab.position(pos)
                    val tag = ab.long
                    val numBytes = ab.long
                    if (numBytes < 0 || pos + 16 + numBytes > aux.size) break
                    val payloadStart = pos + 16
                    val payload = aux.copyOfRange(payloadStart, payloadStart + numBytes.toInt())
                    when (tag) {
                        TAG_PROPERTY -> readProperty(payload)?.let { properties += it }
                        TAG_HASH -> {
                            val parsed = readHashDescriptor(payload)
                            if (parsed != null) {
                                hashAlgorithm = parsed.hashAlgorithm
                                partitionName = parsed.partitionName
                                storedDigest = parsed.digest
                                val salt = hexToBytes(parsed.salt)
                                computedDigest = sha256(salt, image, parsed.imageSize)
                            }
                        }
                        TAG_CHAIN_PARTITION -> {
                            val name = String(payload).substringBefore('\u0000').trim()
                            if (name.isNotEmpty()) chains += name
                        }
                        else -> Unit
                    }
                    pos = payloadStart + numBytes.toInt()
                }

                val verified = when {
                    storedDigest.isEmpty() || computedDigest.isEmpty() -> null
                    else -> storedDigest.equals(computedDigest, ignoreCase = true)
                }

                AvbInfo(
                    present = true,
                    requiredVersion = "$requiredMajor.$requiredMinor",
                    footerVersion = "$footerMajor.$footerMinor",
                    originalImageSize = if (originalSize in 0..size) originalSize else 0,
                    vbmetaOffset = vbmetaOffset,
                    vbmetaSize = vbmetaSize,
                    algorithm = algorithmName(algorithmType),
                    hashAlgorithm = hashAlgorithm,
                    partitionName = partitionName,
                    computedDigest = computedDigest,
                    storedDigest = storedDigest,
                    verified = verified,
                    releaseString = release,
                    rollbackIndex = rollbackIndex,
                    flags = flags,
                    properties = properties,
                    chainPartitions = chains,
                )
            }
        } catch (e: Exception) {
            AvbInfo(present = false, error = e.message ?: "AVB 解析失败")
        }
    }

    private class HashDescriptor(
        val imageSize: Long,
        val hashAlgorithm: String,
        val partitionName: String,
        val salt: String,
        val digest: String,
    )

    private fun readHashDescriptor(payload: ByteArray): HashDescriptor? {
        // payload 已去掉 tag 与 num_bytes_following：image_size 紧接其后。
        if (payload.size < 56) return null
        val b = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val imageSize = b.long
        val algBytes = ByteArray(32)
        b.get(algBytes)
        val hashAlgorithm = String(algBytes, Charsets.UTF_8).substringBefore('\u0000').trim()
        val nameLen = b.int
        val saltLen = b.int
        val digestLen = b.int
        if (nameLen < 0 || saltLen < 0 || digestLen < 0) return null
        // image_size(8) + hash_algorithm(32) + 4 个 u32 + reserved(60) = 116
        val nameAt = 116
        val needed = nameAt + nameLen + saltLen + digestLen
        if (needed > payload.size) return null
        val name = String(payload, nameAt, nameLen, Charsets.UTF_8).trimEnd('\u0000')
        val saltAt = nameAt + nameLen
        val digestAt = saltAt + saltLen
        return HashDescriptor(
            imageSize = imageSize,
            hashAlgorithm = hashAlgorithm,
            partitionName = name,
            salt = toHex(payload, saltAt, saltLen),
            digest = toHex(payload, digestAt, digestLen),
        )
    }

    private fun readProperty(payload: ByteArray): Pair<String, String>? {
        // payload 已去掉 tag 与 num_bytes_following：两个长度字段紧接其后。
        if (payload.size < 16) return null
        val b = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val keyLen = b.long
        val valueLen = b.long
        if (keyLen < 0 || valueLen < 0) return null
        val keyAt = 16
        val valueAt = keyAt + keyLen.toInt()
        if (valueAt + valueLen > payload.size) return null
        val key = String(payload, keyAt, keyLen.toInt(), Charsets.UTF_8).trim('\u0000')
        // 值里可能带前导 \0，按分隔符拆开再取第一个非空段。
        val value = String(payload, valueAt, valueLen.toInt(), Charsets.UTF_8)
            .split('\u0000')
            .firstOrNull { it.isNotBlank() } ?: ""
        return key to value
    }

    private fun readInRange(
        raf: RandomAccessFile,
        auxStart: Long,
        auxSize: Long,
        descriptorsOffset: Long,
        descriptorsSize: Long,
    ): ByteArray {
        val available = (raf.length() - auxStart).coerceAtLeast(0)
        val take = when {
            // 描述符区是辅助块内的偏移，优先按声明的块大小读，越界再退到偏移+长度。
            auxSize in 1..available -> auxSize
            descriptorsOffset >= 0 && descriptorsSize > 0 &&
                descriptorsOffset + descriptorsSize <= available -> descriptorsOffset + descriptorsSize
            else -> available
        }
        return read(raf, auxStart, take.coerceAtMost(1 shl 20).toInt())
    }

    /** 在镜像中倒序查找 AVB footer（分区尾部常有零填充，footer 不在文件末尾）。 */
    private fun findFooter(raf: RandomAccessFile, size: Long): Long? {
        val window = 8L shl 20 // 8 MiB
        val start = (size - window).coerceAtLeast(0)
        val length = (size - start).toInt()
        val tail = read(raf, start, length)
        for (i in tail.size - FOOTER_SIZE downTo 0) {
            if (tail[i] != 'A'.code.toByte()) continue
            if (i + 4 <= tail.size &&
                tail[i] == 'A'.code.toByte() && tail[i + 1] == 'V'.code.toByte() &&
                tail[i + 2] == 'B'.code.toByte() && tail[i + 3] == 'f'.code.toByte()
            ) {
                val candidate = start + i
                if (candidate + FOOTER_SIZE <= size) {
                    val vbmetaOff = ByteBuffer.wrap(tail, i + 20, 8)
                        .order(ByteOrder.BIG_ENDIAN).long
                    val vbmetaSize = ByteBuffer.wrap(tail, i + 28, 8)
                        .order(ByteOrder.BIG_ENDIAN).long
                    if (vbmetaOff > 0 && vbmetaOff + vbmetaSize <= size && vbmetaSize > 0) {
                        return candidate
                    }
                }
            }
        }
        return null
    }

    private fun read(raf: RandomAccessFile, offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        raf.seek(offset)
        raf.readFully(out)
        return out
    }

    private fun sha256(salt: ByteArray, image: File, imageSize: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        if (salt.isNotEmpty()) digest.update(salt)
        val limit = if (imageSize in 1..image.length()) imageSize else image.length()
        RandomAccessFile(image, "r").use { raf ->
            val buffer = ByteArray(1 shl 16)
            var remaining = limit
            while (remaining > 0) {
                val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read <= 0) break
                digest.update(buffer, 0, read)
                remaining -= read
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun algorithmName(type: Int): String = when (type) {
        0 -> "NONE"
        1 -> "SHA256_RSA2048"
        2 -> "SHA256_RSA4096"
        3 -> "SHA256_RSA8192"
        4 -> "SHA512_RSA2048"
        5 -> "SHA512_RSA4096"
        6 -> "SHA512_RSA8192"
        else -> "未知（$type）"
    }

    private fun toHex(bytes: ByteArray, offset: Int, length: Int): String =
        (offset until offset + length)
            .joinToString("") { "%02x".format(bytes[it]) }

    private fun hexToBytes(hex: String): ByteArray {
        if (hex.length % 2 != 0) return ByteArray(0)
        return ByteArray(hex.length / 2) {
            ((hex[it * 2].digitToInt(16) shl 4) or hex[it * 2 + 1].digitToInt(16)).toByte()
        }
    }
}
