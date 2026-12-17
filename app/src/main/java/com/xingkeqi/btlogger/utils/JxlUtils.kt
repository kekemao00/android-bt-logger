package com.xingkeqi.btlogger.utils

import android.bluetooth.BluetoothDevice
import com.blankj.utilcode.util.TimeUtils
import com.xingkeqi.btlogger.data.BLUETOOTH_VERSION_UNKNOWN
import com.xingkeqi.btlogger.data.CODEC_UNKNOWN
import com.xingkeqi.btlogger.data.DeviceInfo
import com.xingkeqi.btlogger.data.EARBUD_ROLE_PRIMARY
import com.xingkeqi.btlogger.data.EARBUD_ROLE_SECONDARY
import com.xingkeqi.btlogger.data.EXPORT_ROLE_PRIMARY
import com.xingkeqi.btlogger.data.EXPORT_ROLE_SECONDARY
import com.xingkeqi.btlogger.data.BatterySessionRow
import com.xingkeqi.btlogger.data.RecordEventType
import com.xingkeqi.btlogger.data.RecordInfo
import com.xingkeqi.btlogger.data.buildBatteryExport
import com.xingkeqi.btlogger.domain.battery.BatteryChannel
import jxl.Workbook
import jxl.write.Label
import jxl.write.WritableWorkbook
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val EXCEL_MIME_TYPE = "application/vnd.ms-excel"

/**
 * 只记录耳机电量后不再导出“手机电量”列；导入按表头名称读取，旧表格里的该列仍可导入。
 * 左耳、右耳、充电仓电量来自 SOUNDPEATS 私有协议，未开启读取时留空；左耳、右耳主从只有测试固件上报，写“主”“从”或留空。
 */
private val EXPORT_HEADERS = listOf(
    "设备名称", "设备别名", "蓝牙地址", "记录时间", "绑定状态", "设备类型", "蓝牙版本",
    "事件", "耳机电量", "左耳电量", "右耳电量", "充电仓电量", "左耳主从", "右耳主从", "媒体音量", "正在播放", "UUID",
    "手机支持编解码", "双方可用编解码", "当前使用编解码"
)

/**
 * 电量统计的列。
 *
 * Why 这几列：测试同事会用“耳机电量明细”自己手算满电续航，查对不上时先看三件事——
 * 系统上报跟的是哪只耳（换过主耳的这一列会出现“左耳→右耳”）、测速区间是从第几分钟算到第几分钟、
 * 区间内掉了几个点。连接时长改成该来源自己的首末点，避免一只耳提前没电时被整次连接的时长误导。
 *
 * 最后四列是可验收判定：起始是否满电、怎么结束的、这一行的数能不能当验收依据。
 * “参考原因”为空即表示可以直接验收；不合格时写出原因，测试同事不必再翻 SOP 对照。
 */
private val BATTERY_SESSION_HEADERS = listOf(
    "设备名称", "蓝牙地址", "电量来源", "主耳", "连接时间", "结束时间", "状态", "连接时长(分钟)",
    "起始电量(%)", "结束电量(%)", "累计消耗(%)", "平均掉电(%/小时)", "满电续航(小时)", "电量记录数",
    "测速区间开始", "测速区间结束", "测速区间(分钟)", "区间净降(%)",
    "上报精度(%)", "起始满电", "终止方式", "参考原因"
)

private val HEADSET_SAMPLE_HEADERS = listOf(
    "设备名称", "蓝牙地址", "连接时间", "记录时间", "连接后(分钟)",
    "耳机电量(%)", "左耳电量(%)", "右耳电量(%)", "充电仓电量(%)", "媒体音量(%)", "正在播放",
    "主耳", "主耳依据", "主耳电量(%)"
)

/** “测试信息”是报告封面：两列“项目 / 值”，口径说明也写在这里 */
private val TEST_INFO_HEADERS = listOf("项目", "值")

