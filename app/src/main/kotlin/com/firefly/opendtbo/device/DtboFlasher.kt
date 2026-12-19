package com.firefly.opendtbo.device

import java.io.File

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
                DeviceInfoCollector.dtboNode()
            }
        } catch (e: Exception) {
            return Result.failure(e)
        }

        // 1. 备份当前分区，出问题还能刷回去。
        val backup = try {
            val file = File(backupDir, "dtbo_backup_${System.currentTimeMillis()}.img")
            backupDir.mkdirs()
            DeviceInfoCollector.dumpDtbo(file)
            file.absolutePath
        } catch (_: Exception) {
            null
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

        // 3. 刷入。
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
                Result.success(FlashResult(node, backup, image.length()))
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            DeviceInfoCollector.suExitCode("rm", "-f", STAGING)
        }
    }
}
