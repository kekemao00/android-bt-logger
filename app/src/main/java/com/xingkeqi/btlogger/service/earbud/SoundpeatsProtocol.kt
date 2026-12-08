package com.xingkeqi.btlogger.service.earbud

import com.xingkeqi.btlogger.data.EARBUD_ROLE_PRIMARY
import com.xingkeqi.btlogger.data.EARBUD_ROLE_SECONDARY
import com.xingkeqi.btlogger.data.EARBUD_ROLE_UNKNOWN

/**
 * SOUNDPEATS App 读取左耳、右耳与充电仓电量所用的 SPP 私有协议（纯 Kotlin，不依赖 Android）。
 *
 * Why:
 * 系统蓝牙（HFP）只上报一个电量，SOUNDPEATS 耳机报的是主耳（通常是左耳），右耳与充电仓的电量只有厂商协议里有。
 * 帧格式、指令与解析规则照搬 SOUNDPEATS App（spv2 仓库）中已在这些耳机上使用的实现，不做额外假设：
 * - 帧：`FF 04 00 LEN 00 0A CMD_H CMD_L payload`，LEN 为 payload 字节数，无校验；
 * - 回复的指令是请求指令最高位置 1（0x0306 → 0x8306）；
 * - 电量回复 payload 为 `[状态][百分比]`，App 只读百分比、原样显示，充电仓回复还要求 payload 恰好 2 字节；
 * - 百分比为 0 时 App 视为该部分不在线（耳机放回充电仓或未连接），不显示。
 *
 * 主从字节：实测左右耳掉电差异较大，方案商的测试固件在左/右耳电量回复末尾追加 1 字节说明这只耳机当前是主耳还是从耳，
 * payload 变为 `[状态][百分比][主从]`（`0x00` 从耳、`0x01` 主耳），如左耳 100% 主耳 `FF 04 00 03 00 0A 83 06 00 64 01`。
 * 用哪种格式由耳机固件决定，正式版固件会去掉这个字节，因此两种都要支持：没有这个字节时主从为未知，其余规则不变。
 */
object SoundpeatsProtocol {

    /** 标准串口服务 UUID，SOUNDPEATS App 用它建立 RFCOMM 通道 */
    const val SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"

    const val CMD_LEFT_BATTERY = 0x0306
    const val CMD_RIGHT_BATTERY = 0x0307
    const val CMD_CASE_BATTERY = 0x0323

    /** 读取固件版本；App 建立通道后先发这一条作为握手，再查询电量 */
    const val CMD_FIRMWARE_VERSION = 0x0309

    /** 左/右耳电量回复第 3 个 payload 字节（测试固件才有）的取值 */
    const val ROLE_SECONDARY = 0x00
    const val ROLE_PRIMARY = 0x01
    private const val ROLE_INDEX = 2

    /** 帧头 8 字节：起始、版本、标记、长度、厂商 ID（2 字节）、指令（2 字节） */
    internal const val HEADER_SIZE = 8
    internal const val START_BYTE = 0xFF.toByte()
    private const val RESPONSE_FLAG = 0x8000
    private val VENDOR_ID = byteArrayOf(0x00, 0x0A)

    /** 一轮轮询依次查询的部位，与 App 的顺序一致 */
    val BATTERY_QUERIES: List<Pair<EarbudPart, Int>> = listOf(
        EarbudPart.LEFT to CMD_LEFT_BATTERY,
        EarbudPart.RIGHT to CMD_RIGHT_BATTERY,
        EarbudPart.CASE to CMD_CASE_BATTERY
    )

    /** 不带参数的请求帧，如左耳电量 `FF 04 00 00 00 0A 03 06` */
    fun request(command: Int): ByteArray =
        byteArrayOf(START_BYTE, 0x04, 0x00, 0x00) + VENDOR_ID + byteArrayOf((command shr 8).toByte(), command.toByte())

    /**
     * 是否按 SOUNDPEATS 协议读取。
     *
     * Why: 向不认识的 SPP 设备（车机、其他品牌耳机）发送厂商指令后果不可控，只对名称带 SOUNDPEATS 的耳机开放；
     * 名称含 QCY、Capsule3 的型号在 App 里走另一套 SDK，协议不同，同样排除。
     * 服务列表已知但没有串口服务时不支持；服务列表为空（系统还没取到）时允许尝试，连不上会自动退避。
     *
     * @param uuids 设备服务 UUID，逗号分隔
     */
    fun isSupported(name: String, uuids: String): Boolean {
        if (!name.contains("SOUNDPEATS", ignoreCase = true)) return false
        if (EXCLUDED_NAME_MARKERS.any { name.contains(it, ignoreCase = true) }) return false
        return uuids.isBlank() || uuids.contains(SPP_UUID, ignoreCase = true)
    }

