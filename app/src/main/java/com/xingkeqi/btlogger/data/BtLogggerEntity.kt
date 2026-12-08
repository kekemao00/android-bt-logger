package com.xingkeqi.btlogger.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey

const val CODEC_LIST_UNAVAILABLE = "不可用"
const val CODEC_UNKNOWN = "未知"
const val BLUETOOTH_VERSION_UNKNOWN = "未知"
const val DEVICE_BATTERY_LEVEL_UNKNOWN = -1

/** 左右耳主从，取值与测试固件电量回复里的主从字节一致；-1 表示未知（正式版固件不上报、该耳不在线或未开启读取） */
const val EARBUD_ROLE_UNKNOWN = -1
const val EARBUD_ROLE_SECONDARY = 0
const val EARBUD_ROLE_PRIMARY = 1

object RecordEventType {
    const val CONNECTED = "CONNECTED"
    const val DISCONNECTED = "DISCONNECTED"
    const val CODEC_CHANGED = "CODEC_CHANGED"
    const val BATTERY_CHANGED = "BATTERY_CHANGED"
}

data class DeviceInfo(
    val mac: String = "",
    val name: String = "",
    val deviceType: Int = -1,
    val bluetoothVersion: String = BLUETOOTH_VERSION_UNKNOWN,
    val uuids: String = "",
    val latestPhoneSupportedCodecs: String = CODEC_LIST_UNAVAILABLE,
    val latestNegotiableCodecs: String = CODEC_LIST_UNAVAILABLE,
    val latestActiveCodec: String = CODEC_UNKNOWN,
    val firstRecordTime: Long = 0,
    val lastRecordTime: Long = 0,
    /**
     * 本次连接的开始时间：最近一次断开之后的第一条连接记录。
     *
     * Why: 电量、编解码采样也会刷新 lastRecordTime，用它计算“已连接时长”会在每次采样后归零；
     * 取最早的连接记录还能避免服务重建时补写的连接记录把时长重置。未连接或无连接记录时为 null。
     */
    val connectedSince: Long? = null,
    val connectState: Int = 0
)

data class RecordInfo(
    val id: Int = -1,
    // mac 地址
    val mac: String = "",
    val name: String = "",
    // 时间戳
    val timestamp: Long = 0,
    // 连接状态 0 未连接，1 已连接
    val connectState: Int = 0,
    // 音量
    val volume: Int = 0,
    //  播放状态（0：未播放，1：正在播放）
    val isPlaying: Int = 0,
    // 手机电量（0~100）；只记录耳机电量后新记录固定为 -1，仅旧记录与导入数据有值
    val batteryLevel: Int = 0,
    // 耳机电量（0~100，-1 表示当前机型或链路未上报）
    val headsetBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    // SOUNDPEATS 私有协议读到的左耳、右耳与充电仓电量（1~100，-1 表示未开启读取或该部分不在线）
    val leftBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    val rightBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    val caseBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    // 左耳、右耳当时是主耳还是从耳（见 EARBUD_ROLE_*），只有测试固件上报
    val leftEarbudRole: Int = EARBUD_ROLE_UNKNOWN,
    val rightEarbudRole: Int = EARBUD_ROLE_UNKNOWN,
    val eventType: String = RecordEventType.CONNECTED,
    val phoneSupportedCodecs: String = CODEC_LIST_UNAVAILABLE,
    val negotiableCodecs: String = CODEC_LIST_UNAVAILABLE,
    val activeCodec: String = CODEC_UNKNOWN,

    val deviceType: Int = -1,
    val bluetoothVersion: String = BLUETOOTH_VERSION_UNKNOWN,
    val uuids: String = "",
    val bondState: Int = -1,
    val rssi: Short = -1,
    val alias: String = "",
) {
    /**
     * 上次记录的时间
     */
    var lastRecordTime: Long? = 0L

    /**
     * 连接总时长
     */
    var totalConnectionTime: Long? = 0L

    /**
     * 断开总时长
     */
    var totalDisConnectionTime: Long? = 0L

    /**
     * 状态与上一条状态事件相同（例如连续两条“已断开”），即系统重复上报、状态并未变化。
     * 这类记录不计入连接/断开次数与时长。由 [buildRecordTimeline] 计算，不是查询列，Room 读取时忽略。
     */
    @Ignore
    var repeatsPreviousState: Boolean = false
}

/**
 * 创建 Device 表实体类
 *
 * @constructor Create empty Device entity
 */
