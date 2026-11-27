package com.wangzan101.mika.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSchedulePolicyTest {
    @Test
    fun callerMustBeExplicitlyAllowed() {
        assertTrue(ExternalSchedule.callerAllowed("com.example.tasker", setOf("com.example.tasker")))
        assertFalse(ExternalSchedule.callerAllowed("com.example.other", setOf("com.example.tasker")))
        assertFalse(ExternalSchedule.callerAllowed(null, setOf("com.example.tasker")))
    }

    @Test
    fun emptyAllowlistRejectsEverything() {
        assertFalse(ExternalSchedule.callerAllowed("com.example.tasker", emptySet()))
    }
}