    private val EXCLUDED_NAME_MARKERS = listOf("QCY", "Capsule3")

    /**
     * 解析电量回复，兼容带与不带主从字节的两种格式。
     *
     * @return 不是电量回复时为 null；是电量回复但数值无效或为 0（该部分不在线）时 [BatteryReply.level] 为 null
     */
    fun parseBatteryReply(frame: SoundpeatsFrame): BatteryReply? {
        val part = BATTERY_QUERIES.firstOrNull { (_, command) -> frame.command == (command or RESPONSE_FLAG) }?.first
            ?: return null
        val payload = frame.payload
        val raw = if (part == EarbudPart.CASE && payload.size != 2) null else payload.getOrNull(1)?.toInt()?.and(0xFF)
        val level = raw?.takeIf { it in 1..100 }
        // 主从只出现在左右耳回复里；该耳不在线时主从没有意义，一并视为未知
        val role = if (part == EarbudPart.CASE || level == null) null else roleOf(payload.getOrNull(ROLE_INDEX))
        return BatteryReply(part = part, level = level, role = role)
    }

    /** 不认识的取值按未知处理，不猜测 */
    private fun roleOf(byte: Byte?): EarbudRole? = when (byte?.toInt()?.and(0xFF)) {
        ROLE_PRIMARY -> EarbudRole.PRIMARY
        ROLE_SECONDARY -> EarbudRole.SECONDARY
        else -> null
    }
}

/** 电量所属部位 */
enum class EarbudPart { LEFT, RIGHT, CASE }

/** 这只耳机当前是主耳还是从耳；系统蓝牙（HFP）上报的是主耳的电量 */
enum class EarbudRole { PRIMARY, SECONDARY }

/** 写入记录表的取值，见 [EARBUD_ROLE_PRIMARY] */
fun EarbudRole?.toRoleCode(): Int = when (this) {
    EarbudRole.PRIMARY -> EARBUD_ROLE_PRIMARY
    EarbudRole.SECONDARY -> EARBUD_ROLE_SECONDARY
    null -> EARBUD_ROLE_UNKNOWN
}

/** 记录表里的取值还原为主从；未知或无法识别时为 null */
fun Int.toEarbudRole(): EarbudRole? = when (this) {
    EARBUD_ROLE_PRIMARY -> EarbudRole.PRIMARY
    EARBUD_ROLE_SECONDARY -> EarbudRole.SECONDARY
    else -> null
}

/**
 * 一条电量回复。
 *
 * @param level 1..100；null 表示该部分不在线或上报无效
 * @param role 主从；回复不带主从字节（正式版固件）、该部分不在线或是充电仓时为 null
 */
data class BatteryReply(val part: EarbudPart, val level: Int?, val role: EarbudRole? = null)

/**
 * 一帧完整数据。payload 用 List 保存，便于比较与测试。
 */
data class SoundpeatsFrame(val command: Int, val payload: List<Byte>)

/**
 * 从 RFCOMM 字节流中切出完整帧，规则与 SOUNDPEATS App 一致：
 * - 每次读到的数据先按 App 的做法修正已知型号的长度字段错误，见 [repairKnownLengthErrors]；
 * - 跳过非 0xFF 的字节，直到找到帧头；
 * - 按帧头里的长度切帧，数据不够时等待下一次读取；
 * - 数据不够、但后面已经出现下一个帧头（距离不小于帧头长度）时，按下一个帧头重新对齐，避免一帧长度字段写错卡住后面所有回复。
 *
 * 非线程安全，只在读取协程里使用。
 *
 * @param maxBufferBytes 未切出的残留数据上限，超过即丢弃，防止异常数据持续累积
 */
class SoundpeatsFrameParser(private val maxBufferBytes: Int = DEFAULT_MAX_BUFFER_BYTES) {

    private var buffer = ByteArray(0)

    fun feed(chunk: ByteArray, length: Int = chunk.size): List<SoundpeatsFrame> {
        if (length <= 0) return emptyList()
        buffer += repairKnownLengthErrors(chunk.copyOf(length))
        val frames = mutableListOf<SoundpeatsFrame>()
        var start = 0
        while (start < buffer.size) {
            if (buffer[start] != SoundpeatsProtocol.START_BYTE) {
                start++
                continue
            }
            if (start + LENGTH_INDEX >= buffer.size) break
            val expected = SoundpeatsProtocol.HEADER_SIZE + (buffer[start + LENGTH_INDEX].toInt() and 0xFF)
            val remaining = buffer.size - start
            if (remaining < expected) {
                val nextHeader = (start + 1 until buffer.size).firstOrNull { buffer[it] == SoundpeatsProtocol.START_BYTE }
                if (nextHeader != null && nextHeader - start >= SoundpeatsProtocol.HEADER_SIZE) {
                    frames += frameOf(start, nextHeader)
                    start = nextHeader
                    continue
                }
                break
            }
            frames += frameOf(start, start + expected)
            start += expected
        }
        buffer = buffer.copyOfRange(start, buffer.size)
        if (buffer.size > maxBufferBytes) buffer = ByteArray(0)
        return frames
    }

