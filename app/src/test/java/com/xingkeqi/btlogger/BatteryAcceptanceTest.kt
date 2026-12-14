package com.xingkeqi.btlogger

import com.xingkeqi.btlogger.domain.battery.ACCEPT_MIN_RATE_MINUTES
import com.xingkeqi.btlogger.domain.battery.POWER_OFF_LEVEL
import com.xingkeqi.btlogger.domain.battery.SessionTerminal
import com.xingkeqi.btlogger.domain.battery.evaluateSession
import com.xingkeqi.btlogger.domain.battery.levelStepOf
import com.xingkeqi.btlogger.domain.battery.terminalOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryAcceptanceTest {

    // ---- 上报精度 ----

    @Test
    fun levelStepOf_measuresReportingStep() {
        // Air6 这类 1% 一档
        assertEquals(1, levelStepOf(listOf(100, 99, 98, 97)))
        // Clip2 系统上报这类 10% 一档
        assertEquals(10, levelStepOf(listOf(100, 90, 80, 70)))
        // 起测时已经掉到 99%：第一档是 9 个点，仍按常见的 10% 一档算，不误报成 9%
        assertEquals(10, levelStepOf(listOf(99, 90, 80, 70)))
    }

    @Test
    fun levelStepOf_ignoresPlateausAndSmallJitter() {
        // 同一档重复上报不算步进；回升（换主耳）也不影响最小步进
        assertEquals(5, levelStepOf(listOf(100, 100, 95, 95, 100, 90)))
    }

    @Test
    fun levelStepOf_returnsNullWhenNothingToCompare() {
        assertNull(levelStepOf(emptyList()))
        // 整段只有一种电量：无从判断档位
        assertNull(levelStepOf(listOf(87, 87, 87)))
        // 越界的读数不参与判断
        assertNull(levelStepOf(listOf(87, -1, 120)))
    }

    // ---- 终止方式 ----

    @Test
    fun terminalOf_distinguishesPowerOffFromEarlyStop() {
        assertEquals(SessionTerminal.POWER_OFF, terminalOf(0, ended = true))
        assertEquals(SessionTerminal.POWER_OFF, terminalOf(POWER_OFF_LEVEL, ended = true))
        assertFalse(terminalOf(POWER_OFF_LEVEL, ended = true) == SessionTerminal.INTERRUPTED)
        assertEquals(SessionTerminal.INTERRUPTED, terminalOf(POWER_OFF_LEVEL + 1, ended = true))
        assertEquals(SessionTerminal.ONGOING, terminalOf(37, ended = false))
        assertEquals(SessionTerminal.UNKNOWN, terminalOf(null, ended = true))
    }

    // ---- 可验收判定 ----

    @Test
    fun evaluateSession_acceptsCleanFullRun() {
        val acceptance = evaluateSession(
            levels = listOf(100, 99, 98, 97, 96, 5, 4),
            ended = true,
            endLevel = 4,
            rateWindowMinutes = 120.0
        )
        assertTrue(acceptance.acceptable)
        assertTrue(acceptance.reasons.isEmpty())
        assertTrue(acceptance.fullChargeStart)
        assertEquals(SessionTerminal.POWER_OFF, acceptance.terminal)
        assertEquals(1, acceptance.levelStep)
    }

    @Test
    fun evaluateSession_flagsStartBelowFull() {
        val acceptance = evaluateSession(
            levels = listOf(97, 96, 95),
            ended = true,
            endLevel = 3,
            rateWindowMinutes = 60.0
        )
        assertFalse(acceptance.fullChargeStart)
        assertFalse(acceptance.acceptable)
        assertEquals(listOf("起始未满电(97%)"), acceptance.reasons)
    }

    @Test
    fun evaluateSession_flagsEarlyStop() {
        val acceptance = evaluateSession(
            levels = listOf(100, 90, 80, 70),
            ended = true,
            endLevel = 42,
            rateWindowMinutes = 90.0
        )
        assertTrue(acceptance.reasons.contains("未测到低电关机(42%)"))
    }

    @Test
    fun evaluateSession_flagsOngoingSessionWithoutCallingItEarlyStop() {
        val acceptance = evaluateSession(
            levels = listOf(100, 99, 98),
            ended = false,
            endLevel = 98,
            rateWindowMinutes = 40.0
        )
        assertEquals(SessionTerminal.ONGOING, acceptance.terminal)
        assertEquals(listOf("连接未结束"), acceptance.reasons)
    }

    @Test
    fun evaluateSession_flagsShortWindowAndMissingRate() {
        assertEquals(
            listOf("有效区间不足(12分钟)"),
            evaluateSession(listOf(100, 99), ended = true, endLevel = 2, rateWindowMinutes = 12.0).reasons
        )
        assertEquals(
            listOf("无法计算满电续航"),
            evaluateSession(listOf(100), ended = true, endLevel = 3, rateWindowMinutes = null).reasons
        )
        // 正好 30 分钟的边界算通过
        assertTrue(
            evaluateSession(listOf(100, 99), ended = true, endLevel = 3, rateWindowMinutes = ACCEPT_MIN_RATE_MINUTES)
                .acceptable
        )
    }

    @Test
    fun evaluateSession_reportsReasonsInReadingOrder() {
        val acceptance = evaluateSession(
            levels = listOf(99, 90, 80),
            ended = true,
            endLevel = 18,
            rateWindowMinutes = 5.0
        )
        assertEquals(
            listOf("起始未满电(99%)", "未测到低电关机(18%)", "有效区间不足(5分钟)", "10% 一档上报"),
            acceptance.reasons
        )
    }
}