@Entity(tableName = "devices")
data class Device(
    @PrimaryKey
    @ColumnInfo(name = "mac")
    val mac: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "bond_state")
    val bondState: Int,
    @ColumnInfo(name = "rssi")
    val rssi: Short?, // 可空：连接状态变化时无法获取 RSSI
    @ColumnInfo(name = "alias")
    val alias: String,
    @ColumnInfo(name = "device_type")
    val deviceType: Int,
    @ColumnInfo(name = "bluetooth_version")
    val bluetoothVersion: String = BLUETOOTH_VERSION_UNKNOWN,
    @ColumnInfo(name = "uuids")
    val uuids: String,
    @ColumnInfo(name = "latest_phone_supported_codecs")
    val latestPhoneSupportedCodecs: String = CODEC_LIST_UNAVAILABLE,
    @ColumnInfo(name = "latest_negotiable_codecs")
    val latestNegotiableCodecs: String = CODEC_LIST_UNAVAILABLE,
    @ColumnInfo(name = "latest_active_codec")
    val latestActiveCodec: String = CODEC_UNKNOWN,
    @ColumnInfo(name = "latest_codec_updated_at")
    val latestCodecUpdatedAt: Long = 0L
)

/**
 * 创建 ConnectionRecord 表实体类
 *
 * @constructor Create empty Connection record entity
 *
 * 第一次测试完了后，第二次重新测试： 结束前点击完成按钮，对已有的数据添加一个列 Int？ "历史标记"， 下次查询时过滤掉这个字段有值的，每次历史使用当时完成时的时间戳, 但是导出数据时可以导出当前设备下全部的
 */
@Entity(
    tableName = "device_connection_records",
    foreignKeys = [ForeignKey(
        entity = Device::class,
        parentColumns = ["mac"],
        childColumns = ["device_mac"],
        onDelete = ForeignKey.CASCADE // 级联删除：设备删除时自动删除关联记录
    )],
    indices = [Index(value = ["device_mac"])] // 外键字段添加索引提升查询性能
)
data class DeviceConnectionRecord(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    @ColumnInfo(name = "device_mac")
    val deviceMac: String,
    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
    @ColumnInfo(name = "connect_state")
    val connectState: Int,
    @ColumnInfo(name = "battery_level")
    val batteryLevel: Int,
    @ColumnInfo(name = "headset_battery_level")
    val headsetBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    @ColumnInfo(name = "volume")
    var volume: Int,
    @ColumnInfo(name = "is_playing")
    val isPlaying: Boolean,
    @ColumnInfo(name = "event_type")
    val eventType: String = RecordEventType.CONNECTED,
    @ColumnInfo(name = "phone_supported_codecs")
    val phoneSupportedCodecs: String = CODEC_LIST_UNAVAILABLE,
    @ColumnInfo(name = "negotiable_codecs")
    val negotiableCodecs: String = CODEC_LIST_UNAVAILABLE,
    @ColumnInfo(name = "active_codec")
    val activeCodec: String = CODEC_UNKNOWN,
    /**
     * SOUNDPEATS 私有协议读到的左耳、右耳与充电仓电量，-1 表示未知。
     *
     * Why: 系统蓝牙只上报一个电量（主耳），左右耳分开的电量只能通过厂商协议读取；
     * 默认值写进表结构，7 → 8 迁移给旧记录补列时保持未知，不必重建表。
     */
    @ColumnInfo(name = "left_battery_level", defaultValue = "-1")
    val leftBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    @ColumnInfo(name = "right_battery_level", defaultValue = "-1")
    val rightBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    @ColumnInfo(name = "case_battery_level", defaultValue = "-1")
    val caseBatteryLevel: Int = DEVICE_BATTERY_LEVEL_UNKNOWN,
    /**
     * 左耳、右耳当时是主耳还是从耳，见 [EARBUD_ROLE_PRIMARY]。
     *
     * Why: 实测左右耳掉电差异较大，主耳负责与手机通信、耗电更多，分析时要知道哪段时间谁是主耳；
     * 只有方案商的测试固件在电量回复里带这个信息，正式版固件与旧记录保持未知。8 → 9 迁移只需补列。
     */
    @ColumnInfo(name = "left_earbud_role", defaultValue = "-1")
    val leftEarbudRole: Int = EARBUD_ROLE_UNKNOWN,
    @ColumnInfo(name = "right_earbud_role", defaultValue = "-1")
    val rightEarbudRole: Int = EARBUD_ROLE_UNKNOWN
)
