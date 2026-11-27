package com.wangzan101.mika.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureFlagsExternalScheduleCallersTest {
    @Test fun defaultsEmptyAndPersists() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        assertEquals(emptySet<String>(), flags.externalScheduleCallers())
        flags.setExternalScheduleCallers(setOf("com.example.tasker", " "))
        assertEquals(setOf("com.example.tasker"), FeatureFlags(prefs).externalScheduleCallers())
        flags.setExternalScheduleCallers(emptySet())
        assertEquals(emptySet<String>(), FeatureFlags(prefs).externalScheduleCallers())
    }
}
