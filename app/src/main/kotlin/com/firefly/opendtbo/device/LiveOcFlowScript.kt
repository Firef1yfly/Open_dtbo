package com.firefly.opendtbo.device

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 把 profile 渲染成可脱离 App 进程运行的 root 侧 shell 脚本。
 *
 * 依据：kill composer-service 会触发 Android 用户态软重启（zygote64 / surfaceflinger /
 * system_server 全部换新 PID），App 自身进程会被杀；因此整个流程必须由独立 root shell
 * 顺序执行并写带时间戳的分步日志，App 只负责启动与断点续读日志。
 *
 * 生成器是纯函数：只做参数校验与文本拼接，便于离线单测断言脚本内容。
 * 脚本中用 § 占位 shell 的 $，最终统一替换，避免与 Kotlin 字符串模板冲突。
 */
object LiveOcFlowScript {
    const val SCRIPT_PATH = "/data/local/tmp/opendtbo_oc_flow.sh"
    const val LOG_PATH = "/data/local/tmp/opendtbo_oc_flow.log"
    const val PID_PATH = "/data/local/tmp/opendtbo_oc_flow.pid"
    const val ABORT_DMESG_PATH = "/data/local/tmp/opendtbo_oc_abort_dmesg.txt"
    const val UNLOCK_TIMEOUT_SEC = 180

    /** 流程分段：kill HWC 会触发用户态软重启并杀死 root 侧脚本，pre/post 各为独立脚本。 */
    const val SEGMENT_FULL = "full"
    const val SEGMENT_PRE = "pre"
    const val SEGMENT_POST = "post"

    private val SAFE_TOKEN = Regex("^[A-Za-z0-9_./=:-]+$")
    private val SAFE_SETTING = Regex("^[A-Za-z0-9_.-]+$")
    private val SAFE_MODULE = Regex("^[A-Za-z0-9_.-]+$")
    private val SAFE_PACKAGE = Regex("^[A-Za-z0-9_.]+$")
    private val SAFE_ACTIVITY = Regex("^[A-Za-z0-9_.$/-]+$")
    private val SAFE_SIGNAL = Regex("^[A-Z0-9]+$")
    private val SAFE_PHASE = Regex("^[a-z]+$")

    private fun shQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun requireSingleLine(value: String, label: String): String {
        require(!value.contains('\n') && !value.contains('\r')) { "$label 不合法" }
        return value
    }

    private fun validatePattern(pattern: String) {
        requireSingleLine(pattern, "校验 pattern")
        require(pattern.isNotBlank() && pattern.length <= 500) { "校验 pattern 不合法" }
    }

    private fun validateSetting(setting: LiveOcProfileSetting) {
        require(setting.namespace in setOf("system", "secure", "global")) {
            "档位描述文件包含不合法的设置命名空间：${setting.namespace}"
        }
        require(SAFE_SETTING.matches(setting.key)) {
            "档位描述文件包含不合法的设置键名：${setting.key}"
        }
        require(SAFE_SETTING.matches(setting.value)) {
            "档位描述文件包含不合法的设置值：${setting.value}"
        }
    }

    private fun validateInsmod(moduleName: String, insmodParams: String, stagedRemote: String) {
        require(SAFE_MODULE.matches(moduleName)) { "模块名不合法" }
        require(SAFE_TOKEN.matches(stagedRemote)) { "模块路径不合法" }
        val params = insmodParams.trim()
        if (params.isNotEmpty()) {
            require(params.split(Regex("\\s+")).all { SAFE_TOKEN.matches(it) }) {
                "模块参数不合法"
            }
        }
    }

    private fun safeId(id: String): String =
        id.filter { it.isLetterOrDigit() || it in "_.:-" }.take(80).ifEmpty { "profile" }

    internal fun labelOf(step: LiveOcProfileStep): String = when (step.op) {
        "requireAwakeUnlocked" -> "requireAwakeUnlocked"
        "keepAwake" -> "keepAwake(${step.enable})"
        "applySettings" -> "applySettings(${step.phase.trim().lowercase(Locale.US).ifEmpty { "pre" }})"
        "launchApp" -> "launchApp(${step.packageName})"
        "insmod" -> "insmod"
        "surfaceflingerModeTrigger" -> "surfaceflingerModeTrigger(${step.code ?: "?"})"
        "killProcess" -> "killProcess(${step.process})"
        "waitUserSpaceRestart" -> "waitUserSpaceRestart"
        "verify" -> "verify"
        "screenOff" -> "screenOff"
        "screenOn" -> "screenOn"
        else -> step.op
    }

    internal fun msToSeconds(ms: Long): String {
        if (ms <= 0L) return "0"
        if (ms % 1000L == 0L) return (ms / 1000L).toString()
        return String.format(Locale.US, "%.3f", ms / 1000.0).trimEnd('0').trimEnd('.')
    }