    /**
     * 修正个别型号回复里写错的长度字段，与 SOUNDPEATS App 的 `BluetoothDataSourceImpl` 对每次读到的数据所做的一致。
     * 只移植影响电量回复的两条（另两条只涉及固件版本回复，后者不解析，错位也会由重新对齐处理）：
     * - CyberGear（ATS3019DK12）：回复的长度写 0 但仍带 payload，按下一个帧头（或本次数据末尾）推算实际长度；
     * - Mini Pro HS：本次数据以 `FF 04 00 01 00 0A 83` 开头时，实际 payload 是 2 字节。
     *   App 无条件改为 2；这里额外要求第 10 字节存在且不是下一个帧头，真正只回 1 字节的型号（不支持充电仓电量）不会吞掉下一条回复。
     *
     * [data] 原地修改。
     */
    private fun repairKnownLengthErrors(data: ByteArray): ByteArray {
        var index = 0
        while (index <= data.size - SoundpeatsProtocol.HEADER_SIZE) {
            if (!isHeaderAt(data, index)) {
                index++
                continue
            }
            val payloadLength = data[index + LENGTH_INDEX].toInt() and 0xFF
            if (payloadLength == 0 && isVendorResponse(data, index) && index + SoundpeatsProtocol.HEADER_SIZE < data.size) {
                val payloadStart = index + SoundpeatsProtocol.HEADER_SIZE
                val nextHeader = (payloadStart until data.size).firstOrNull { isHeaderAt(data, it) } ?: data.size
                val derived = nextHeader - payloadStart
                if (derived in 1..0xFF) {
                    data[index + LENGTH_INDEX] = derived.toByte()
                    index = nextHeader
                    continue
                }
            }
            index += SoundpeatsProtocol.HEADER_SIZE + payloadLength
        }
        val miniProHs = data.size > SoundpeatsProtocol.HEADER_SIZE + 1 &&
            isHeaderAt(data, 0) &&
            (data[LENGTH_INDEX].toInt() and 0xFF) == 1 &&
            isVendorResponse(data, 0) &&
            !isHeaderAt(data, SoundpeatsProtocol.HEADER_SIZE + 1)
        if (miniProHs) data[LENGTH_INDEX] = 2
        return data
    }

    /** `FF 04 00` 帧头；不足 3 字节时不算 */
    private fun isHeaderAt(data: ByteArray, index: Int): Boolean =
        index + 2 < data.size &&
            data[index] == SoundpeatsProtocol.START_BYTE &&
            data[index + 1] == 0x04.toByte() &&
            data[index + 2] == 0x00.toByte()

    /** 厂商 ID `00 0A` 且指令高字节为 0x83（回复） */
    private fun isVendorResponse(data: ByteArray, index: Int): Boolean =
        data[index + 4] == 0x00.toByte() && data[index + 5] == 0x0A.toByte() && (data[index + 6].toInt() and 0xFF) == 0x83

    private fun frameOf(from: Int, to: Int): SoundpeatsFrame {
        val command = ((buffer[from + 6].toInt() and 0xFF) shl 8) or (buffer[from + 7].toInt() and 0xFF)
        return SoundpeatsFrame(command = command, payload = buffer.copyOfRange(from + SoundpeatsProtocol.HEADER_SIZE, to).toList())
    }

    private companion object {
        const val LENGTH_INDEX = 3
        const val DEFAULT_MAX_BUFFER_BYTES = 1024
    }
}

/**
 * 左耳、右耳与充电仓电量，以及左右耳的主从；null 表示未知（未读到、该部分不在线或未开启读取）。
 *
 * 主从参与相等比较：电量没变、只是主耳换了一只，也算一次变化，会写一条记录。
 */
data class EarbudLevels(
    val left: Int? = null,
    val right: Int? = null,
    val case: Int? = null,
    val leftRole: EarbudRole? = null,
    val rightRole: EarbudRole? = null
) {

    /** 只看电量：主从离不开电量，没有任何电量时主从也没有意义 */
    val isEmpty: Boolean get() = left == null && right == null && case == null

    fun with(reply: BatteryReply): EarbudLevels = when (reply.part) {
        EarbudPart.LEFT -> copy(left = reply.level, leftRole = reply.role)
        EarbudPart.RIGHT -> copy(right = reply.level, rightRole = reply.role)
        EarbudPart.CASE -> copy(case = reply.level)
    }

    companion object {
        val UNKNOWN = EarbudLevels()
    }
}
