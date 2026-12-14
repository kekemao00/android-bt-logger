package com.xingkeqi.btlogger.data

import com.xingkeqi.btlogger.domain.battery.BatteryChannel
import com.xingkeqi.btlogger.domain.battery.BatteryReading
import com.xingkeqi.btlogger.domain.battery.DeviceBatteryHistory
import com.xingkeqi.btlogger.domain.battery.ReadingKind

/**
 * 多设备耳机电量对比只需要的字段，不查询编解码、UUID 等大字段。
 */
data class BatteryRecordRow(
    val mac: String,
    val name: String,
    val id: Int,
    val timestamp: Long,
    val eventType: String,
    val headsetBatteryLevel: Int,
    val volume: Int,
    val isPlaying: Boolean
)

fun readingKindOf(eventType: String): ReadingKind = when (eventType) {
    RecordEventType.CONNECTED -> ReadingKind.SESSION_START
    RecordEventType.DISCONNECTED -> ReadingKind.SESSION_END
    else -> ReadingKind.SAMPLE
}

fun RecordInfo.toBatteryReading(): BatteryReading = BatteryReading(
    timestamp = timestamp,
    kind = readingKindOf(eventType),
    headsetLevel = headsetBatteryLevel.takeIf { it in 0..100 },
    volume = volume,
    isPlaying = isPlaying == 1,
    leftLevel = leftBatteryLevel.takeIf { it in 0..100 },
    rightLevel = rightBatteryLevel.takeIf { it in 0..100 },
    caseLevel = caseBatteryLevel.takeIf { it in 0..100 },
    // 测试固件的主从字节是权威信息；正式版固件没有，由电量比对推断
    primaryEar = primaryEar()
)

fun BatteryRecordRow.toBatteryReading(): BatteryReading = BatteryReading(
    timestamp = timestamp,
    kind = readingKindOf(eventType),
    headsetLevel = headsetBatteryLevel.takeIf { it in 0..100 },
    volume = volume,
    isPlaying = isPlaying
)

/**
 * 按设备分组；[this] 需按时间升序（DAO 已排序），设备名取最新一条
 */
fun List<BatteryRecordRow>.toDeviceHistories(): List<DeviceBatteryHistory> =
    groupBy { it.mac }.map { (mac, rows) ->
        DeviceBatteryHistory(
            key = mac,
            name = rows.last().name,
            readings = rows.map { it.toBatteryReading() }
        )
    }

/**
 * 历史记录里一条“电量更新”中某个来源相对上一档的变化。
 *
 * @param previousLevel 上一档电量
 * @param heldMillis 上一档从首次记录到这次变化持续的时长
 */
data class LevelChange(val previousLevel: Int, val heldMillis: Long)

/**
 * 主耳从一只换到另一只。
 *
 * @param from 本次连接里上一次已知的主耳，[BatteryChannel.LEFT] 或 [BatteryChannel.RIGHT]
 */
data class PrimaryChange(val from: BatteryChannel, val to: BatteryChannel)

/**
 * 一条“电量更新”里各来源的变化；没有变化的来源为 null。
 *
 * @param primary 这条记录里主耳换了一只；只有带主从信息的测试固件才会有
 */
data class RecordLevelChanges(
    val headset: LevelChange? = null,
    val left: LevelChange? = null,
    val right: LevelChange? = null,
    val primary: PrimaryChange? = null
)

/**
 * 这条记录里的主耳：恰好一只耳机报为主耳时才算；没有主从信息或两只都报主耳（数据异常）时为 null。
 */
fun RecordInfo.primaryEar(): BatteryChannel? {
    val leftPrimary = leftEarbudRole == EARBUD_ROLE_PRIMARY
    val rightPrimary = rightEarbudRole == EARBUD_ROLE_PRIMARY
    return when {
        leftPrimary && !rightPrimary -> BatteryChannel.LEFT
        rightPrimary && !leftPrimary -> BatteryChannel.RIGHT
        else -> null
    }
}

/**
 * 为每条“电量更新”找出系统上报、左耳、右耳各自之前的那一档电量与持续时长，按记录 id 索引。
 *
 * Why: 只在电量变化时记录后，历史列表里每条电量记录就是一次跳档；直接写出
 * “左耳 80% → 70% · 上一档持续 34 分”，测试同事不用再上下比对相邻两条。
 * 每次连接单独计算，不跨断开比较；电量没变的旧采样记录（改版前的定时采样）不产生条目。
 *
 * @param records 同一台设备的记录，任意顺序
 */
fun recordLevelChanges(records: List<RecordInfo>): Map<Int, RecordLevelChanges> {
    val sorted = records.sortedWith(compareBy<RecordInfo> { it.timestamp }.thenBy { it.id })
    val headset = levelChanges(sorted, resetOnUnknown = false) { it.headsetBatteryLevel }
    val left = levelChanges(sorted, resetOnUnknown = true) { it.leftBatteryLevel }
    val right = levelChanges(sorted, resetOnUnknown = true) { it.rightBatteryLevel }
    val primary = primaryChanges(sorted)
    return (headset.keys + left.keys + right.keys + primary.keys).associateWith { id ->
        RecordLevelChanges(headset = headset[id], left = left[id], right = right[id], primary = primary[id])
    }
}

/**
 * 主耳切换：与本次连接里上一次已知的主耳不同即算一次，断开后重新开始。
 *
 * Why: 主耳负责与手机通信、耗电更多，测试同事要知道掉电变快是不是因为换了主耳。
 * 不知道主从的记录（正式版固件、两只都放回充电仓、读取通道断开）直接跳过、不清空上一次的主耳：
 * 通道断开重连后主耳没变就不算切换；中间换了也照实记下，只是切换时刻取重新读到的那一刻。
 *
 * @param sorted 按时间升序
 */
private fun primaryChanges(sorted: List<RecordInfo>): Map<Int, PrimaryChange> {
    val changes = HashMap<Int, PrimaryChange>()
    var primary: BatteryChannel? = null
    sorted.forEach { record ->
        val current = record.primaryEar()
        val previous = primary
        if (current != null && previous != null && current != previous && record.eventType == RecordEventType.BATTERY_CHANGED) {
            changes[record.id] = PrimaryChange(from = previous, to = current)
        }
        if (current != null) primary = current
        if (record.eventType == RecordEventType.DISCONNECTED) primary = null
    }
    return changes
}

/**
 * @param sorted 按时间升序
 * @param resetOnUnknown 读到未知即重新开始比较。Why: 左右耳未知表示放回了充电仓或读取通道断开，
 *   取出后的电量与放回前比较、把仓里的时间算作上一档的持续时长都会误导；系统上报的未知只是还没上报，沿用上一档
 */
private fun levelChanges(
    sorted: List<RecordInfo>,
    resetOnUnknown: Boolean,
    levelOf: (RecordInfo) -> Int
): Map<Int, LevelChange> {
    val changes = HashMap<Int, LevelChange>()
    var level: Int? = null
    var since = 0L
    sorted.forEach { record ->
        val current = levelOf(record).takeIf { it in 0..100 }
        if (current == null && resetOnUnknown) level = null
        val previous = level
        if (current != null && current != previous) {
            if (previous != null && record.eventType == RecordEventType.BATTERY_CHANGED) {
                changes[record.id] = LevelChange(previousLevel = previous, heldMillis = record.timestamp - since)
            }
            level = current
            since = record.timestamp
        }
        if (record.eventType == RecordEventType.DISCONNECTED) level = null
    }
    return changes
}