private const val RECORD_SHEET_NAME = "连接记录"
private const val BATTERY_SESSION_SHEET_NAME = "电量统计"
private const val HEADSET_SAMPLE_SHEET_NAME = "耳机电量明细"
private const val TEST_INFO_SHEET_NAME = "测试信息"

/** .xls 单个工作表最多 65536 行，留出余量后自动分表 */
internal const val MAX_ROWS_PER_SHEET = 60_000

/** 单元格：文本或数字；数字单元格在 Excel 里可以直接计算与绘图 */
private sealed interface ExportCell {
    data class Text(val value: String) : ExportCell
    data class Num(val value: Double) : ExportCell
}

private fun text(value: String) = ExportCell.Text(value)
private fun num(value: Number?) = value?.let { ExportCell.Num(it.toDouble()) }

/**
 * 将记录导出为 .xls 文件：首张“测试信息”是报告封面（测试档案、数据范围、口径与验收条件），
 * “连接记录”为全部原始记录，“电量统计”按连接汇总耳机掉电，“耳机电量明细”只列带耳机电量的记录
 * 并换算成连接后的分钟数，方便直接画续航曲线。任一表超过 [MAX_ROWS_PER_SHEET] 行时拆成“连接记录 2”等后续工作表。
 *
 * 必须在 IO 线程调用：写文件是阻塞操作，过去在主线程执行，记录多时会卡顿甚至 ANR。
 *
 * @param exportDir 导出目录（需在 FileProvider 的 files-path 范围内）
 * @param currDevice 设备快照，单条记录蓝牙版本未知时用于兜底；导出全部时仅使用其名称
 * @param testProfile 测试档案；有样机编号时一并写进文件名，方便按样机归档
 * @param appVersion 导出时的 App 版本，写进封面页，便于对应到当时的数据采集逻辑
 * @param maxRowsPerSheet 单张工作表的数据行上限，仅测试时调小；封面页不拆表
 * @return 写好的文件
 */
