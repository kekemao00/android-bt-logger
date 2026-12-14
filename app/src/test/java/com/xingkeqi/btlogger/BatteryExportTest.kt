package com.xingkeqi.btlogger

import com.xingkeqi.btlogger.data.DEVICE_BATTERY_LEVEL_UNKNOWN
import com.xingkeqi.btlogger.data.DeviceInfo
import com.xingkeqi.btlogger.data.EARBUD_ROLE_PRIMARY
import com.xingkeqi.btlogger.data.EARBUD_ROLE_SECONDARY
import com.xingkeqi.btlogger.domain.battery.BatteryChannel
import com.xingkeqi.btlogger.domain.battery.SessionTerminal
import com.xingkeqi.btlogger.data.RecordEventType
import com.xingkeqi.btlogger.data.RecordInfo
import com.xingkeqi.btlogger.data.buildBatteryExport
import com.xingkeqi.btlogger.data.parseExportedRows
import com.xingkeqi.btlogger.utils.TestProfile
import com.xingkeqi.btlogger.utils.readExportSheet
import com.xingkeqi.btlogger.utils.saveDataToSheet
import jxl.Workbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class BatteryExportTest {

    private val t0 = 1_700_000_000_000L
    private val minute = 60_000L

    private fun record(id: Int, mac: String, at: Long, event: String, headset: Int) = RecordInfo(
        id = id,
        mac = mac,
        name = if (mac == BUDS) "Buds" else "Car",
        timestamp = at,
        connectState = if (event == RecordEventType.DISCONNECTED) 0 else 2,
        batteryLevel = DEVICE_BATTERY_LEVEL_UNKNOWN,
        headsetBatteryLevel = headset,
        eventType = event,
        volume = 60
    )

    private val records = listOf(
        record(1, BUDS, t0, RecordEventType.CONNECTED, 100),
        record(2, BUDS, t0 + 30 * minute, RecordEventType.BATTERY_CHANGED, 90),
        record(3, BUDS, t0 + 40 * minute, RecordEventType.CODEC_CHANGED, 90),
        record(4, BUDS, t0 + 60 * minute, RecordEventType.BATTERY_CHANGED, 80),
        record(5, BUDS, t0 + 70 * minute, RecordEventType.DISCONNECTED, 80),
        // 车机不上报电量，不应出现在电量统计里
        record(6, CAR, t0, RecordEventType.CONNECTED, DEVICE_BATTERY_LEVEL_UNKNOWN),
        record(7, CAR, t0 + 10 * minute, RecordEventType.DISCONNECTED, DEVICE_BATTERY_LEVEL_UNKNOWN)
    ).shuffled(java.util.Random(3))

    @Test
    fun buildBatteryExport_summarisesEachHeadsetSession() {
        val export = buildBatteryExport(records)

        val session = export.sessions.single()
        assertEquals(BUDS, session.mac)
        assertEquals(t0, session.connectedAt)
        assertTrue(session.ended)
        assertEquals(70.0, session.durationMinutes, 1e-9)
        assertEquals(100, session.startLevel)
        assertEquals(80, session.endLevel)
        assertEquals(20, session.consumed)
        // 测速区间：90%（30 分）→ 80%（60 分）
        assertEquals(20.0, session.ratePerHour!!, 1e-9)
        assertEquals(5.0, session.fullRuntimeHours!!, 1e-9)
        assertEquals(5, session.sampleCount)
        // 可验收判定：从满电开始但只测到 80%，且系统上报 10% 一档
        assertEquals(10, session.levelStep)
        assertTrue(session.fullChargeStart)
        assertEquals(SessionTerminal.INTERRUPTED, session.terminal)
        assertEquals(listOf("未测到低电关机(80%)", "10% 一档上报"), session.reasons)

        assertEquals(listOf(0.0, 30.0, 40.0, 60.0, 70.0), export.samples.map { it.minutesSinceConnect })
        assertEquals(listOf(100, 90, 90, 80, 80), export.samples.map { it.level })
    }

    @Test
    fun buildBatteryExport_infersPowerOffAtLastBand() {
        // Clip2 类场景：只有系统上报、10% 一档，断开前最后一条就是 10%——耳机是用完这一档才关机的
        val clip = listOf(
            record(1, BUDS, t0, RecordEventType.CONNECTED, 100),
            record(2, BUDS, t0 + 24 * minute, RecordEventType.BATTERY_CHANGED, 90),
            record(3, BUDS, t0 + 48 * minute, RecordEventType.BATTERY_CHANGED, 80),
            record(4, BUDS, t0 + 72 * minute, RecordEventType.BATTERY_CHANGED, 70),
            record(5, BUDS, t0 + 96 * minute, RecordEventType.BATTERY_CHANGED, 60),
            record(6, BUDS, t0 + 120 * minute, RecordEventType.BATTERY_CHANGED, 50),
            record(7, BUDS, t0 + 144 * minute, RecordEventType.BATTERY_CHANGED, 40),
            record(8, BUDS, t0 + 168 * minute, RecordEventType.BATTERY_CHANGED, 30),
            record(9, BUDS, t0 + 192 * minute, RecordEventType.BATTERY_CHANGED, 20),
            record(10, BUDS, t0 + 216 * minute, RecordEventType.BATTERY_CHANGED, 10),
            record(11, BUDS, t0 + 239 * minute, RecordEventType.DISCONNECTED, 10)
        )

        val session = buildBatteryExport(clip).sessions.single()

        assertEquals(SessionTerminal.POWER_OFF_INFERRED, session.terminal)
        assertEquals("低电关机(按档位推断)", session.terminal.label)
        // 测速区间算到断开（239 分）、末档按满档补回，净降 100%：满电续航就是这 239 分钟，约 4.0 小时
        assertEquals(100, session.rateDrop)
        assertEquals(239.0, session.rateWindowMinutes!!, 1e-9)
        assertEquals(t0 + 239 * minute, session.rateEndAt!!)
        assertEquals(4.0, session.fullRuntimeHours!!, 1e-9)
        assertEquals(listOf("按最后档位推断关机", "10% 一档上报"), session.reasons)
    }

    @Test
    fun saveDataToSheet_splitsLargeTablesAndReadsThemBack() {
        val dir = Files.createTempDirectory("export").toFile()
        val file = saveDataToSheet(
            dir,
            DeviceInfo(name = "全部设备"),
            records,
            testProfile = TestProfile(sampleId = "S1-03", firmwareVersion = "1.2.3", volumePercent = 60),
            appVersion = "9.9.9",
            maxRowsPerSheet = 3
        )

        val workbook = Workbook.getWorkbook(file)
        try {
            // “测试信息”是封面页，放在最前，且不随数据表拆表
            assertEquals(
                listOf("测试信息", "连接记录", "连接记录 2", "连接记录 3", "电量统计", "耳机电量明细", "耳机电量明细 2"),
                workbook.sheetNames.toList()
            )
            val info = workbook.getSheet("测试信息")
            val infoValues = (1 until info.rows).associate { info.getCell(0, it).contents to info.getCell(1, it).contents }
            assertEquals("S1-03", infoValues["样机编号"])
            assertEquals("1.2.3", infoValues["固件版本"])
            assertEquals("60%", infoValues["设定音量"])
            assertEquals("9.9.9", infoValues["App 版本"])
            assertEquals("系统上报", infoValues["电量来源"])
            assertEquals("7", infoValues["记录条数"])

            val stats = workbook.getSheet("电量统计")
            val headers = (0 until stats.columns).map { stats.getCell(it, 0).contents }
            assertEquals("系统上报", stats.getCell(headers.indexOf("电量来源"), 1).contents)
            assertEquals("20", stats.getCell(headers.indexOf("累计消耗(%)"), 1).contents)
            assertEquals("20", stats.getCell(headers.indexOf("平均掉电(%/小时)"), 1).contents)
            // 测速区间写进表里，手算时能直接对上：100%（连接时）→ 80%（60 分）
            assertEquals("60", stats.getCell(headers.indexOf("测速区间(分钟)"), 1).contents)
            // 可验收四列：上报精度、起始是否满电、终止方式、不能验收的原因（为空即可直接验收）
            assertEquals("10", stats.getCell(headers.indexOf("上报精度(%)"), 1).contents)
            assertEquals("是", stats.getCell(headers.indexOf("起始满电"), 1).contents)
            assertEquals("中途断开", stats.getCell(headers.indexOf("终止方式"), 1).contents)
            assertEquals("未测到低电关机(80%)；10% 一档上报", stats.getCell(headers.indexOf("参考原因"), 1).contents)
        } finally {
            workbook.close()
        }

        val (header, rows) = file.inputStream().use { readExportSheet(it) }
        assertTrue("手机电量" !in header)
        val imported = parseExportedRows(header, rows)
        assertEquals(records.size, imported.size)
        assertEquals(
            records.filter { it.mac == BUDS }.map { it.headsetBatteryLevel }.sorted(),
            imported.filter { it.record.deviceMac == BUDS }.map { it.record.headsetBatteryLevel }.sorted()
        )
        // 样机编号进文件名，测试同事按样机归档时不用打开文件
        assertTrue(file.name.contains("S1-03"))
        dir.deleteRecursively()
    }

    /** SOUNDPEATS 私有协议读到左右耳与充电仓电量；系统上报跟着左耳 */
    private fun earbudRecord(id: Int, at: Long, event: String, headset: Int, left: Int, right: Int, case: Int = -1) =
        record(id, BUDS, t0 + at * minute, event, headset).copy(
            leftBatteryLevel = left,
            rightBatteryLevel = right,
            caseBatteryLevel = case
        )

    private val earbudRecords = listOf(
        earbudRecord(11, 0, RecordEventType.CONNECTED, 100, -1, -1),
        earbudRecord(12, 1, RecordEventType.BATTERY_CHANGED, 100, 100, 100, 60),
        earbudRecord(13, 20, RecordEventType.BATTERY_CHANGED, 95, 95, 100, 60),
        earbudRecord(14, 30, RecordEventType.BATTERY_CHANGED, 95, 95, 95, 60),
        earbudRecord(15, 40, RecordEventType.BATTERY_CHANGED, 90, 90, 95, 60)
            .copy(leftEarbudRole = EARBUD_ROLE_PRIMARY, rightEarbudRole = EARBUD_ROLE_SECONDARY),
        earbudRecord(16, 60, RecordEventType.BATTERY_CHANGED, 90, 90, 90, 60)
            .copy(leftEarbudRole = EARBUD_ROLE_SECONDARY, rightEarbudRole = EARBUD_ROLE_PRIMARY),
        earbudRecord(17, 70, RecordEventType.DISCONNECTED, 90, 90, 90, 60)
    ).shuffled(java.util.Random(5))

    @Test
    fun buildBatteryExport_splitsStatsByChannel() {
        val export = buildBatteryExport(earbudRecords)

        assertEquals(listOf(BatteryChannel.HEADSET, BatteryChannel.LEFT, BatteryChannel.RIGHT), export.sessions.map { it.channel })
        // 都是从满电开始，满电保持段计入；左耳 100%（1 分）→ 90%（40 分），右耳 100%（1 分）→ 90%（60 分）
        assertEquals(listOf(15.0, 15.4, 10.2), export.sessions.map { it.ratePerHour })
        assertEquals(listOf(7, 6, 6), export.sessions.map { it.sampleCount })

        val first = export.samples.first()
        assertEquals(100, first.level)
        assertNull(first.leftLevel)
        assertNull(first.caseLevel)
        assertEquals(listOf(100, 95, 95, 90, 90, 90), export.samples.mapNotNull { it.leftLevel })
        assertEquals(listOf(100, 100, 95, 95, 90, 90), export.samples.mapNotNull { it.rightLevel })
        assertEquals(60, export.samples.last().caseLevel)
    }

    @Test
    fun buildBatteryExport_masterEarSwitchDoesNotDoubleCount() {
        // 系统上报先跟左耳，左耳掉到 5% 后换右耳（还有 40%）：不归一到主耳，这段会被算成 100% → 35% 的掉电
        fun earbud(id: Int, at: Long, event: String, headset: Int, left: Int?, right: Int?) =
            record(id, BUDS, t0 + at * minute, event, headset).copy(
                leftBatteryLevel = left ?: -1,
                rightBatteryLevel = right ?: -1
            )

        val records = listOf(
            earbud(21, 0, RecordEventType.CONNECTED, 100, 100, 100),
            earbud(22, 60, RecordEventType.BATTERY_CHANGED, 60, 60, 90),
            earbud(23, 120, RecordEventType.BATTERY_CHANGED, 20, 20, 80),
            earbud(24, 180, RecordEventType.BATTERY_CHANGED, 5, 5, 70),
            // 换主耳：系统上报跳到右耳的 70%
            earbud(25, 210, RecordEventType.BATTERY_CHANGED, 70, 1, 70),
            earbud(26, 240, RecordEventType.BATTERY_CHANGED, 68, null, 68)
        )

        val export = buildBatteryExport(records)
        val system = export.sessions.first { it.channel == BatteryChannel.HEADSET }

        assertEquals(listOf(BatteryChannel.LEFT, BatteryChannel.RIGHT), system.primaryEars)
        // 净消耗是首末之差（100 → 68），不再出现 95 + 2 = 97 这种把两只耳机加起来的数
        assertEquals(32, system.consumed)
        // 速率只取最长的连续下降段：100%（0 分）→ 5%（180 分），95% / 3 小时 = 31.7%/h
        assertEquals(31.7, system.ratePerHour!!, 1e-9)
        assertEquals(3.2, system.fullRuntimeHours!!, 1e-9)
        assertEquals(BatteryChannel.LEFT, export.samples[0].primaryEar)
        assertEquals(BatteryChannel.RIGHT, export.samples[4].primaryEar)
        // 明细表保留原始系统上报值，与“连接记录”一致；只有“电量统计”换成主耳的电量
        assertEquals(listOf(100, 60, 20, 5, 70, 68), export.samples.map { it.level })
        // 主耳电量列就是统计实际采用的数，换主耳那一刻从 5% 换成右耳的 70%
        assertEquals(listOf(100, 60, 20, 5, 70, 68), export.samples.map { it.masterLevel })
    }

    @Test
    fun saveDataToSheet_roundTripsEarbudLevels() {
        val dir = Files.createTempDirectory("export-earbuds").toFile()
        val file = saveDataToSheet(dir, DeviceInfo(name = "Buds"), earbudRecords)

        val workbook = Workbook.getWorkbook(file)
        try {
            val stats = workbook.getSheet("电量统计")
            assertEquals(listOf("系统上报", "左耳", "右耳"), (1..3).map { stats.getCell(2, it).contents })
        } finally {
            workbook.close()
        }

        val (header, rows) = file.inputStream().use { readExportSheet(it) }
        val imported = parseExportedRows(header, rows).map { it.record }.sortedBy { it.timestamp }
        val expected = earbudRecords.sortedBy { it.timestamp }
        assertEquals(expected.map { it.leftBatteryLevel }, imported.map { it.leftBatteryLevel })
        assertEquals(expected.map { it.rightBatteryLevel }, imported.map { it.rightBatteryLevel })
        assertEquals(expected.map { it.caseBatteryLevel }, imported.map { it.caseBatteryLevel })
        assertEquals(expected.map { it.leftEarbudRole }, imported.map { it.leftEarbudRole })
        assertEquals(expected.map { it.rightEarbudRole }, imported.map { it.rightEarbudRole })
        dir.deleteRecursively()
    }

    private companion object {
        const val BUDS = "AA:BB:CC:DD:EE:01"
        const val CAR = "AA:BB:CC:DD:EE:02"
    }
}
