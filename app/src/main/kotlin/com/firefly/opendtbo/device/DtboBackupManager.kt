package com.firefly.opendtbo.device

import android.content.Context
import com.firefly.opendtbo.device.DeviceInfoCollector
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一条 DTBO 备份记录。
 * [official] = 原版备份（首次读取分区时自动保存），界面显示绿色「官方」小标。
 */
@Serializable
data class BackupRecord(
    val id: String,
    val name: String,
    val timestamp: Long,
    val changes: String,
    val official: Boolean = false,
    val fileName: String,
    val sizeBytes: Long,
) {
    val timeText: String
        get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestamp))
}

/** 备份列表（持久化到 JSON）。 */
@Serializable
private data class BackupIndex(val records: List<BackupRecord> = emptyList())

/**
 * DTBO 分区备份管理：
 * - 备份镜像存到应用私有目录 backups/
 * - 元数据（名称/时间/改动项目/官方标记）存到 backups/index.json
 * - 首次读取分区时自动创建「官方」原版备份
 */
object DtboBackupManager {
    private const val INDEX_FILE = "index.json"
    private const val OFFICIAL_NAME = "官方原版"
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    /** 进程内互斥：保护 list+save 读-改-写序列与索引原子替换。 */
    private val indexLock = Any()

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "dtbo_backups").apply { mkdirs() }

    private fun indexFile(context: Context): File = File(dir(context), INDEX_FILE)

    /** 读取备份索引。 */
    fun list(context: Context): List<BackupRecord> {
        val file = indexFile(context)
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString<BackupIndex>(file.readText()).records
                .sortedByDescending { it.timestamp }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 原子写索引：先写同目录临时文件再 rename，写失败向上抛不让 backup 误报成功。 */
    private fun save(context: Context, records: List<BackupRecord>) {
        val target = indexFile(context)
        val tmp = File(target.parentFile, "$INDEX_FILE.tmp")
        tmp.writeText(json.encodeToString(BackupIndex(records)))
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IllegalStateException("备份索引保存失败")
        }
    }

    /** 是否已存在官方备份。 */
    fun hasOfficial(context: Context): Boolean = list(context).any { it.official }

    /**
     * 备份当前分区。必须在 IO 线程调用。
     * @param name 备份名称；官方备份传 [OFFICIAL_NAME] 且 official=true。
     * @param changes 当时的改动项目描述。
     */
    fun backup(
        context: Context,
        name: String,
        changes: String,
        official: Boolean = false,
    ): Result<BackupRecord> {
        var target: File? = null
        return try {
            val d = dir(context)
            val id = "bk_${System.currentTimeMillis()}_${(0..999).random()}"
            val fileName = "$id.img"
            val backupFile = File(d, fileName)
            target = backupFile
            // 复用 dumpDtbo：root dd 到中转再流式拷到应用私有目录。
            DeviceInfoCollector.dumpDtbo(backupFile)
            if (!backupFile.exists() || backupFile.length() == 0L) {
                throw IllegalStateException("备份镜像为空")
            }
            val record = BackupRecord(
                id = id,
                name = name.ifBlank { "未命名备份" },
                timestamp = System.currentTimeMillis(),
                changes = changes.ifBlank { "无" },
                official = official,
                fileName = fileName,
                sizeBytes = backupFile.length(),
            )
            synchronized(indexLock) {
                save(context, list(context) + record)
            }
            Result.success(record)
        } catch (e: Exception) {
            runCatching { target?.delete() }
            Result.failure(e)
        }
    }

    /** 首次读取分区时自动创建官方备份（若尚无）。必须在 IO 线程调用。 */
    fun ensureOfficial(context: Context): Result<BackupRecord>? {
        if (hasOfficial(context)) return null
        return backup(context, OFFICIAL_NAME, "原厂未修改镜像", official = true)
    }

    /** 备份镜像文件。 */
    fun file(context: Context, record: BackupRecord): File = File(dir(context), record.fileName)
}
