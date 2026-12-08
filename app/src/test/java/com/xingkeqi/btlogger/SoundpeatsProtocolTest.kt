package com.xingkeqi.btlogger

import com.xingkeqi.btlogger.service.earbud.BatteryReply
import com.xingkeqi.btlogger.service.earbud.EarbudLevels
import com.xingkeqi.btlogger.service.earbud.EarbudPart
import com.xingkeqi.btlogger.service.earbud.EarbudRole
import com.xingkeqi.btlogger.service.earbud.SoundpeatsFrame
import com.xingkeqi.btlogger.service.earbud.SoundpeatsFrameParser
import com.xingkeqi.btlogger.service.earbud.SoundpeatsProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundpeatsProtocolTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** 电量回复：`FF 04 00 02 00 0A 83 xx [状态][百分比]` */
    private fun reply(commandLow: Int, level: Int, status: Int = 0x00) =
        bytes(0xFF, 0x04, 0x00, 0x02, 0x00, 0x0A, 0x83, commandLow, status, level)

    private fun parseAll(vararg chunks: ByteArray): List<BatteryReply> {
        val parser = SoundpeatsFrameParser()
        return chunks.flatMap { parser.feed(it) }.mapNotNull(SoundpeatsProtocol::parseBatteryReply)
    }

    @Test
    fun request_matchesSoundpeatsAppFrames() {
        assertEquals(bytes(0xFF, 0x04, 0x00, 0x00, 0x00, 0x0A, 0x03, 0x06).toList(), SoundpeatsProtocol.request(SoundpeatsProtocol.CMD_LEFT_BATTERY).toList())
        assertEquals(bytes(0xFF, 0x04, 0x00, 0x00, 0x00, 0x0A, 0x03, 0x07).toList(), SoundpeatsProtocol.request(SoundpeatsProtocol.CMD_RIGHT_BATTERY).toList())
        assertEquals(bytes(0xFF, 0x04, 0x00, 0x00, 0x00, 0x0A, 0x03, 0x23).toList(), SoundpeatsProtocol.request(SoundpeatsProtocol.CMD_CASE_BATTERY).toList())
        assertEquals(bytes(0xFF, 0x04, 0x00, 0x00, 0x00, 0x0A, 0x03, 0x09).toList(), SoundpeatsProtocol.request(SoundpeatsProtocol.CMD_FIRMWARE_VERSION).toList())
    }

    @Test
    fun parser_readsLeftRightAndCaseFromOneChunk() {
        val replies = parseAll(reply(0x06, 85) + reply(0x07, 90) + reply(0x23, 60))

        assertEquals(
            listOf(
                BatteryReply(EarbudPart.LEFT, 85),
                BatteryReply(EarbudPart.RIGHT, 90),
                BatteryReply(EarbudPart.CASE, 60)
            ),
            replies
        )
    }

    @Test
    fun parser_waitsForFramesSplitAcrossReads() {
        val frame = reply(0x06, 42)
        val parser = SoundpeatsFrameParser()

        assertTrue(parser.feed(frame.copyOfRange(0, 3)).isEmpty())
        assertTrue(parser.feed(frame.copyOfRange(3, 9)).isEmpty())
        val frames = parser.feed(frame.copyOfRange(9, frame.size))

        assertEquals(listOf(SoundpeatsFrame(0x8306, listOf(0x00.toByte(), 42.toByte()))), frames)
    }

    @Test
    fun parser_skipsGarbageBeforeHeader() {
        assertEquals(listOf(BatteryReply(EarbudPart.RIGHT, 70)), parseAll(bytes(0x00, 0x12, 0x34) + reply(0x07, 70)))
    }

    @Test
    fun parser_resyncsOnNextHeaderWhenLengthFieldIsTooLarge() {
        // 长度字段写成 16，实际只发了 2 字节；等不齐时按后面紧跟的充电仓回复重新对齐，后者不能被吞掉
        val broken = bytes(0xFF, 0x04, 0x00, 0x10, 0x00, 0x0A, 0x83, 0x07, 0x00, 0x5A)

        assertEquals(
            listOf(BatteryReply(EarbudPart.RIGHT, 90), BatteryReply(EarbudPart.CASE, 60)),
            parseAll(broken + reply(0x23, 60))
        )
    }

    @Test
    fun parser_dropsOversizedLeftovers() {
        val parser = SoundpeatsFrameParser(maxBufferBytes = 16)
        // 长度 0xF0 的帧永远等不齐，超过上限后丢弃，之后的正常回复照常解析
        assertTrue(parser.feed(bytes(0xFF, 0x04, 0x00, 0xF0, 0x00, 0x0A, 0x83, 0x06) + ByteArray(12)).isEmpty())

        val frames = parser.feed(reply(0x06, 30))

        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 30)), frames.mapNotNull(SoundpeatsProtocol::parseBatteryReply))
    }

    @Test
    fun parseBatteryReply_treatsZeroAndInvalidAsOffline() {
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, null)), parseAll(reply(0x06, 0)))
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, null)), parseAll(reply(0x06, 0xFF)))
        assertEquals(listOf(BatteryReply(EarbudPart.RIGHT, 100)), parseAll(reply(0x07, 100)))
        assertEquals(listOf(BatteryReply(EarbudPart.RIGHT, 1)), parseAll(reply(0x07, 1)))
    }

    @Test
    fun parseBatteryReply_requiresTwoBytePayloadForCase() {
        // 不支持充电仓电量的型号会回一字节，App 视为无效
        val shortCase = bytes(0xFF, 0x04, 0x00, 0x01, 0x00, 0x0A, 0x83, 0x23, 0x01)
        val shortLeft = bytes(0xFF, 0x04, 0x00, 0x01, 0x00, 0x0A, 0x83, 0x06, 0x01)

        assertEquals(listOf(BatteryReply(EarbudPart.CASE, null), BatteryReply(EarbudPart.LEFT, null)), parseAll(shortCase + shortLeft))
    }

    @Test
    fun parseBatteryReply_ignoresOtherCommands() {
        val firmware = bytes(0xFF, 0x04, 0x00, 0x02, 0x00, 0x0A, 0x83, 0x09, 0x01, 0x02)
        val request = SoundpeatsProtocol.request(SoundpeatsProtocol.CMD_LEFT_BATTERY)

        assertEquals(emptyList<BatteryReply>(), parseAll(firmware + request))
    }

    @Test
    fun isSupported_onlySoundpeatsWithSerialPort() {
        val uuids = "00001101-0000-1000-8000-00805f9b34fb, 0000111e-0000-1000-8000-00805f9b34fb"

        assertTrue(SoundpeatsProtocol.isSupported("SOUNDPEATS Aura Nebula", uuids))
        assertTrue(SoundpeatsProtocol.isSupported("Soundpeats Air4 Pro", ""))
        assertFalse(SoundpeatsProtocol.isSupported("SOUNDPEATS Capsule3 Pro", uuids))
        assertFalse(SoundpeatsProtocol.isSupported("SOUNDPEATS QCY T13", uuids))
        assertFalse(SoundpeatsProtocol.isSupported("Galaxy Buds2", uuids))
        assertFalse(SoundpeatsProtocol.isSupported("SOUNDPEATS Aura Nebula", "0000111e-0000-1000-8000-00805f9b34fb"))
    }

    @Test
    fun earbudLevels_mergesRepliesPerPart() {
        val levels = EarbudLevels.UNKNOWN
            .with(BatteryReply(EarbudPart.LEFT, 80))
            .with(BatteryReply(EarbudPart.RIGHT, 90))
            .with(BatteryReply(EarbudPart.CASE, 50))
            .with(BatteryReply(EarbudPart.LEFT, null))

        assertEquals(EarbudLevels(left = null, right = 90, case = 50), levels)
        assertFalse(levels.isEmpty)
        assertTrue(EarbudLevels.UNKNOWN.isEmpty)
        assertNull(EarbudLevels.UNKNOWN.left)
    }

    @Test
    fun parser_repairsZeroLengthRepliesLikeSoundpeatsApp() {
        // CyberGear：长度写 0 但仍带 payload，按下一个帧头或数据末尾推算
        val zeroLeft = bytes(0xFF, 0x04, 0x00, 0x00, 0x00, 0x0A, 0x83, 0x06, 0x01, 0x50)
        val zeroRight = bytes(0xFF, 0x04, 0x00, 0x00, 0x00, 0x0A, 0x83, 0x07, 0x00, 0x46)

        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 80), BatteryReply(EarbudPart.RIGHT, 70)), parseAll(zeroLeft + zeroRight))
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 80)), parseAll(zeroLeft))
    }

    /** 测试固件的电量回复：`FF 04 00 03 00 0A 83 xx [状态][百分比][主从]` */
    private fun roleReply(commandLow: Int, level: Int, role: Int) =
        bytes(0xFF, 0x04, 0x00, 0x03, 0x00, 0x0A, 0x83, commandLow, 0x00, level, role)

    @Test
    fun parseBatteryReply_readsPrimaryAndSecondaryFromTestFirmware() {
        // 与发给方案商的示例字节一致
        val primary = bytes(0xFF, 0x04, 0x00, 0x03, 0x00, 0x0A, 0x83, 0x06, 0x00, 0x64, 0x01)
        val secondary = bytes(0xFF, 0x04, 0x00, 0x03, 0x00, 0x0A, 0x83, 0x06, 0x00, 0x64, 0x00)

        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 100, EarbudRole.PRIMARY)), parseAll(primary))
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 100, EarbudRole.SECONDARY)), parseAll(secondary))
        assertEquals(listOf(BatteryReply(EarbudPart.RIGHT, 72, EarbudRole.SECONDARY)), parseAll(roleReply(0x07, 72, 0x00)))
    }

    @Test
    fun parseBatteryReply_leavesRoleUnknownForOriginalFormat() {
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 100, role = null)), parseAll(bytes(0xFF, 0x04, 0x00, 0x02, 0x00, 0x0A, 0x83, 0x06, 0x00, 0x64)))
    }

    @Test
    fun parseBatteryReply_treatsUnexpectedRoleOrOfflineEarAsUnknownRole() {
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 80, role = null)), parseAll(roleReply(0x06, 80, 0x02)))
        // 放回充电仓（电量 0）时主从没有意义
        assertEquals(listOf(BatteryReply(EarbudPart.RIGHT, null, role = null)), parseAll(roleReply(0x07, 0, 0x01)))
    }

    @Test
    fun parser_handlesMixedFormatsAndSplitReads() {
        val parser = SoundpeatsFrameParser()
        val stream = roleReply(0x06, 85, 0x01) + reply(0x07, 90) + roleReply(0x07, 88, 0x00) + reply(0x23, 60)
        // 任意位置切开，回复都不能丢或错位
        val chunks = listOf(stream.copyOfRange(0, 10), stream.copyOfRange(10, 15), stream.copyOfRange(15, stream.size))

        assertEquals(
            listOf(
                BatteryReply(EarbudPart.LEFT, 85, EarbudRole.PRIMARY),
                BatteryReply(EarbudPart.RIGHT, 90),
                BatteryReply(EarbudPart.RIGHT, 88, EarbudRole.SECONDARY),
                BatteryReply(EarbudPart.CASE, 60)
            ),
            chunks.flatMap { parser.feed(it) }.mapNotNull(SoundpeatsProtocol::parseBatteryReply)
        )
    }

    @Test
    fun parseBatteryReply_keepsCaseRuleWhenEarRepliesCarryRole() {
        // 主从只加在左右耳回复上；充电仓若也多一字节，仍按原规则视为无效
        val longCase = bytes(0xFF, 0x04, 0x00, 0x03, 0x00, 0x0A, 0x83, 0x23, 0x00, 0x3C, 0x01)

        assertEquals(listOf(BatteryReply(EarbudPart.CASE, null)), parseAll(longCase))
    }

    @Test
    fun earbudLevels_tracksRolePerEar() {
        val levels = EarbudLevels.UNKNOWN
            .with(BatteryReply(EarbudPart.LEFT, 80, EarbudRole.PRIMARY))
            .with(BatteryReply(EarbudPart.RIGHT, 70, EarbudRole.SECONDARY))
        val swapped = levels
            .with(BatteryReply(EarbudPart.LEFT, 80, EarbudRole.SECONDARY))
            .with(BatteryReply(EarbudPart.RIGHT, 70, EarbudRole.PRIMARY))

        assertEquals(EarbudLevels(left = 80, right = 70, leftRole = EarbudRole.PRIMARY, rightRole = EarbudRole.SECONDARY), levels)
        // 电量不变、主耳换了一只也算变化
        assertTrue(swapped != levels)
        // 左耳放回充电仓：电量与主从一起清掉
        assertEquals(EarbudLevels(right = 70, rightRole = EarbudRole.PRIMARY), swapped.with(BatteryReply(EarbudPart.LEFT, null)))
    }

    @Test
    fun parser_repairsMiniProHsLengthOneReplies() {
        // Mini Pro HS：长度写 1，实际 payload 2 字节
        assertEquals(listOf(BatteryReply(EarbudPart.LEFT, 80)), parseAll(bytes(0xFF, 0x04, 0x00, 0x01, 0x00, 0x0A, 0x83, 0x06, 0x01, 0x50)))
        // 真正只回 1 字节时不修正：单独到达、或紧跟下一个帧头，都不能吞掉后面的回复
        assertEquals(listOf(BatteryReply(EarbudPart.CASE, null)), parseAll(bytes(0xFF, 0x04, 0x00, 0x01, 0x00, 0x0A, 0x83, 0x23, 0x01)))
        assertEquals(
            listOf(BatteryReply(EarbudPart.CASE, null), BatteryReply(EarbudPart.LEFT, 60)),
            parseAll(bytes(0xFF, 0x04, 0x00, 0x01, 0x00, 0x0A, 0x83, 0x23, 0x01) + reply(0x06, 60))
        )
    }
}
