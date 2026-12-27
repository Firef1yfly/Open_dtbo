package com.firefly.opendtbo.device

import android.content.Context
import java.io.File

/** 流程终态：成功 / 步骤失败 / 硬中止。 */
enum class FlowTerminalStatus { SUCCESS, FAILED, ABORTED }

/** 一条 [STEP i/N] 日志事件（START / OK / FAILED）。 */
data class FlowStepEvent(
    val index: Int,
    val total: Int,
    val label: String,
    val status: String,
    val reason: String? = null,
)

/** 一条 [VERIFY] 校验结果日志。 */
data class FlowVerifyResult(
    val type: String,
    val passed: Boolean,
    val expect: String,
    val actual: String,
)

/** 从 root 侧脚本日志解析出的流程进度，供 UI 展示与断点续读。 */
data class FlowProgress(
    val totalSteps: Int = 0,
    val stepEvents: List<FlowStepEvent> = emptyList(),
    val verifyResults: List<FlowVerifyResult> = emptyList(),
    val needsUnlock: Boolean = false,
    val terminal: FlowTerminalStatus? = null,
    val terminalReason: String? = null,
    val abortReason: String? = null,
    val profileId: String? = null,
    /** pre 段（到 killProcess 为止）已完成：日志出现 [FLOW] PRE_DONE。 */
    val preDone: Boolean = false,
) {
    val lastEvent: FlowStepEvent? get() = stepEvents.lastOrNull()
    val failedStep: FlowStepEvent? get() = stepEvents.lastOrNull { it.status == "FAILED" }

    /** 当前（或最后失败）的步骤序号；未开始为 0。 */
    val displayStepIndex: Int get() = failedStep?.index ?: lastEvent?.index ?: 0

    /** 当前（或最后失败）的步骤名。 */
    val displayStepLabel: String? get() = failedStep?.label ?: lastEvent?.label

    val completedSteps: Int get() = stepEvents.count { it.status == "OK" }
    val running: Boolean get() = terminal == null
}

/**
 * 解析 root 侧脚本日志。纯函数，支持 App 进程被杀后重启从日志中间状态恢复：
 * 只要日志里有 START / STEP / NEED_UNLOCK / VERIFY / 终态标记即可重建进度。
 */
object LiveOcFlowLogParser {
    private val STEP = Regex(
        """\[STEP (\d+)/(\d+)\]\s+(.+?)\s+(START|OK|FAILED)(?:\s+reason=(.*))?$""",
    )
    private val VERIFY = Regex(
        """\[VERIFY\]\s+(\S+)\s+(PASS|FAIL)\s+expect=(.*?)\s+actual=(.*)$""",
    )
    private val FLOW_START = Regex("""\[FLOW\] START id=(\S+)\s+steps=(\d+)""")
    private val FLOW_FAILED = Regex("""\[FLOW\] FAILED(?:\s+reason=(.*))?$""")
    private val FLOW_ABORT = Regex("""\[ABORT\] reason=(.*)$""")
    private val FLOW_PRE_DONE = Regex("""\[FLOW\] PRE_DONE""")

