package com.firefly.opendtbo.device

import java.io.File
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
            verified == true -> if (algorithm == "NONE" || algorithm.isEmpty()) {
                "摘要校验通过（仅摘要校验，vbmeta 未签名）"
            } else {
                "摘要校验通过（仅摘要校验，未验证公钥签名）"
            }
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
            parseBytes(image.readBytes())
        } catch (e: Exception) {
            AvbInfo(present = false, error = e.message ?: "AVB 解析失败")
        }
    }

    /** 从运行内存中的 dtbo 字节读取 AVB 元数据，不落盘。 */
    fun parseBytes(bytes: ByteArray): AvbInfo {
        if (bytes.size < FOOTER_SIZE) {
            return AvbInfo(present = false, error = "镜像过小，无法读取 AVB footer")
        }
        return try {
            val size = bytes.size.toLong()
            val footerAt = findFooter(bytes, size)
                ?: return AvbInfo(present = false, error = "镜像中找不到 AVB footer")
            val buf = ByteBuffer.wrap(bytes, footerAt.toInt(), FOOTER_SIZE).order(ByteOrder.BIG_ENDIAN)
            buf.position(footerAt.toInt() + 4)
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

            val vb = vbmetaOffset.toInt()
            if (String(bytes, vb, 4, Charsets.US_ASCII) != "AVB0") {
                return AvbInfo(
                    present = false,
                    footerVersion = "$footerMajor.$footerMinor",
                    error = "vbmeta 头 magic 不是 AVB0",
                )
            }
            // AVB 头是 packed 结构，字段没有对齐填充。
            val h = ByteBuffer.wrap(bytes, vb, VBMETA_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
            h.position(vb + 4)
            val requiredMajor = h.int
            val requiredMinor = h.int
            h.position(vb + 12)
            val authBlockSize = h.long
            val auxBlockSize = h.long
            val algorithmType = h.int
            h.position(vb + 96) // descriptors_offset（相对辅助块）
            val descriptorsOffset = h.long
            h.position(vb + 104)
            val descriptorsSize = h.long
            h.position(vb + 112)
            val rollbackIndex = h.long
            h.position(vb + 120)
            val flags = h.int
            val release = String(bytes, vb + 128, 48, Charsets.UTF_8)
                .substringBefore('\u0000').trim()

            val auxStart = vbmetaOffset + VBMETA_HEADER_SIZE + authBlockSize + descriptorsOffset
            val aux = readInRange(bytes, auxStart, auxBlockSize - descriptorsOffset, descriptorsSize)

            var hashAlgorithm = ""
            var partitionName = ""
            var storedDigest = ""
            var computedDigest = ""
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
                            computedDigest = computeDigest(parsed.hashAlgorithm, salt, bytes, parsed.imageSize)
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
        bytes: ByteArray,
        auxStart: Long,
        auxSize: Long,
        descriptorsSize: Long,
    ): ByteArray {
        val available = (bytes.size - auxStart).coerceAtLeast(0)
        val take = when {
            descriptorsSize in 1..available -> descriptorsSize
            auxSize in 1..available -> auxSize
            else -> available
        }
        return bytes.copyOfRange(auxStart.toInt(), (auxStart + take.coerceAtMost(1 shl 20)).toInt())
    }

    /**
     * 在整个镜像中倒序查找 AVB footer（分区尾部常有零填充，footer 可能远在文件末尾之前）。
     * 优先取最后一个指向合法 AVB0 vbmeta 头的 footer。
     */
    private fun findFooter(bytes: ByteArray, size: Long): Long? {
        for (i in bytes.size - FOOTER_SIZE downTo 0) {
            if (bytes[i] != 'A'.code.toByte()) continue
            if (bytes[i + 1] == 'V'.code.toByte() &&
                bytes[i + 2] == 'B'.code.toByte() && bytes[i + 3] == 'f'.code.toByte()
            ) {
                if (i + FOOTER_SIZE > size) continue
                val vbmetaOff = ByteBuffer.wrap(bytes, i + 20, 8)
                    .order(ByteOrder.BIG_ENDIAN).long
                val vbmetaSize = ByteBuffer.wrap(bytes, i + 28, 8)
                    .order(ByteOrder.BIG_ENDIAN).long
                if (vbmetaOff > 0 && vbmetaOff + VBMETA_HEADER_SIZE <= size &&
                    vbmetaSize > 0 && vbmetaOff + vbmetaSize <= size &&
                    String(bytes, vbmetaOff.toInt(), 4, Charsets.US_ASCII) == "AVB0"
                ) {
                    return i.toLong()
                }
            }
        }
        return null
    }

    /** 按 hash descriptor 声明的算法计算 salt + 镜像摘要；仅支持 SHA-256/SHA-512。 */
    private fun computeDigest(
        algorithm: String,
        salt: ByteArray,
        bytes: ByteArray,
        imageSize: Long,
    ): String {
        val alg = when (algorithm.uppercase()) {
            "SHA256", "SHA-256", "" -> "SHA-256"
            "SHA512", "SHA-512" -> "SHA-512"
            else -> throw IllegalArgumentException("不支持的 AVB 摘要算法：$algorithm")
        }
        val digest = MessageDigest.getInstance(alg)
        if (salt.isNotEmpty()) digest.update(salt)
        val limit = if (imageSize in 1..bytes.size) imageSize.toInt() else bytes.size
        digest.update(bytes, 0, limit)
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
