package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.trigger.TriggerSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanToolPolicyTest {
    private val dangerous = listOf(
        Verb.RunCommand, Verb.RootCommand, Verb.PluginScript,
        Verb.EvaluateJs, Verb.Upload, Verb.ShareFile, Verb.ShareText, Verb.SmsSend,
        Verb.PhoneDataRead, Verb.CopyDeviceFile,
    )

    @Test fun userPlansKeepEveryTool() {
        for (verb in dangerous) {
            assertFalse("$verb", planDenies(RunOrigin.Trigger, TriggerSource.User, verb))
        }
    }

    @Test fun modelAndExternalPlansLoseExecutionAndEgress() {
        for (source in listOf(null, TriggerSource.Model, TriggerSource.External)) {
            for (verb in dangerous) {
                assertTrue("$source $verb", planDenies(RunOrigin.Trigger, source, verb))
            }
        }
    }

    @Test fun ordinaryToolsStayAvailableToNonUserPlans() {
        for (verb in listOf(Verb.Navigate, Verb.Tap, Verb.TypeText, Verb.AddCalendarEvent, Verb.WebSearch)) {
            assertFalse("$verb", planDenies(RunOrigin.Trigger, TriggerSource.External, verb))
        }
    }

    @Test fun otherOriginsAreNotAffected() {
        for (origin in RunOrigin.entries.filter { it != RunOrigin.Trigger }) {
            for (verb in dangerous) {
                assertFalse("$origin $verb", planDenies(origin, TriggerSource.External, verb))
            }
        }
    }
}