    fun parse(log: String, expectedTotalSteps: Int = 0): FlowProgress {
        val events = mutableListOf<FlowStepEvent>()
        val verifies = mutableListOf<FlowVerifyResult>()
        var total = expectedTotalSteps
        var needsUnlock = false
        var terminal: FlowTerminalStatus? = null
        var terminalReason: String? = null
        var abortReason: String? = null
        var profileId: String? = null
        var preDone = false

        for (rawLine in log.lineSequence()) {
            val line = rawLine.trimEnd()
            if (line.isBlank()) continue

            val stepMatch = STEP.find(line)
            if (stepMatch != null) {
                val idx = stepMatch.groupValues[1].toIntOrNull() ?: continue
                val tot = stepMatch.groupValues[2].toIntOrNull() ?: total
                if (tot > 0) total = tot
                val status = stepMatch.groupValues[4]
                val reason = stepMatch.groupValues[5].takeIf { it.isNotEmpty() }
                events += FlowStepEvent(idx, tot, stepMatch.groupValues[3].trim(), status, reason)
                if (status == "OK") needsUnlock = false
                continue
            }
            val verifyMatch = VERIFY.find(line)
            if (verifyMatch != null) {
                verifies += FlowVerifyResult(
                    type = verifyMatch.groupValues[1],
                    passed = verifyMatch.groupValues[2] == "PASS",
                    expect = verifyMatch.groupValues[3],
                    actual = verifyMatch.groupValues[4],
                )
                continue
            }
            val abortMatch = FLOW_ABORT.find(line)
            if (abortMatch != null) {
                abortReason = abortMatch.groupValues[1]
                terminal = FlowTerminalStatus.ABORTED
                terminalReason = abortReason
                needsUnlock = false
                continue
            }
            val startMatch = FLOW_START.find(line)
            if (startMatch != null) {
                profileId = startMatch.groupValues[1]
                startMatch.groupValues[2].toIntOrNull()?.takeIf { it > 0 }?.let {
                    if (total <= 0) total = it
                }
                continue
            }
            val failedMatch = FLOW_FAILED.find(line)
            if (failedMatch != null) {
                if (terminal == null) {
                    terminal = FlowTerminalStatus.FAILED
                    terminalReason = failedMatch.groupValues[1].takeIf { it.isNotEmpty() }
                }
                needsUnlock = false
                continue
            }
            if (line.contains("[FLOW] SUCCESS")) {
                if (terminal == null) terminal = FlowTerminalStatus.SUCCESS
                needsUnlock = false
                continue
            }
            if (line.contains("[NEED_UNLOCK]")) {
                needsUnlock = true
                continue
            }
            if (line.contains("[UNLOCKED]")) {
                needsUnlock = false
            }
            if (FLOW_PRE_DONE.containsMatchIn(line)) {
                preDone = true
            }
        }
        return FlowProgress(
            totalSteps = total,
            stepEvents = events,
            verifyResults = verifies,
            needsUnlock = needsUnlock,
            terminal = terminal,
            terminalReason = terminalReason,
            abortReason = abortReason,
            profileId = profileId,
            preDone = preDone,
        )
    }
}

/**
 * 流程的 App 侧运行态持久化与 root 侧启动/日志读取。
 * 进程被用户态重启杀死后，重开 App 读取 Prefs 中的 active 状态并继续读日志。
 */
object LiveOcFlowRunner {
    /** 流程阶段：full=单脚本；pre=pre 段执行中；pre_done=pre 段完成、等软重启；post=post 段执行中。 */
    const val PHASE_PRE_DONE = "pre_done"

    private const val PREFS = "live_oc_flow_state"
    private const val KEY_ACTIVE = "active"
    private const val KEY_ENTRY_ID = "entry_id"
    private const val KEY_PROFILE_ID = "profile_id"
    private const val KEY_TITLE = "title"
    private const val KEY_TOTAL_STEPS = "total_steps"
    private const val KEY_STARTED_AT = "started_at"
    private const val KEY_MODULE_NAME = "module_name"
    private const val KEY_PHASE = "phase"
    private const val KEY_PRE_PIDS = "pre_pids"
    private const val KEY_POST_LAUNCHED = "post_launched"

    data class State(
        val active: Boolean = false,
        val entryId: String = "",
        val profileId: String = "",
        val title: String = "",
        val totalSteps: Int = 0,
        val startedAt: Long = 0L,
        val moduleName: String = "",
        /** full=单脚本；pre=仅 pre 段；pre_done=pre 段完成待软重启；post=post 段进行中。 */
        val phase: String = LiveOcFlowScript.SEGMENT_FULL,
        /** pre 段启动前观察进程的 PID 快照，用于检测用户态软重启是否完成。 */
        val prePids: String = "",
        val postLaunched: Boolean = false,
    )

