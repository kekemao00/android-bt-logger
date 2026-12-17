package com.xingkeqi.btlogger.data

import com.xingkeqi.btlogger.domain.battery.BatteryChannel
import com.xingkeqi.btlogger.domain.battery.SessionTerminal
import com.xingkeqi.btlogger.domain.battery.availableChannels
import com.xingkeqi.btlogger.domain.battery.computeDrainStats
import com.xingkeqi.btlogger.domain.battery.evaluateSession
import com.xingkeqi.btlogger.domain.battery.forChannel
import com.xingkeqi.btlogger.domain.battery.levelOf
import com.xingkeqi.btlogger.domain.battery.MasterEarSource
import com.xingkeqi.btlogger.domain.battery.masterEarDecisionsOf
import com.xingkeqi.btlogger.domain.battery.powerOffTail
import com.xingkeqi.btlogger.domain.battery.splitBatterySessions
import com.xingkeqi.btlogger.domain.battery.withMasterLevel
import kotlin.math.roundToLong

/**
 * 导出“电量统计”表的一行：一台耳机的一次连接、一个电量来源。
 *
 * 数值列保持为数字（而不是带单位的文本），测试同事可以直接在 Excel 里排序、求平均或画图。
 *
 * @param channel 电量来源；有左右耳数据的连接按左耳、右耳、系统上报各占一行
 * @param primaryEars 系统上报这段跟过的主耳，按先后顺序去重（如两只耳机半路换主耳则为 [左耳, 右耳]）；
 *   左耳、右耳两行没有这项
 * @param durationMinutes 这个来源自己的首末电量记录之间的时长，不是整次连接的时长：
 *   一只耳先没电时，它的记录会比连接提前结束
 * @param rateStartAt 测速区间起点，与起始/结束电量一起说明“满电续航”是按哪一段算的
 * @param rateDrop 测速区间内的净下降；换主耳、回充后的那一段不与它相加
 * @param rateWindowMinutes 测速区间时长
 * @param levelStep 这一行的上报精度（相邻两次不同电量的常见步进）；10 表示 10% 一档，满电续航只能作参考
 * @param fullChargeStart 是否从 100% 开始测；99% 起测会把首个档位剩下的时间算进续航
 * @param terminal 终止方式：低电关机、中途断开、仍在连接
 * @param reasons 不能直接验收的原因，为空表示这一行可以当验收依据；见 `evaluateSession`
 */
data class BatterySessionRow(
    val name: String,
    val mac: String,
    val channel: BatteryChannel,
    val primaryEars: List<BatteryChannel>,
    val connectedAt: Long,
    val endedAt: Long,
    val ended: Boolean,
    val durationMinutes: Double,
    val startLevel: Int?,
    val endLevel: Int?,
    val consumed: Int?,
    val ratePerHour: Double?,
    val fullRuntimeHours: Double?,
    val sampleCount: Int,
    val rateStartAt: Long?,
    val rateEndAt: Long?,
    val rateDrop: Int?,
    val rateWindowMinutes: Double?,
    val levelStep: Int? = null,
    val fullChargeStart: Boolean = false,
    val terminal: SessionTerminal = SessionTerminal.UNKNOWN,
    val reasons: List<String> = emptyList()
)

/**
 * 导出“耳机电量明细”表的一行：一条带电量的记录。
 *
 * @param level 系统上报的耳机电量，保持原始值（与“连接记录”一致）；主耳切换、上报停更可以在这里直接看到
 * @param primaryEar 这条记录的系统上报跟的是哪只耳朵
 * @param masterLevel 主耳这一时刻的电量，也就是“电量统计”里系统上报一行实际采用的数；
 *   没有左右耳数据时与 [level] 相同
 */
data class HeadsetSampleRow(
    val name: String,
    val mac: String,
    val connectedAt: Long,
    val timestamp: Long,
    val minutesSinceConnect: Double,
    val level: Int?,
    val volume: Int,
    val isPlaying: Boolean,
    val leftLevel: Int? = null,
    val rightLevel: Int? = null,
    val caseLevel: Int? = null,
    val primaryEar: BatteryChannel? = null,
    val primaryEarSource: MasterEarSource? = null,
    val masterLevel: Int? = null
)

data class BatteryExport(
    val sessions: List<BatterySessionRow>,
    val samples: List<HeadsetSampleRow>
)

/**
 * 按设备、按连接整理耳机电量，供导出使用；没有任何电量的连接（如车机）不输出。
 *
 * 统计按来源分行：每个来源单独切分测速，互不影响；连接与断开对所有来源相同，各来源的连接边界一致。
 *
 * 系统上报只跟主耳：主耳换人后系统上报会从一只耳的低电量跳到另一只的较高电量，
 * 不先归一到主耳就会把两只耳机的消耗加在一起（实测累计消耗 116%、满电续航短 1.5 小时）。
 *
 * @param records 任意顺序，可包含多台设备
 * @param now 导出时间；仍在连接中的那一段以它为结束时间
 */
