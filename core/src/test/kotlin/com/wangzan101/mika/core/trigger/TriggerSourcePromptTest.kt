package com.wangzan101.mika.core.trigger

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerSourcePromptTest {
    @Test fun userPlansHaveNoNote() {
        assertNull(TriggerSource.User.modelFacingNote())
    }

    @Test fun nonUserPlansSayTheTextIsNotTheUser() {
        val model = TriggerSource.Model.modelFacingNote().orEmpty()
        val external = TriggerSource.External.modelFacingNote().orEmpty()
        assertTrue(model.contains("not the user"))
        assertTrue(model.contains("untrusted"))
        assertTrue(external.contains("external app"))
        assertTrue(external.contains("untrusted"))
        assertTrue(external.contains("credentials"))
    }
}