    fun loadState(context: Context): State? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
        if (startedAt <= 0L) return null
        return State(
            active = prefs.getBoolean(KEY_ACTIVE, false),
            entryId = prefs.getString(KEY_ENTRY_ID, "").orEmpty(),
            profileId = prefs.getString(KEY_PROFILE_ID, "").orEmpty(),
            title = prefs.getString(KEY_TITLE, "").orEmpty(),
            totalSteps = prefs.getInt(KEY_TOTAL_STEPS, 0),
            startedAt = startedAt,
            moduleName = prefs.getString(KEY_MODULE_NAME, "").orEmpty(),
            phase = prefs.getString(KEY_PHASE, LiveOcFlowScript.SEGMENT_FULL).orEmpty()
                .ifBlank { LiveOcFlowScript.SEGMENT_FULL },
            prePids = prefs.getString(KEY_PRE_PIDS, "").orEmpty(),
            postLaunched = prefs.getBoolean(KEY_POST_LAUNCHED, false),
        )
    }

    fun saveState(context: Context, state: State) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ACTIVE, state.active)
            .putString(KEY_ENTRY_ID, state.entryId)
            .putString(KEY_PROFILE_ID, state.profileId)
            .putString(KEY_TITLE, state.title)
            .putInt(KEY_TOTAL_STEPS, state.totalSteps)
            .putLong(KEY_STARTED_AT, state.startedAt)
            .putString(KEY_MODULE_NAME, state.moduleName)
            .putString(KEY_PHASE, state.phase)
            .putString(KEY_PRE_PIDS, state.prePids)
            .putBoolean(KEY_POST_LAUNCHED, state.postLaunched)
            .apply()
    }

    fun clearState(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** 把脚本写入 App 缓存目录并以 root 复制到 /data/local/tmp/opendtbo_oc_flow.sh（0755）。 */
    fun stageScript(context: Context, script: String): Result<Unit> = runCatching {
        val local = File(context.cacheDir, "opendtbo_oc_flow.sh")
        local.writeText(script)
        val localPath = local.absolutePath.replace("'", "'\\''")
        val result = DeviceInfoCollector.suDetailed(
            "cp", "'$localPath'", LiveOcFlowScript.SCRIPT_PATH, "&&",
            "chmod", "0755", LiveOcFlowScript.SCRIPT_PATH,
        )
        if (!result.succeeded) {
            throw IllegalStateException(
                "写入流程脚本失败（exit ${result.exitCode}）：${result.output.trim().takeLast(300)}",
            )
        }
    }

    /**
     * 以脱离 App 进程的方式启动脚本：nohup + 重定向 stdin/stdout/stderr，后台执行。
     * 外层已经是 su root shell；脚本自身写日志文件，不依赖 App 协程存活。
     *
     * @param appendLog post 段复用同一日志文件（追加），pre 段会先清空。
     */
    fun launchDetached(appendLog: Boolean = false): Result<Unit> = runCatching {
        val rmLog = if (appendLog) "" else "rm -f ${LiveOcFlowScript.LOG_PATH}; "
        val command = "$rmLog rm -f ${LiveOcFlowScript.PID_PATH}; " +
            "nohup sh ${LiveOcFlowScript.SCRIPT_PATH} </dev/null >/dev/null 2>&1 &"
        val result = DeviceInfoCollector.suDetailed(command)
        if (!result.succeeded) {
            throw IllegalStateException(
                "启动流程脚本失败（exit ${result.exitCode}）：${result.output.trim().takeLast(300)}",
            )
        }
    }

    /** 快照软重启观察进程的当前 PID（zygote64/system_server/surfaceflinger/composer-service）。 */
    fun snapshotWatchPids(): String = runCatching {
        DeviceInfoCollector.su(
            "pidof", "zygote64", "system_server", "surfaceflinger",
            "vendor.qti.hardware.display.composer-service",
        ).trim()
    }.getOrDefault("")

    /** 当前观察进程 PID 快照是否与给定快照不同（不同＝用户态软重启已发生）。 */
    fun userSpaceRestarted(before: String): Boolean {
        if (before.isBlank()) return false
        val now = snapshotWatchPids()
        return now.isNotBlank() && now != before
    }

    /** root 侧流程脚本进程是否还活着（ps 查脚本路径）。 */
    fun isScriptAlive(): Boolean = runCatching {
        val out = DeviceInfoCollector.su("ps", "-A")
        out.lineSequence().any { it.contains(LiveOcFlowScript.SCRIPT_PATH) && !it.contains("grep") }
    }.getOrDefault(false)

    /**
     * 脚本死亡判定：无终态且脚本进程已退出。
     * 注意 pre_done 之后、post 启动前脚本本就退出（设计如此），该状态不由此函数判定。
     */
    internal fun shouldMarkScriptDied(hasTerminal: Boolean, scriptAlive: Boolean): Boolean =
        !hasTerminal && !scriptAlive

    /** 读取流程日志：优先直接读文件，不可读时经 root tail 回退。 */
    fun readLog(): String {
        val direct = runCatching {
            val file = File(LiveOcFlowScript.LOG_PATH)
            if (file.isFile && file.canRead()) file.readText() else null
        }.getOrNull()
        if (!direct.isNullOrEmpty()) return direct
        return DeviceInfoCollector.su("cat", LiveOcFlowScript.LOG_PATH)
    }
}