    private fun fpsLiteral(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

    /**
     * 把 toleranceFps 换算成 shell 侧 fps_ok 使用的闭区间（单位 0.01fps，整数）：
     * 2 个及以上元素按首尾取值作为区间并纳入 expectFps；1 个元素为相对 expectFps 的对称容差；
     * 空数组为精确匹配。返回值格式为 "lowCents highCents"，与 LiveOcVerifyEvaluator.fpsWithin 同构。
     */
    private fun fpsBoundsCents(expectFps: Double, toleranceFps: List<Int>): String {
        val expectCents = (expectFps * 100.0).roundToInt()
        val low: Int
        val high: Int
        if (toleranceFps.size >= 2) {
            val first = toleranceFps.first() * 100
            val last = toleranceFps.last() * 100
            low = minOf(minOf(first, last), expectCents)
            high = maxOf(maxOf(first, last), expectCents)
        } else if (toleranceFps.size == 1) {
            val tol = (toleranceFps[0] * 100).coerceAtLeast(0)
            low = expectCents - tol
            high = expectCents + tol
        } else {
            low = expectCents
            high = expectCents
        }
        return "$low $high"
    }

    /**
     * 把 profile 渲染成完整 shell 脚本。
     *
     * @param stagedRemote App 已通过 stageKo 推送到 /data/local/tmp/<moduleName>.ko 的路径。
     * @param segment full=单脚本（profile 无 killProcess 时）；pre=到 killProcess 为止；
     *   post=软重启完成后的剩余步骤（跳过 waitUserSpaceRestart，由 App 侧检测重启完成）。
     */
    fun generate(
        entry: LiveOcCatalog.Entry,
        profile: LiveOcProfile,
        stagedRemote: String,
        segment: String = SEGMENT_FULL,
    ): String {
        require(SAFE_TOKEN.matches(stagedRemote)) { "模块路径不合法" }
        val moduleName = profile.effectiveModuleName(entry)
        val insmodParams = profile.effectiveInsmodParams(entry)
        validateInsmod(moduleName, insmodParams, stagedRemote)
        val total = profile.steps.size
        val killIdx = profile.steps.indexOfFirst { it.op == "killProcess" }
        val waitIdx = profile.steps.indices.firstOrNull {
            it > killIdx && profile.steps[it].op == "waitUserSpaceRestart"
        } ?: -1
        // 分段仅对含 killProcess 的 profile 生效；否则保持单脚本全量渲染。
        val segmented = segment != SEGMENT_FULL && killIdx >= 0
        val indexed: List<Pair<Int, LiveOcProfileStep>> = when {
            !segmented -> profile.steps.mapIndexed { i, s -> i to s }
            segment == SEGMENT_PRE -> (0..killIdx).map { it to profile.steps[it] }
            else -> {
                val start = if (waitIdx > killIdx) waitIdx + 1 else killIdx + 1
                (start until profile.steps.size).map { it to profile.steps[it] }
            }
        }
        val appendMode = segmented && segment == SEGMENT_POST
        val preSegment = segmented && segment == SEGMENT_PRE
        // post 段开始时 keepAwake(true) 的副作用仍在（pre 段已写 stayon），初始化置 1 以便收尾清理。
        val keepAwakeInit = if (segmented && segment == SEGMENT_POST &&
            profile.steps.any { it.op == "keepAwake" && it.enable }
        ) 1 else 0

        val sb = StringBuilder()
        sb.append(header(total, profile, appendMode, preSegment, keepAwakeInit))
        sb.append(commonHelpers())
        sb.append(checkAbortFunction())
        sb.append(
            "logline \"[FLOW] START id=${safeId(profile.id)} steps=§TOTAL segment=${safeId(segment)}\"\n",
        )
        var previousImmediately = false
        indexed.forEach { (idx, step) ->
            sb.append(
                renderStep(
                    step = step,
                    index = idx + 1,
                    total = total,
                    profile = profile,
                    entry = entry,
                    stagedRemote = stagedRemote,
                    moduleName = moduleName,
                    insmodParams = insmodParams,
                    previousImmediately = previousImmediately,
                ),
            )
            previousImmediately = step.op == "killProcess" && step.immediately
        }
        if (preSegment) {
            // pre 段以 kill 结束：软重启随即发生，脚本自身不宣布成功、不清理 stayon，
            // 由 post 段收尾；App 侧轮询日志发现 [FLOW] PRE_DONE 后检测软重启完成并启动 post 段。
            sb.append("logline \"[FLOW] PRE_DONE\"\n")
        } else {
            // 收尾兜底：无论 profile 是否显式写了 keepAwake(false)，成功退出前都不得保持亮屏。
            sb.append("cleanup_keep_awake\n")
            sb.append("logline \"[FLOW] SUCCESS\"\n")
        }
        return sb.toString().replace('§', '$')
    }

    private fun header(
        total: Int,
        profile: LiveOcProfile,
        appendMode: Boolean,
        preSegment: Boolean,
        keepAwakeInit: Int,
    ): String = """
        #!/system/bin/sh
        LOG=${shQuote(LOG_PATH)}
        PID=${shQuote(PID_PATH)}
        ABORT_DMESG=${shQuote(ABORT_DMESG_PATH)}
        if [ "${if (appendMode) 1 else 0}" != "1" ]; then : > "§LOG"; fi
        chmod 644 "§LOG" 2>/dev/null
        exec >> "§LOG" 2>&1
        echo §§ > "§PID" 2>/dev/null
        chmod 644 "§PID" 2>/dev/null
        TOTAL=$total
        STEP=0
        LABEL='init'
        KEEP_AWAKE_ACTIVE=$keepAwakeInit
        TARGET_PKG=''
        CTF_GROWTH=0
        logline() { echo "[§(date '+%H:%M:%S')] §*"; }
        step_ok() { logline "[STEP §STEP/§TOTAL] §LABEL OK"; }
        step_fail() {
          logline "[STEP §STEP/§TOTAL] §LABEL FAILED reason=§1"
          logline "[FLOW] FAILED reason=§1"
          exit 1
        }
        cleanup_keep_awake() {
          if [ "§KEEP_AWAKE_ACTIVE" = "1" ]; then
            svc power stayon false >/dev/null 2>&1
            settings delete global stay_on_while_plugged_in >/dev/null 2>&1
            KEEP_AWAKE_ACTIVE=0
          fi
        }
        if [ "${if (preSegment) 1 else 0}" != "1" ]; then
          trap cleanup_keep_awake EXIT
          trap 'cleanup_keep_awake; exit 143' INT TERM
        else
          # pre 段退出（PRE_DONE 或失败）不得清 stayon：流程跨脚本，post 段仍需亮屏。
          trap 'exit 143' INT TERM
        fi
        abort() {
          reason="§1"
          logline "[ABORT] reason=§reason"
          logline "[FLOW] FAILED reason=abort:§reason"
          dmesg > "§ABORT_DMESG" 2>&1
          chmod 644 "§ABORT_DMESG" 2>/dev/null
          exit 3
        }
        PROFILE_ID='${safeId(profile.id)}'
        PROFILE_TITLE=${shQuote(profile.title.take(120))}
    """.trimIndent() + "\n"

    private fun commonHelpers(): String = """
        is_awake_unlocked() {
          dumpsys power 2>/dev/null | grep -q 'mWakefulness=Awake' || return 1
          w=§(dumpsys window 2>/dev/null)
          echo "§w" | grep -Eq 'mDreamingLockscreen=true|mShowingLockscreen=true|isStatusBarKeyguard=true|mKeyguardShowing=true' && return 1
          echo "§w" | grep -Eq 'mCurrentFocus=.*(NotificationShade|StatusBar)' && return 1
          return 0
        }
        wait_awake_unlocked() {
          limit="§1"
          start=§(date +%s)
          while :; do
            is_awake_unlocked && return 0
            check_abort
            [ §(( §(date +%s) - start )) -ge "§limit" ] && return 1
            sleep 1
          done
        }
        is_foreground_pkg() {
          pkg="§1"
          dumpsys window 2>/dev/null | grep -E 'mCurrentFocus=' | grep -q "§pkg" && return 0
          dumpsys activity activities 2>/dev/null | grep -E 'ResumedActivity|topResumedActivity' | grep -q "§pkg" && return 0
          return 1
        }
        wait_foreground() {
          pkg="§1"
          limit="§2"
          start=§(date +%s)
          while :; do
            is_foreground_pkg "§pkg" && return 0
            check_abort
            [ §(( §(date +%s) - start )) -ge "§limit" ] && return 1
            sleep 1
          done
        }
        fps_cents() {
          v="§1"
          a=§(echo "§v" | cut -d. -f1)
          b=§(echo "§v" | cut -d. -f2)
          [ "§b" = "§v" ] && b=0
          b=§(echo "§{b}00" | cut -c1-2)
          case "§a" in ''|*[!0-9]*) a=0 ;; esac
          case "§b" in ''|*[!0-9]*) b=0 ;; esac
          echo §(( a * 100 + b ))
        }
        fps_ok() {
          a=§(fps_cents "§1")
          lo="§2"
          hi="§3"
          [ "§a" -ge "§lo" ] && [ "§a" -le "§hi" ]
        }
    """.trimIndent() + "\n"

    private fun checkAbortFunction(): String = """
        CTF_BASE=§(dmesg 2>/dev/null | grep -c 'Command transfer failed')
        [ -z "§CTF_BASE" ] && CTF_BASE=0
        FM_BASE=§(dmesg 2>/dev/null | grep -c 'failed to find mode')
        [ -z "§FM_BASE" ] && FM_BASE=0
        CTF_LAST=§CTF_BASE
        FM_LAST=§FM_BASE
        # lite 模式：重启窗口（kill HWC → 用户态软重启完成）专用，只查 CF。
        # 触发期的 find_mode 增长是预期内瞬态、kill 正是其补救；重启窗口内背光/唤醒态不可靠，
        # 全量检查会误判 black_screen/find_mode_storm 而把补救流程自己中止掉。
        check_abort() {
          lite="§1"
          if [ "§lite" != "lite" ]; then
            bl=§(cat /sys/class/leds/lcd-backlight/brightness 2>/dev/null)
            wake=§(dumpsys power 2>/dev/null | grep -o 'mWakefulness=[A-Za-z]*' | head -n1)
            if [ "§bl" = "0" ] && [ "§wake" = "mWakefulness=Awake" ]; then
              sleep 2
              bl2=§(cat /sys/class/leds/lcd-backlight/brightness 2>/dev/null)
              wake2=§(dumpsys power 2>/dev/null | grep -o 'mWakefulness=[A-Za-z]*' | head -n1)
              if [ "§bl2" = "0" ] && [ "§wake2" = "mWakefulness=Awake" ]; then
                abort black_screen
              fi
            fi
          fi
          ctf=§(dmesg 2>/dev/null | grep -c 'Command transfer failed')
          [ -z "§ctf" ] && ctf=0
          if [ "§ctf" -lt "§CTF_LAST" ]; then
            CTF_LAST=§ctf
            CTF_GROWTH=0
          elif [ "§ctf" -gt "§CTF_LAST" ]; then
            sleep 1
            ctf2=§(dmesg 2>/dev/null | grep -c 'Command transfer failed')
            [ -z "§ctf2" ] && ctf2=0
            if [ "§ctf2" -gt "§ctf" ]; then
              CTF_LAST=§ctf2
              abort command_transfer_failed
            fi
            CTF_LAST=§ctf2
            CTF_GROWTH=§(( CTF_GROWTH + 1 ))
            if [ "§CTF_GROWTH" -ge 2 ]; then
              abort command_transfer_failed
            fi
          else
            CTF_GROWTH=0
          fi
          if [ "§lite" != "lite" ]; then
            fm=§(dmesg 2>/dev/null | grep -c 'failed to find mode')
            [ -z "§fm" ] && fm=0
            if [ "§fm" -lt "§FM_LAST" ]; then
              FM_LAST=§fm
            elif [ §(( fm - FM_LAST )) -gt 2 ]; then
              FM_LAST=§fm
              abort find_mode_storm
            else
              FM_LAST=§fm
            fi
          fi
        }
    """.trimIndent() + "\n"

    private fun renderStep(
        step: LiveOcProfileStep,
        index: Int,
        total: Int,
        profile: LiveOcProfile,
        entry: LiveOcCatalog.Entry,
        stagedRemote: String,
        moduleName: String,
        insmodParams: String,
        previousImmediately: Boolean,
    ): String {
        val label = labelOf(step)
        val body = when (step.op) {
            "requireAwakeUnlocked" -> renderRequireAwakeUnlocked(step)
            "keepAwake" -> renderKeepAwake(step)
            "applySettings" -> renderApplySettings(step, profile)
            "launchApp" -> renderLaunchApp(step)
            "insmod" -> renderInsmod(stagedRemote, insmodParams)
            "surfaceflingerModeTrigger" -> renderSurfaceflingerTrigger(step)
            "killProcess" -> renderKillProcess(step)
            "waitUserSpaceRestart" -> renderWaitUserSpaceRestart(step)
            "verify" -> renderVerify(step, profile, entry, moduleName)
            "screenOff" -> renderScreenOff(step)
            "screenOn" -> renderScreenOn(step)
            else -> throw IllegalArgumentException("档位描述文件包含不支持的步骤：${step.op}")
        }
        return buildString {
            append("STEP=$index\n")
            append("LABEL=${shQuote(label)}\n")
            append("logline \"[STEP \$STEP/\$TOTAL] \$LABEL START\"\n")
            // killProcess 是触发期风暴/黑屏的补救措施，必须无条件执行，不得被前置检查拦下。
            if (!previousImmediately && step.op != "killProcess") append("check_abort\n")
            append(body)
            append("step_ok\n")
        }
    }

    private fun renderRequireAwakeUnlocked(step: LiveOcProfileStep): String = """
        unlock_start=§(date +%s)
        unlock_prompted=0
        while :; do
          if is_awake_unlocked; then
            [ "§unlock_prompted" = "1" ] && logline "[UNLOCKED]"
            break
          fi
          if [ "§unlock_prompted" = "0" ] && [ "${if (step.promptUnlock) 1 else 0}" = "1" ]; then
            logline "[NEED_UNLOCK] 请解锁屏幕并保持亮屏（App 不会读取或输入 PIN）"
            unlock_prompted=1
          fi
          check_abort
          if [ §(( §(date +%s) - unlock_start )) -ge $UNLOCK_TIMEOUT_SEC ]; then
            step_fail "等待解锁/亮屏超时（${UNLOCK_TIMEOUT_SEC}s）"
          fi
          sleep 1
        done
    """.trimIndent() + "\n"

    private fun renderKeepAwake(step: LiveOcProfileStep): String = if (step.enable) {
        """
        svc power stayon true >/dev/null 2>&1 || step_fail "keepAwake: svc power stayon true 失败"
        settings put global stay_on_while_plugged_in 3 >/dev/null 2>&1 || step_fail "keepAwake: 写入 stay_on_while_plugged_in 失败"
        KEEP_AWAKE_ACTIVE=1
        """.trimIndent() + "\n"
    } else {
        """
        svc power stayon false >/dev/null 2>&1 || true
        settings delete global stay_on_while_plugged_in >/dev/null 2>&1 || true
        KEEP_AWAKE_ACTIVE=0
        """.trimIndent() + "\n"
    }

    private fun renderApplySettings(step: LiveOcProfileStep, profile: LiveOcProfile): String {
        val phase = step.phase.trim().lowercase(Locale.US).ifEmpty { "pre" }
        require(SAFE_PHASE.matches(phase) && phase in setOf("pre", "post")) {
            "档位描述文件包含不支持的设置阶段：${step.phase}"
        }
        val selected = profile.settings.filter {
            it.phase.trim().lowercase(Locale.US).ifEmpty { "pre" } == phase
        }
        selected.forEach(::validateSetting)
        val requireGuard = phase == "post" || step.requireAwakeUnlockedForeground
        return buildString {
            if (requireGuard) {
                append("wait_awake_unlocked 15 || step_fail \"写入前屏幕未亮屏或未解锁（phase=$phase）\"\n")
                append(
                    "if [ -n \"§TARGET_PKG\" ] && ! wait_foreground \"§TARGET_PKG\" 15; " +
                        "then step_fail \"写入前目标应用不在前台（phase=$phase）\"; fi\n",
                )
            }
            for (setting in selected) {
                append(
                    "settings put ${setting.namespace} ${setting.key} ${shQuote(setting.value)} " +
                        ">/dev/null 2>&1 || step_fail \"写入设置失败：${setting.namespace} ${setting.key}\"\n",
                )
            }
            for (setting in selected) {
                append("v=§(settings get ${setting.namespace} ${setting.key} 2>/dev/null)\n")
                append(
                    "[ \"§v\" = ${shQuote(setting.value)} ] || " +
                        "step_fail \"设置复核失败：${setting.namespace} ${setting.key} 期望 ${setting.value} 实际 §{v:-空}\"\n",
                )
            }
        }
    }

    private fun renderLaunchApp(step: LiveOcProfileStep): String {
        val pkg = step.packageName.trim()
        val act = step.activity.trim()
        require(SAFE_PACKAGE.matches(pkg)) { "launchApp 包名不合法" }
        require(SAFE_ACTIVITY.matches(act)) { "launchApp Activity 不合法" }
        // 跨机型兼容：检测设备不一定装有 fps 检测软件，未安装时跳过（清空 TARGET_PKG，
        // 后续 applySettings 的前台复查因此自动跳过），不判失败。
        return """
            if [ -z "§(pm path ${shQuote(pkg)} 2>/dev/null)" ]; then
              TARGET_PKG=''
              logline "[STEP §STEP/§TOTAL] §LABEL SKIP reason=package_not_installed"
            else
              TARGET_PKG=${shQuote(pkg)}
              am start -n ${shQuote("$pkg/$act")} >/dev/null 2>&1 || true
              launch_start=§(date +%s)
              while :; do
                if is_foreground_pkg "§TARGET_PKG"; then
                  break
                fi
                check_abort
                if [ §(( §(date +%s) - launch_start )) -ge 15 ]; then
                  step_fail "启动应用后前台未切换到 $pkg"
                fi
                sleep 1
              done
            fi
        """.trimIndent() + "\n"
    }

    private fun renderInsmod(stagedRemote: String, insmodParams: String): String {
        val params = insmodParams.trim()
        val args = if (params.isEmpty()) "" else " " + params.split(Regex("\\s+")).joinToString(" ")
        return """
            if [ -x /system/bin/insmod ]; then INSMOD=/system/bin/insmod; else INSMOD=insmod; fi
            §INSMOD ${shQuote(stagedRemote)}$args || step_fail "insmod 失败"
        """.trimIndent() + "\n"
    }

    private fun renderSurfaceflingerTrigger(step: LiveOcProfileStep): String {
        require(step.repeat == 1) {
            "surfaceflingerModeTrigger 的 repeat 只能为 1（禁止 >1 触发 find_mode 风暴）"
        }
        val code = step.code
            ?: throw IllegalArgumentException("surfaceflingerModeTrigger 缺少 code")
        require(step.args.isNotEmpty()) {
            "surfaceflingerModeTrigger 缺少 args"
        }
        return buildString {
            step.args.forEachIndexed { i, arg ->
                append(
                    "service call SurfaceFlinger $code i32 $arg >/dev/null 2>&1 || " +
                        "step_fail \"surfaceflingerModeTrigger($code) 失败\"\n",
                )
                val delay = step.delaysMs.getOrNull(i) ?: 0L
                if (delay > 0L) append("sleep ${msToSeconds(delay)}\n")
            }
        }
    }

    private fun renderKillProcess(step: LiveOcProfileStep): String {
        val process = step.process.trim()
        require(SAFE_MODULE.matches(process)) { "killProcess 进程名不合法" }
        val signal = step.signal.trim().uppercase(Locale.US).ifEmpty { "TERM" }
        require(SAFE_SIGNAL.matches(signal)) { "killProcess 信号不合法" }
        return "kill -$signal §(pidof $process) 2>/dev/null || true\n"
    }

    private fun renderWaitUserSpaceRestart(step: LiveOcProfileStep): String {
        val minSec = step.minSec
        val maxSec = step.maxSec
        require(minSec >= 0) { "waitUserSpaceRestart minSec 不合法" }
        require(maxSec >= minSec) { "waitUserSpaceRestart maxSec 不合法" }
        val watch = step.watch.map { it.trim() }
        watch.forEach { require(SAFE_MODULE.matches(it)) { "waitUserSpaceRestart watch 进程名不合法" } }
        return buildString {
            watch.forEachIndexed { i, name ->
                append("W_$i=§(pidof $name)\n")
            }
            append("sleep $minSec\n")
            if (watch.isEmpty()) return@buildString
            append("wait_start=§(date +%s)\n")
            append("while :; do\n")
            append("  changed=1\n")
            watch.forEachIndexed { i, name ->
                append("  n=§(pidof $name)\n")
                append("  if [ -z \"§n\" ] || [ \"§n\" = \"§W_$i\" ]; then changed=0; fi\n")
            }
            append("  [ \"§changed\" = \"1\" ] && break\n")
            append("  check_abort lite\n")
            append("  if [ §(( §(date +%s) - wait_start )) -ge $maxSec ]; then\n")
            append("    step_fail \"等待用户态重启超时（${maxSec}s）\"\n")
            append("  fi\n")
            append("  sleep 1\n")
            append("done\n")
            // 软重启后重设风暴/CF 基线：重启窗口前的触发期增长是预期瞬态，
            // 后续步骤与 verify 的 failedModeCountNotGrowing 都以重启后快照为准。
            append("CTF_BASE=§(dmesg 2>/dev/null | grep -c 'Command transfer failed'); [ -z \"§CTF_BASE\" ] && CTF_BASE=0; CTF_LAST=§CTF_BASE\n")
            append("FM_BASE=§(dmesg 2>/dev/null | grep -c 'failed to find mode'); [ -z \"§FM_BASE\" ] && FM_BASE=0; FM_LAST=§FM_BASE\n")
            append("logline \"[STEP \$STEP/\$TOTAL] post-restart baseline reset FM=§FM_BASE CTF=§CTF_BASE\"\n")
        }
    }

    private fun renderScreenOff(step: LiveOcProfileStep): String {
        val key = step.keyevent
        val expectBacklight = step.expectBacklight
        val timeout = step.timeoutSec
        require(timeout > 0) { "screenOff timeoutSec 必须大于 0" }
        return buildString {
            append("input keyevent $key >/dev/null 2>&1 || step_fail \"screenOff: 发送按键事件失败\"\n")
            if (step.waitAodOff) {
                append("off_start=§(date +%s)\n")
                append("while :; do\n")
                append("  bl=§(cat /sys/class/leds/lcd-backlight/brightness 2>/dev/null)\n")
                append("  if [ \"§bl\" = \"$expectBacklight\" ]; then break; fi\n")
                append("  check_abort\n")
                append("  if [ §(( §(date +%s) - off_start )) -ge $timeout ]; then\n")
                append("    step_fail \"等待背光变为 $expectBacklight 超时（${timeout}s，实际 §{bl:-未知}）\"\n")
                append("  fi\n")
                append("  sleep 1\n")
                append("done\n")
            }
        }
    }

    private fun renderScreenOn(step: LiveOcProfileStep): String =
        "input keyevent ${step.keyevent} >/dev/null 2>&1 || step_fail \"screenOn: 发送按键事件失败\"\n"

    private fun renderVerify(
        step: LiveOcProfileStep,
        profile: LiveOcProfile,
        entry: LiveOcCatalog.Entry,
        moduleName: String,
    ): String {
        val sb = StringBuilder()
        sb.append("VFAIL=0\n")
        profile.verify.checks.forEach { check ->
            sb.append(renderVerifyCheck(check, entry, moduleName))
        }
        sb.append("if [ \"§VFAIL\" = \"1\" ]; then step_fail \"验收未通过\"; fi\n")
        return sb.toString()
    }

    private fun renderVerifyCheck(
        check: LiveOcVerifyCheck,
        entry: LiveOcCatalog.Entry,
        moduleName: String,
    ): String = when (check.type) {
        "moduleLoaded" -> {
            val module = (check.module?.trim()?.takeIf { it.isNotEmpty() } ?: moduleName)
            require(SAFE_MODULE.matches(module)) { "moduleLoaded 模块名不合法" }
            """
            MOD=${shQuote(module)}
            if grep -q "^§MOD[[:space:]]" /proc/modules 2>/dev/null; then
              logline "[VERIFY] moduleLoaded PASS expect=§MOD actual=loaded"
            else
              VFAIL=1
              logline "[VERIFY] moduleLoaded FAIL expect=§MOD actual=missing"
            fi
            """.trimIndent() + "\n"
        }

        "dmesgContains" -> {
            val pattern = check.pattern
                ?: throw IllegalArgumentException("dmesgContains 缺少 pattern")
            validatePattern(pattern)
            """
            PAT=${shQuote(pattern)}
            if dmesg 2>/dev/null | grep -qE "§PAT"; then
              logline "[VERIFY] dmesgContains PASS expect=§PAT actual=matched"
            else
              VFAIL=1
              logline "[VERIFY] dmesgContains FAIL expect=§PAT actual=not_found"
            fi
            """.trimIndent() + "\n"
        }

        "drmModesContain" -> {
            val expect = requireNotNull(check.expect ?: check.pattern) {
                "drmModesContain 缺少 expect"
            }
            requireSingleLine(expect, "drmModesContain expect")
            """
            EXPECT=${shQuote(expect)}
            MODES=§(cat /sys/class/drm/card*/*DSI*/modes 2>/dev/null | tr '\n' ' ')
            if echo "§MODES" | grep -qF "§EXPECT"; then
              logline "[VERIFY] drmModesContain PASS expect=§EXPECT actual=matched"
            else
              VFAIL=1
              logline "[VERIFY] drmModesContain FAIL expect=§EXPECT actual=not_found"
            fi
            """.trimIndent() + "\n"
        }

        "dumpsysDisplayContains" -> {
            val pattern = check.expect ?: check.pattern
                ?: throw IllegalArgumentException("dumpsysDisplayContains 缺少 expect/pattern")
            validatePattern(pattern)
            """
            PAT=${shQuote(pattern)}
            DUMP=§(dumpsys display 2>/dev/null)
            if echo "§DUMP" | grep -qE "§PAT"; then
              logline "[VERIFY] dumpsysDisplayContains PASS expect=§PAT actual=matched"
            else
              VFAIL=1
              logline "[VERIFY] dumpsysDisplayContains FAIL expect=§PAT actual=not_found"
            fi
            """.trimIndent() + "\n"
        }

        "activeModeFps" -> {
            val expect = check.expectFps
                ?: throw IllegalArgumentException("activeModeFps 缺少 expectFps")
            val bounds = fpsBoundsCents(expect, check.toleranceFps)
            val expected = fpsLiteral(expect)
            """
            SF_DUMP=§(dumpsys SurfaceFlinger 2>/dev/null)
            ACT_LINE=§(echo "§SF_DUMP" | grep -E 'activeMode' | grep -E 'vsyncRate' | head -n1)
            ACT_FPS=§(echo "§ACT_LINE" | grep -oE 'vsyncRate=[0-9]+(\.[0-9]+)?' | head -n1 | cut -d= -f2)
            if [ -z "§ACT_FPS" ]; then
              ACT_FPS=§(echo "§SF_DUMP" | grep -oE 'vsyncRate=[0-9]+(\.[0-9]+)?' | head -n1 | cut -d= -f2)
            fi
            if [ -n "§ACT_FPS" ] && fps_ok "§ACT_FPS" $bounds; then
              logline "[VERIFY] activeModeFps PASS expect=$expected actual=§ACT_FPS"
            else
              VFAIL=1
              logline "[VERIFY] activeModeFps FAIL expect=$expected actual=§{ACT_FPS:-not_found}"
            fi
            """.trimIndent() + "\n"
        }

        "baseModeRenderFps" -> {
            val expect = check.expectFps
                ?: throw IllegalArgumentException("baseModeRenderFps 缺少 expectFps")
            val bounds = fpsBoundsCents(expect, check.toleranceFps)
            val expected = fpsLiteral(expect)
            """
            BASE_FPS=§(dumpsys display 2>/dev/null | grep -oE 'render:[[:space:]]*\([^)]*\)' | sed -E 's/.*render:[[:space:]]*\([^0-9]*([0-9.]+)[[:space:]]+([0-9.]+).*/\2/' | grep -E '^[0-9.]+§' | sort -n | tail -n1)
            if [ -n "§BASE_FPS" ] && fps_ok "§BASE_FPS" $bounds; then
              logline "[VERIFY] baseModeRenderFps PASS expect=$expected actual=§BASE_FPS"
            else
              VFAIL=1
              logline "[VERIFY] baseModeRenderFps FAIL expect=$expected actual=§{BASE_FPS:-not_found}"
            fi
            """.trimIndent() + "\n"
        }

        "surfaceflingerFpsCur" -> {
            val expect = check.expectFps
                ?: throw IllegalArgumentException("surfaceflingerFpsCur 缺少 expectFps")
            val bounds = fpsBoundsCents(expect, check.toleranceFps)
            val expected = fpsLiteral(expect)
            """
            CUR_FPS=§(dumpsys SurfaceFlinger 2>/dev/null | grep -oE 'FPS[[:space:]]+min:[[:space:]]*[0-9.]+[[:space:]]+max:[[:space:]]*[0-9.]+[[:space:]]+cur:[[:space:]]*[0-9.]+' | head -n1 | sed -E 's/.*cur:[[:space:]]*([0-9.]+).*/\1/')
            if [ -n "§CUR_FPS" ] && fps_ok "§CUR_FPS" $bounds; then
              logline "[VERIFY] surfaceflingerFpsCur PASS expect=$expected actual=§CUR_FPS"
            else
              VFAIL=1
              logline "[VERIFY] surfaceflingerFpsCur FAIL expect=$expected actual=§{CUR_FPS:-not_found}"
            fi
            """.trimIndent() + "\n"
        }

        "appText" -> {
            val pattern = check.pattern
                ?: throw IllegalArgumentException("appText 缺少 pattern")
            validatePattern(pattern)
            val expect = check.expectFps
                ?: throw IllegalArgumentException("appText 缺少 expectFps")
            val bounds = fpsBoundsCents(expect, check.toleranceFps)
            val expected = fpsLiteral(expect)
            val name = (check.name?.takeIf { it.isNotBlank() } ?: "opendtbo_verify")
                .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
                .ifEmpty { "opendtbo_verify" }
            val pkg = check.packageName?.trim().orEmpty()
            val act = check.activity?.trim().orEmpty()
            if (pkg.isNotEmpty()) require(SAFE_PACKAGE.matches(pkg)) { "appText 包名不合法" }
            if (act.isNotEmpty()) require(SAFE_ACTIVITY.matches(act)) { "appText Activity 不合法" }
           buildString {
                append("PAT=${shQuote(pattern)}\n")
                append("APP_XML=\"/sdcard/$name.xml\"\n")
                append("rm -f \"§APP_XML\" 2>/dev/null\n")
                if (pkg.isNotEmpty()) {
                    // 不擅自跳转：仅在目标包已安装且已在前台时读取；未安装或未在前台均 SKIP，绝不主动拉起。
                    append("if [ -z \"§(pm path ${shQuote(pkg)} 2>/dev/null)\" ]; then\n")
                    append("  logline \"[VERIFY] appText SKIP expect=$expected reason=package_not_installed\"\n")
                    append("elif ! is_foreground_pkg ${shQuote(pkg)}; then\n")
                    append("  logline \"[VERIFY] appText SKIP expect=$expected reason=not_foreground\"\n")
                    append("else\n")
                    append("  uiautomator dump \"§APP_XML\" >/dev/null 2>&1\n")
                    append("  APP_LINE=§(grep -E \"§PAT\" \"§APP_XML\" 2>/dev/null | head -n1)\n")
                    append("  APP_MATCH=§(echo \"§APP_LINE\" | grep -oE \"§PAT\" | head -n1)\n")
                    append("  APP_NUM=§(echo \"§APP_MATCH\" | grep -oE '[0-9]+(\\.[0-9]+)?' | head -n1)\n")
                    append("  if [ -z \"§APP_NUM\" ]; then APP_NUM=§(echo \"§APP_LINE\" | grep -oE '[0-9]+(\\.[0-9]+)?' | head -n1); fi\n")
                    append("  if [ -n \"§APP_NUM\" ] && fps_ok \"§APP_NUM\" $bounds; then\n")
                    append("    logline \"[VERIFY] appText PASS expect=$expected actual=§APP_NUM\"\n")
                    append("  else\n")
                    append("    VFAIL=1\n")
                    append("    logline \"[VERIFY] appText FAIL expect=$expected actual=§{APP_NUM:-not_found}\"\n")
                    append("  fi\n")
                    append("fi\n")
                } else {
                    append("uiautomator dump \"§APP_XML\" >/dev/null 2>&1\n")
                    append("APP_LINE=§(grep -E \"§PAT\" \"§APP_XML\" 2>/dev/null | head -n1)\n")
                    append("APP_MATCH=§(echo \"§APP_LINE\" | grep -oE \"§PAT\" | head -n1)\n")
                    append("APP_NUM=§(echo \"§APP_MATCH\" | grep -oE '[0-9]+(\\.[0-9]+)?' | head -n1)\n")
                    append("if [ -z \"§APP_NUM\" ]; then APP_NUM=§(echo \"§APP_LINE\" | grep -oE '[0-9]+(\\.[0-9]+)?' | head -n1); fi\n")
                    append("if [ -n \"§APP_NUM\" ] && fps_ok \"§APP_NUM\" $bounds; then\n")
                    append("  logline \"[VERIFY] appText PASS expect=$expected actual=§APP_NUM\"\n")
                    append("else\n")
                    append("  VFAIL=1\n")
                    append("  logline \"[VERIFY] appText FAIL expect=$expected actual=§{APP_NUM:-not_found}\"\n")
                    append("fi\n")
                }
            }
        }

        "noCommandTransferFailed" -> """
            NOW_CTF=§(dmesg 2>/dev/null | grep -c 'Command transfer failed')
            [ -z "§NOW_CTF" ] && NOW_CTF=0
            if [ "§NOW_CTF" -eq 0 ] || [ "§NOW_CTF" -le "§CTF_BASE" ]; then
              logline "[VERIFY] noCommandTransferFailed PASS expect=<=§CTF_BASE actual=§NOW_CTF"
            else
              VFAIL=1
              logline "[VERIFY] noCommandTransferFailed FAIL expect=<=§CTF_BASE actual=§NOW_CTF"
            fi
        """.trimIndent() + "\n"

        "failedModeCountNotGrowing" -> """
            NOW_FM=§(dmesg 2>/dev/null | grep -c 'failed to find mode')
            [ -z "§NOW_FM" ] && NOW_FM=0
            if [ "§NOW_FM" -le "§FM_BASE" ]; then
              logline "[VERIFY] failedModeCountNotGrowing PASS expect=<=§FM_BASE actual=§NOW_FM"
            else
              VFAIL=1
              logline "[VERIFY] failedModeCountNotGrowing FAIL expect=<=§FM_BASE actual=§NOW_FM"
            fi
        """.trimIndent() + "\n"

        else -> throw IllegalArgumentException("档位描述文件包含不支持的校验项：${check.type}")
    }
}
