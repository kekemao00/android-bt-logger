package com.xingkeqi.btlogger.domain.battery

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 续航测试能不能作为验收依据（纯 Kotlin，不依赖 Android，有单测）。
 *
 * Why:
 * 导出“电量统计”里的“满电续航”只是由读数推出来的估算值，能不能当准数取决于三件事——
 * 是否从满电开始、是否一直用到低电关机、测速区间够不够长。这三条过去只写在测试规范里，
 * 测试同事核对时要逐行翻“耳机电量明细”自己判断，容易漏；这里把规则固定下来，
 * 导出时把“参考原因”写在同一行，为空即表示这一行可以直接用于验收。
 */

/** 不高于这个电量视为已经用到关机：耳机一般在 3~5% 时自动关机 */
const val POWER_OFF_LEVEL = 5

/** 有效测速区间的最小长度；短于它时，一次 10% 的档位误差就能让续航差出几十分钟 */
const val ACCEPT_MIN_RATE_MINUTES = 30.0

/** 相邻两次不同电量的步进达到它，视为低分辨率上报（如 10% 一档），满电续航只能作参考 */
private const val LOW_RESOLUTION_STEP = 5

/**
 * 这一轮测量是怎么结束的。
 *
 * @param label 导出到“终止方式”列的文字
 */
enum class SessionTerminal(val label: String) {
    /** 用到低电自动关机，结束电量不高于 [POWER_OFF_LEVEL] */
    POWER_OFF("低电关机"),

    /** 提前断开：手动停止、耳机放回充电仓，或系统把断开广播丢了 */
    INTERRUPTED("中途断开"),

    /** 仍在连接中，这一轮还没测完 */
    ONGOING("仍在连接"),

    /** 已断开但结束电量未知 */
    UNKNOWN("未知")
}

/**
 * 这一行的上报精度：相邻两次不同电量中最常见的步进。
 *
 * Why: 系统上报可能按 10% 一档走，同样的曲线在 Excel 里只有 10 个点，
 * 满电续航的误差可达 ±5%（实测差值 18 分钟）。把步进直接写进表里，
 * 测试同事一眼就能判断这个数能不能当准数用。
 *
 * 取“最常见”而不是“最小”：起测时常常已经掉到 99%，第一档是 99%→90% 的 9 个点，
 * 按最小值会把这个来源误标成 9% 一档；真正常见的仍是 10%。并列时取大的，规则更好解释。
 *
 * @param levels 这一行实际参与统计的电量，按时间顺序
 * @return 只有一种电量、或没有有效读数时为 null（无从判断）
 */
fun levelStepOf(levels: List<Int>): Int? = levels
    .filter(::isValidLevel)
    .zipWithNext { previous, next -> abs(next - previous) }
    .filter { it > 0 }
    .groupingBy { it }
    .eachCount()
    .maxWithOrNull(compareBy({ it.value }, { it.key }))
    ?.key

/** 按结束电量与是否已断开判断终止方式 */
fun terminalOf(endLevel: Int?, ended: Boolean): SessionTerminal = when {
    !ended -> SessionTerminal.ONGOING
    endLevel == null -> SessionTerminal.UNKNOWN
    endLevel <= POWER_OFF_LEVEL -> SessionTerminal.POWER_OFF
    else -> SessionTerminal.INTERRUPTED
}

/**
 * 一行电量统计的可验收判定。
 *
 * @param levelStep 上报精度，见 [levelStepOf]
 * @param fullChargeStart 是否从 100% 开始测；99% 起测会把首个档位剩下的时间算进续航
 * @param terminal 终止方式
 * @param reasons 不能直接验收的原因，按“起始 → 终止 → 区间 → 精度”排列；为空表示可以验收
 */
data class SessionAcceptance(
    val levelStep: Int?,
    val fullChargeStart: Boolean,
    val terminal: SessionTerminal,
    val reasons: List<String>
) {
    val acceptable: Boolean get() = reasons.isEmpty()
}

/**
 * 判定这一行能否直接用于验收。
 *
 * @param levels 这一行实际参与统计的电量，按时间顺序
 * @param ended 这一轮是否已断开
 * @param endLevel 结束电量；没有有效读数时为 null
 * @param rateWindowMinutes 测速区间时长，与“满电续航”出自同一段；没有速率时传 null
 */
fun evaluateSession(
    levels: List<Int>,
    ended: Boolean,
    endLevel: Int?,
    rateWindowMinutes: Double?
): SessionAcceptance {
    val start = levels.firstOrNull()?.takeIf(::isValidLevel)
    val fullChargeStart = start == FULL_LEVEL
    val terminal = terminalOf(endLevel, ended)
    val levelStep = levelStepOf(levels)
    val reasons = buildList {
        if (start != null && !fullChargeStart) add("起始未满电(${start}%)")
        when (terminal) {
            SessionTerminal.POWER_OFF -> Unit
            SessionTerminal.ONGOING -> add("连接未结束")
            SessionTerminal.UNKNOWN -> add("结束电量未知")
            SessionTerminal.INTERRUPTED -> add("未测到低电关机(${endLevel}%)")
        }
        if (rateWindowMinutes == null) {
            add("无法计算满电续航")
        } else if (rateWindowMinutes < ACCEPT_MIN_RATE_MINUTES) {
            add("有效区间不足(${rateWindowMinutes.roundToInt()}分钟)")
        }
        if (levelStep != null && levelStep >= LOW_RESOLUTION_STEP) add("${levelStep}% 一档上报")
    }
    return SessionAcceptance(
        levelStep = levelStep,
        fullChargeStart = fullChargeStart,
        terminal = terminal,
        reasons = reasons
    )
}