fun saveDataToSheet(
    exportDir: File,
    currDevice: DeviceInfo,
    records: List<RecordInfo>,
    testProfile: TestProfile? = null,
    appVersion: String = "",
    maxRowsPerSheet: Int = MAX_ROWS_PER_SHEET
): File {
    if (!exportDir.exists()) exportDir.mkdirs()
    val safeName = sanitizeFileName(currDevice.name).ifBlank { "device" }
    val sampleId = sanitizeFileName(testProfile?.sampleId.orEmpty())
    val fileName = listOf("BtLogger", safeName, sampleId, getCurrentDateTime()).filter { it.isNotEmpty() }
        .joinToString("_") + ".xls"
    val file = File(exportDir, fileName)

    val workbook = Workbook.createWorkbook(file)
    try {
        val exportedAt = System.currentTimeMillis()
        val infoRows = testInfoRows(currDevice, records, testProfile, appVersion, exportedAt)
        workbook.writeTable(TEST_INFO_SHEET_NAME, TEST_INFO_HEADERS, infoRows, MAX_ROWS_PER_SHEET)

        val recordRows = records.map { item ->
            val bluetoothVersion = item.bluetoothVersion
                .takeUnless { it == BLUETOOTH_VERSION_UNKNOWN }
                ?: currDevice.bluetoothVersion
            listOf(
                item.name,
                item.alias,
                item.mac,
                TimeUtils.millis2String(item.timestamp),
                bondStateLabel(item.bondState),
                deviceTypeLabel(item.deviceType),
                bluetoothVersion,
                getRecordEventLabel(item),
                item.headsetBatteryLevel.takeIf { it in 0..100 }?.toString() ?: "未上报",
                item.leftBatteryLevel.toLevelCell(),
                item.rightBatteryLevel.toLevelCell(),
                item.caseBatteryLevel.toLevelCell(),
                item.leftEarbudRole.toRoleCell(),
                item.rightEarbudRole.toRoleCell(),
                "${item.volume}%",
                if (item.isPlaying == 1) "是" else "否",
                item.uuids,
                item.phoneSupportedCodecs,
                item.negotiableCodecs,
                item.activeCodec
            ).map(::text)
        }
        workbook.writeTable(RECORD_SHEET_NAME, EXPORT_HEADERS, recordRows, maxRowsPerSheet)

        val battery = buildBatteryExport(records, now = System.currentTimeMillis())
        if (battery.sessions.isNotEmpty()) {
            val sessionRows = battery.sessions.map { row ->
                listOf(
                    text(row.name),
                    text(row.mac),
                    text(channelLabel(row.channel)),
                    text(primaryEarLabel(row)),
                    text(TimeUtils.millis2String(row.connectedAt)),
                    text(TimeUtils.millis2String(row.endedAt)),
                    text(if (row.ended) "已断开" else "连接中"),
                    num(row.durationMinutes),
                    num(row.startLevel),
                    num(row.endLevel),
                    num(row.consumed),
                    num(row.ratePerHour),
                    num(row.fullRuntimeHours),
                    num(row.sampleCount),
                    row.rateStartAt?.let { text(TimeUtils.millis2String(it)) },
                    row.rateEndAt?.let { text(TimeUtils.millis2String(it)) },
                    num(row.rateWindowMinutes),
                    num(row.rateDrop),
                    num(row.levelStep),
                    text(if (row.fullChargeStart) "是" else "否"),
                    text(row.terminal.label),
                    // 为空 = 可验收；多个原因用中文分号连起来，Excel 里不会误认成数字
                    text(row.reasons.joinToString("；"))
                )
            }
            val sampleRows = battery.samples.map { row ->
                listOf(
                    text(row.name),
                    text(row.mac),
                    text(TimeUtils.millis2String(row.connectedAt)),
                    text(TimeUtils.millis2String(row.timestamp)),
                    num(row.minutesSinceConnect),
                    num(row.level),
                    num(row.leftLevel),
                    num(row.rightLevel),
                    num(row.caseLevel),
                    num(row.volume),
                    text(if (row.isPlaying) "是" else "否"),
                    text(row.primaryEar?.let(::earLabel).orEmpty()),
                    text(row.primaryEarSource?.label.orEmpty()),
                    num(row.masterLevel)
                )
            }
            workbook.writeTable(BATTERY_SESSION_SHEET_NAME, BATTERY_SESSION_HEADERS, sessionRows, maxRowsPerSheet)
            workbook.writeTable(HEADSET_SAMPLE_SHEET_NAME, HEADSET_SAMPLE_HEADERS, sampleRows, maxRowsPerSheet)
        }
        workbook.write()
    } finally {
        workbook.close()
    }
    return file
}

/**
 * “测试信息”页的内容：先写这次测试的固定条件（测试档案），再写数据范围，
 * 最后把三张表的口径与可验收条件写清楚，报告离开 App 后仍然能自解释。
 */
