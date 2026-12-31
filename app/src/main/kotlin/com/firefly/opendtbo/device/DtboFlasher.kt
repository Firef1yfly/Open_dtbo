package com.firefly.opendtbo.device

import java.io.File
import java.security.MessageDigest

/** 刷入结果。 */
data class FlashResult(
    val node: String,
    val backup: String?,
    val bytesWritten: Long,
)

/**
 * 把打包好的 dtbo 镜像写回分区。
 *
 * 走 root：先把镜像拷到 `/data/local/tmp`（root 可读、dd 可写），
 * 刷入前先把当前分区备份到应用私有目录，刷入后回读大小做基本核对。
 */
object DtboFlasher {

    private const val STAGING = "/data/local/tmp/dtbo_flash.img"

    /**
     * @param image 待刷入的镜像。
     * @param backupDir 备份目录，用于保存刷入前的分区内容。
     * @param slot 目标槽位 "a" / "b"；null 表示自动用当前槽。
     */
    fun flash(image: File, backupDir: File, slot: String? = null): Result<FlashResult> {
        if (!image.isFile || image.length() == 0L) {
            return Result.failure(IllegalArgumentException("待刷入的镜像不存在或为空"))
        }
        val node = try {
            if (slot == "a" || slot == "b") {
                "/dev/block/by-name/dtbo_$slot"
            } else {
                DeviceInfoCollector.requireDtboNode()
            }
        } catch (e: Exception) {
            return Result.failure(e)
        }
        if (DeviceInfoCollector.suExit("test", "-b", node) != 0) {
            return Result.failure(IllegalStateException("目标分区 $node 不存在"))
        }

        // 1. 备份本次实际目标分区（不能备份“当前探测槽”否则刷 B 槽时回滚拿错镜像）。
        val backupFile = File(backupDir, "dtbo_backup_${System.currentTimeMillis()}.img")
        val backupPath = try {
            backupDir.mkdirs()
            DeviceInfoCollector.dumpDtbo(backupFile, node)
            backupFile.absolutePath
        } catch (e: Exception) {
            backupFile.delete()
            return Result.failure(IllegalStateException("刷入前备份失败，已中止：${e.message}", e))
        }

        // 2. 把镜像放到 root 可读的位置。
        val staged = try {
            val proc = ProcessBuilder("su", "-c", "cat > $STAGING").start()
            proc.outputStream.use { out -> image.inputStream().use { it.copyTo(out) } }
            val code = proc.waitFor()
            if (code != 0 || DeviceInfoCollector.suExitTest("test", "-s", STAGING) != 0) {
                return Result.failure(IllegalStateException("写入暂存文件失败（exit $code）"))
            }
            true
        } catch (e: Exception) {
            return Result.failure(e)
        }

        if (!staged) return Result.failure(IllegalStateException("暂存失败"))

        // 3. 刷入并回读核对 SHA-256，确认目标分区内容与镜像完全一致。
        val expectedHash = sha256(image)
        return try {
            val code = DeviceInfoCollector.suExitCode(
                "dd",
                "if=$STAGING",
                "of=$node",
                "bs=4096",
                "count=${(image.length() + 4095) / 4096}",
            )
            if (code != 0) {
                Result.failure(IllegalStateException("dd 写入失败（exit $code）"))
            } else {
                // 用 root 直接对目标分区计算 SHA-256；单项读+哈希带超时保护。
                val actualHash = DeviceInfoCollector.suDetailed(
                    "dd", "if=$node", "bs=4096", "count=${(image.length() + 4095) / 4096}",
                    "|", "sha256sum",
                    timeoutMs = 120_000L,
                ).output.substringBeforeWhitespace()
                if (actualHash.equals(expectedHash, ignoreCase = true)) {
                    Result.success(FlashResult(node, backupPath, image.length()))
                } else {
                    Result.failure(IllegalStateException("刷入后回读校验不一致：期望 $expectedHash，实际 ${actualHash.ifEmpty { "未知"} }；请立即使用备份恢复"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            DeviceInfoCollector.suExitCode("rm", "-f", STAGING)
        }
    }

    private fun String.substringBeforeWhitespace(): String =
        trim().takeWhile { !it.isWhitespace() }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").let { md ->
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
}