fun buildBatteryExport(records: List<RecordInfo>, now: Long? = null): BatteryExport {
    val sessions = mutableListOf<BatterySessionRow>()
    val samples = mutableListOf<HeadsetSampleRow>()
    records.groupBy { it.mac }.forEach { (mac, deviceRecords) ->
        val ordered = deviceRecords.sortedWith(compareBy<RecordInfo> { it.timestamp }.thenBy { it.id })
        val name = ordered.last().name
        val rawReadings = ordered.map { it.toBatteryReading() }
        // 主耳逐条推断一次（含分段回填），三处共用：系统上报取值、统计行的主耳、明细行的主耳
        val masterDecisions = masterEarDecisionsOf(rawReadings)
        // 明细表保留原始系统上报值（与“连接记录”一致），只补上主耳与判定依据；统计才换成主耳的电量
        val readings = rawReadings.mapIndexed { index, reading ->
            val decision = masterDecisions[index]
            reading.copy(primaryEar = decision.ear, primaryEarSource = decision.source)
        }
        val headsetReadings = readings.map { it.withMasterLevel(it.primaryEar) }
        // 统计行按“系统上报、左耳、右耳”的顺序，与只有系统电量的旧导出保持一致的首行
        val channels = availableChannels(rawReadings).sortedBy { it != BatteryChannel.HEADSET }
        val perChannel = channels.associateWith { channel ->
            val channelReadings = if (channel == BatteryChannel.HEADSET) headsetReadings else readings
            splitBatterySessions(channelReadings.map { it.forChannel(channel) }, now)
        }
        val baseSessions = splitBatterySessions(readings, now)
        baseSessions.forEachIndexed { index, session ->
            channels.forEach { channel ->
                val channelSession = perChannel.getValue(channel).getOrNull(index) ?: return@forEach
                if (channelSession.headset.isEmpty()) return@forEach
                val stats = computeDrainStats(
                    segments = listOf(channelSession.headset),
                    tail = channelSession.powerOffTail()
                )
                // 判定与“满电续航”用同一段读数、同一段测速区间，表里两列不会互相矛盾
                val acceptance = evaluateSession(
                    levels = channelSession.headset.map { it.level },
                    ended = channelSession.ended,
                    endLevel = stats?.endLevel,
                    rateWindowMinutes = stats?.let { minutes(it.rateWindowMillis) }
                )
                sessions += BatterySessionRow(
                    name = name,
                    mac = mac,
                    channel = channel,
                    // 只有系统上报一行有主耳：左耳、右耳本来就是它自己
                    primaryEars = channelSession.masterEars.takeIf { channel == BatteryChannel.HEADSET }.orEmpty(),
                    connectedAt = channelSession.connectedAt,
                    endedAt = channelSession.endTime,
                    ended = channelSession.ended,
                    // 这个来源自己的首末电量记录，而不是整次连接：一只耳先没电时它的记录提前结束
                    durationMinutes = minutes(
                        (channelSession.headset.last().timestamp - channelSession.headset.first().timestamp)
                            .coerceAtLeast(0L)
                    ),
                    startLevel = stats?.startLevel,
                    endLevel = stats?.endLevel,
                    consumed = stats?.consumed,
                    ratePerHour = stats?.ratePerHour?.let(::oneDecimal),
                    fullRuntimeHours = stats?.estimatedFullRuntimeMillis?.let { oneDecimal(it / HOUR_MILLIS) },
                    sampleCount = channelSession.headset.size,
                    rateStartAt = stats?.rateStartTime,
                    rateEndAt = stats?.rateEndTime,
                    rateDrop = stats?.rateDrop,
                    rateWindowMinutes = stats?.let { minutes(it.rateWindowMillis) },
                    levelStep = acceptance.levelStep,
                    fullChargeStart = acceptance.fullChargeStart,
                    terminal = acceptance.terminal,
                    reasons = acceptance.reasons
                )
            }
            session.readings.forEach { reading ->
                val levels = BatteryChannel.entries.associateWith { reading.levelOf(it) }
                if (levels.values.all { it == null } && reading.caseLevel == null) return@forEach
                samples += HeadsetSampleRow(
                    name = name,
                    mac = mac,
                    connectedAt = session.connectedAt,
                    timestamp = reading.timestamp,
                    minutesSinceConnect = minutes(reading.timestamp - session.connectedAt),
                    level = levels[BatteryChannel.HEADSET],
                    volume = reading.volume,
                    isPlaying = reading.isPlaying,
                    leftLevel = levels[BatteryChannel.LEFT],
                    rightLevel = levels[BatteryChannel.RIGHT],
                    caseLevel = reading.caseLevel,
                    primaryEar = reading.primaryEar,
                    primaryEarSource = reading.primaryEarSource,
                    // 与 withMasterLevel 同一口径：主耳电量优先，没有左右耳数据时就是系统上报值
                    masterLevel = reading.primaryEar?.let(reading::levelOf) ?: reading.headsetLevel
                )
            }
        }
    }
    return BatteryExport(sessions, samples)
}

private fun minutes(millis: Long): Double = oneDecimal(millis / 60_000.0)

private fun oneDecimal(value: Double): Double = (value * 10).roundToLong() / 10.0

private const val HOUR_MILLIS = 3_600_000.0