private fun testInfoRows(
    device: DeviceInfo,
    records: List<RecordInfo>,
    profile: TestProfile?,
    appVersion: String,
    exportedAt: Long
): List<List<ExportCell?>> {
    val filled = profile ?: TestProfile()
    val codecs = records.map { it.activeCodec }
        .filter { it.isNotBlank() && it != CODEC_UNKNOWN }
        .distinct()
        .joinToString("、")
    val entries = buildList {
        add("导出时间" to TimeUtils.millis2String(exportedAt))
        add("App 版本" to appVersion.ifBlank { "未填写" })
        add("设备名称" to device.name)
        add("蓝牙地址" to device.mac)
        add("蓝牙版本" to device.bluetoothVersion.takeUnless { it == BLUETOOTH_VERSION_UNKNOWN }.orEmpty())
        add("样机编号" to filled.sampleId)
        add("固件版本" to filled.firmwareVersion)
        add("设定音量" to filled.volumePercent?.let { "$it%" }.orEmpty())
        add("降噪模式" to filled.ancMode?.label.orEmpty())
        add("室温" to filled.roomTemperature)
        add("测试员" to filled.tester)
        add("备注" to filled.note)
        add("记录条数" to records.size.toString())
        add("数据开始" to records.minOfOrNull { it.timestamp }?.let { TimeUtils.millis2String(it) }.orEmpty())
        add("数据结束" to records.maxOfOrNull { it.timestamp }?.let { TimeUtils.millis2String(it) }.orEmpty())
        add("当前使用编解码" to codecs)
        add("电量来源" to batterySourcesOf(records))
        add("" to "")
        add("口径：满电续航" to "100 ÷ 平均掉电速率（小时）；180 分钟掉 50% 即 6.0 小时")
        add("口径：平均掉电速率" to "测速区间内的净下降 ÷ 测速区间时长；换主耳、回充与单点毛刺不参与")
        add("口径：测速区间" to "同一主耳连续下降段中时间最长的一段；从 100% 起测时包含满电保持段；末档推断关机时算到断开，末档按用满一档计")
        add("口径：系统上报" to "只跟主耳；主耳切换后“主耳”列写出先后顺序（如 左耳→右耳）")
        add("口径：主耳依据" to "固件上报=耳机主从字节；电量比对=系统上报只与一只耳对得上；推断回填=同段后续证据反推；沿用上一次/默认左耳=没有证据，不代表真实主耳")
        add("可验收条件" to "“电量统计”的参考原因为空：起始 100%、低电关机（结束电量 ≤5% 或 10% 一档断在末档）、有效区间 ≥30 分钟")
        add("参考值说明" to "上报精度 ≥5% 的来源（如 10% 一档上报）误差约 ±5%，满电续航只作参考；按末档推断的关机已在参考原因注明")
    }
    return entries.map { (label, value) ->
        // 空值统一写“未填写”，避免一列空白让人以为导出失败；“备注”不填也写“未填写”同样更好读
        listOf(text(label), text(value.ifBlank { "未填写" }))
    }
}

/** “测试信息”页的“电量来源”：记录里出现过哪些电量，决定“电量统计”有几行 */
private fun batterySourcesOf(records: List<RecordInfo>): String = buildList {
    if (records.any { it.leftBatteryLevel in 0..100 }) add("左耳")
    if (records.any { it.rightBatteryLevel in 0..100 }) add("右耳")
    if (records.any { it.headsetBatteryLevel in 0..100 }) add("系统上报")
}.joinToString("、").ifBlank { "系统上报" }

/**
 * 写入一张表；超过 [maxRowsPerSheet] 行时依次写入“名称 2”“名称 3”…，每张都带表头。
 * 空单元格（null）不写入。
 */
private fun WritableWorkbook.writeTable(
    baseName: String,
    headers: List<String>,
    rows: List<List<ExportCell?>>,
    maxRowsPerSheet: Int
) {
    val chunks = rows.chunked(maxRowsPerSheet.coerceAtLeast(1)).ifEmpty { listOf(emptyList()) }
    chunks.forEachIndexed { chunkIndex, chunk ->
        val sheetName = if (chunkIndex == 0) baseName else "$baseName ${chunkIndex + 1}"
        val sheet = createSheet(sheetName, numberOfSheets)
        headers.forEachIndexed { column, title -> sheet.addCell(Label(column, 0, title)) }
        chunk.forEachIndexed { index, cells ->
            val row = index + 1
            cells.forEachIndexed { column, cell ->
                when (cell) {
                    is ExportCell.Text -> sheet.addCell(Label(column, row, cell.value))
                    is ExportCell.Num -> sheet.addCell(jxl.write.Number(column, row, cell.value))
                    null -> Unit
                }
            }
        }
    }
}

