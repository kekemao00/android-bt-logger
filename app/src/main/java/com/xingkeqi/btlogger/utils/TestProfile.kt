package com.xingkeqi.btlogger.utils

/**
 * 一次续航测试的固定条件（测试档案）。
 *
 * Why:
 * 满电续航只在相同条件下才可比——音量、降噪模式、固件、室温任何一项不同，结果就能差出一两个小时。
 * 这些条件过去只写在测试同事自己的 Excel 备注里，App 导出的表里没有，换个人接手就说不清当时的测试环境。
 * 档案随导出文件一起写进“测试信息”页，半年后再翻这份报告仍然能复现。
 *
 * 字段全部可为空：不填就按“未填写”导出，不影响原有流程。
 *
 * @param sampleId 样机编号，如 S1-03；同一型号多台样机时用它区分
 * @param firmwareVersion 耳机固件版本；升级固件前后不能直接比较
 * @param volumePercent 设定音量（0~100）；App 另在每条记录里记实际媒体音量，这里记的是测试要求
 * @param ancMode 降噪模式；降噪开启会比关闭多耗电，必须记录
 * @param roomTemperature 室温，可写“23.5℃”或“23±1℃”
 * @param tester 测试员
 * @param note 其他条件，如播放曲目/白噪声、是否开 LDAC
 */
data class TestProfile(
    val sampleId: String = "",
    val firmwareVersion: String = "",
    val volumePercent: Int? = null,
    val ancMode: AncMode? = null,
    val roomTemperature: String = "",
    val tester: String = "",
    val note: String = ""
) {
    /** 一项都没填：导出时“测试信息”页只写“未填写”，不铺一堆空行 */
    val isEmpty: Boolean
        get() = sampleId.isBlank() && firmwareVersion.isBlank() && volumePercent == null &&
            ancMode == null && roomTemperature.isBlank() && tester.isBlank() && note.isBlank()
}

/**
 * 降噪模式。
 *
 * @param label 导出到“测试信息”页与弹框上的文字
 */
enum class AncMode(val label: String) {
    OFF("关闭"),
    ANC("降噪"),
    TRANSPARENCY("通透")
}
