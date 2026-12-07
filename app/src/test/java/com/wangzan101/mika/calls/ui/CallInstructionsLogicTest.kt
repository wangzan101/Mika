package com.wangzan101.mika.calls.ui

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallInstructionsLogicTest {
    @Test
    fun endOfTodayEpochMsReturnsNextLocalMidnight() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = Instant.parse("2026-12-07T06:30:00Z").toEpochMilli()
        val expectedMidnight = Instant.parse("2026-12-07T16:00:00Z").toEpochMilli()
        assertEquals(expectedMidnight, endOfTodayEpochMs(now, zone))
    }

    @Test
    fun resolveExpiryPresetDistinguishesForeverTodayAndCustomTimestamps() {
        val endOfToday = 1_796_659_200_000L
        assertEquals(CallInstructionExpiryPreset.Forever, resolveExpiryPreset(null, endOfToday))
        assertEquals(CallInstructionExpiryPreset.UntilTonight, resolveExpiryPreset(endOfToday, endOfToday))
        assertNull(resolveExpiryPreset(endOfToday - 60_000L, endOfToday))
    }

    @Test
    fun computeExpiryTimestampMatchesEachPreset() {
        val zone = ZoneId.of("UTC")
        val now = Instant.parse("2026-12-07T10:15:00Z").toEpochMilli()
        assertNull(computeExpiryTimestamp(CallInstructionExpiryPreset.Forever, now, zone))
        assertEquals(
            Instant.parse("2026-12-08T00:00:00Z").toEpochMilli(),
            computeExpiryTimestamp(CallInstructionExpiryPreset.UntilTonight, now, zone),
        )
        assertEquals(
            now + CALL_INSTRUCTION_TWO_HOURS_MS,
            computeExpiryTimestamp(CallInstructionExpiryPreset.TwoHours, now, zone),
        )
    }

    @Test
    fun isInstructionExpiredChecksNullFutureBoundaryAndPast() {
        assertFalse(isInstructionExpired(null, 1_000L))
        assertFalse(isInstructionExpired(1_001L, 1_000L))
        assertTrue(isInstructionExpired(1_000L, 1_000L))
        assertTrue(isInstructionExpired(999L, 1_000L))
    }

    @Test
    fun canSaveInstructionDraftRequiresAllNonBlankFieldsWithinResponseLimit() {
        assertFalse(canSaveInstructionDraft("", "When", "Reply"))
        assertFalse(canSaveInstructionDraft("   ", "When", "Reply"))
        assertFalse(canSaveInstructionDraft("Title", "  ", "Reply"))
        assertFalse(canSaveInstructionDraft("Title", "When", "\n\t"))
        assertTrue(canSaveInstructionDraft("Title", "When", "Reply"))
        assertTrue(canSaveInstructionDraft("Title", "When", "a".repeat(CALL_INSTRUCTION_MAX_RESPONSE_CHARS)))
        assertFalse(canSaveInstructionDraft("Title", "When", "a".repeat(CALL_INSTRUCTION_MAX_RESPONSE_CHARS + 1)))
    }

    @Test
    fun formatExpiryTimeRespectsExplicitLocaleAndZone() {
        val epoch = Instant.parse("2026-12-07T16:00:00Z").toEpochMilli()
        val utc = formatExpiryTime(epoch, Locale.US, ZoneId.of("UTC"))
        val shanghai = formatExpiryTime(epoch, Locale.US, ZoneId.of("Asia/Shanghai"))
        assertTrue(utc.isNotBlank())
        assertTrue(shanghai.isNotBlank())
        assertNotEquals(utc, shanghai)
    }
}