/**
 * 读取导出的 .xls 中的连接记录：首行为表头，其余为数据行（全部按文本读取）。
 *
 * 记录多时会拆成“连接记录”“连接记录 2”…多个工作表，这里按顺序合并；
 * 没有这些工作表的旧文件读取第一张数据表——跳过“测试信息”封面页，它的两列会被当成记录导入。
 * 必须在 IO 线程调用。
 */
fun readExportSheet(input: InputStream): Pair<List<String>, List<List<String>>> {
    val workbook = Workbook.getWorkbook(input)
    try {
        val sheets = workbook.sheets
            .filter { it.name == RECORD_SHEET_NAME || it.name.startsWith("$RECORD_SHEET_NAME ") }
            .ifEmpty { listOfNotNull(workbook.sheets.firstOrNull { it.name != TEST_INFO_SHEET_NAME }) }
        val tables = sheets.map { sheet ->
            (0 until sheet.rows).map { row -> sheet.getRow(row).map { it.contents.orEmpty() } }
        }
        val header = tables.firstOrNull()?.firstOrNull().orEmpty()
        return header to tables.flatMap { it.drop(1) }
    } finally {
        workbook.close()
    }
}

/**
 * 设备名可能包含 / : * 等文件系统不允许的字符，统一替换为下划线
 */
internal fun sanitizeFileName(name: String): String =
    name.trim()
        .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        .take(48)

private fun bondStateLabel(state: Int): String = when (state) {
    BluetoothDevice.BOND_NONE -> "未配对"
    BluetoothDevice.BOND_BONDING -> "正在配对"
    BluetoothDevice.BOND_BONDED -> "已配对"
    BluetoothDevice.ERROR -> "出错"
    else -> "其他"
}

private fun deviceTypeLabel(type: Int): String = when (type) {
    BluetoothDevice.DEVICE_TYPE_CLASSIC -> "经典蓝牙设备"
    BluetoothDevice.DEVICE_TYPE_LE -> "低功耗蓝牙设备"
    BluetoothDevice.DEVICE_TYPE_DUAL -> "支持经典蓝牙和低功耗蓝牙的设备"
    else -> "其他"
}

private fun getCurrentDateTime(): String {
    val sdf = SimpleDateFormat("yyyy_MM_dd_HH_mm_ss", Locale.getDefault())
    return sdf.format(Date())
}

/** 左右耳、充电仓电量：未知时留空，大多数耳机没有这几列数据，避免整列“未上报” */
private fun Int.toLevelCell(): String = takeIf { it in 0..100 }?.toString().orEmpty()

private fun Int.toRoleCell(): String = when (this) {
    EARBUD_ROLE_PRIMARY -> EXPORT_ROLE_PRIMARY
    EARBUD_ROLE_SECONDARY -> EXPORT_ROLE_SECONDARY
    else -> ""
}

private fun channelLabel(channel: BatteryChannel): String = when (channel) {
    BatteryChannel.HEADSET -> "系统上报"
    BatteryChannel.LEFT -> "左耳"
    BatteryChannel.RIGHT -> "右耳"
}

private fun earLabel(channel: BatteryChannel): String = when (channel) {
    BatteryChannel.LEFT -> "左耳"
    BatteryChannel.RIGHT -> "右耳"
    BatteryChannel.HEADSET -> ""
}

/**
 * 统计行的“主耳”：只有系统上报这一行有；换过主耳时按先后写出（“左耳→右耳”），
 * 让测试同事知道这一行的速率为什么与手算的不同。
 */
private fun primaryEarLabel(row: BatterySessionRow): String =
    if (row.channel != BatteryChannel.HEADSET) "" else row.primaryEars.joinToString("→") { earLabel(it) }

private fun getRecordEventLabel(record: RecordInfo): String {
    return when (record.eventType) {
        RecordEventType.CONNECTED -> "已连接"
        RecordEventType.DISCONNECTED -> "已断开"
        RecordEventType.CODEC_CHANGED -> "编解码切换"
        RecordEventType.BATTERY_CHANGED -> "电量更新"
        else -> "未知事件"
    }
}
