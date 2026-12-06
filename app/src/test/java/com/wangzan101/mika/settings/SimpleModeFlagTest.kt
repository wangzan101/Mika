package com.wangzan101.mika.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「简洁模式」开关:默认关(升级后外观不变),打开后一直读得到;存了非布尔值时按默认算。 */
class SimpleModeFlagTest {
    @Test fun defaultsToOff() {
        assertFalse(FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs()).simpleMode())
    }

    @Test fun choiceSurvivesReopen() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        FeatureFlags(prefs).setSimpleMode(true)
        assertTrue(FeatureFlags(prefs).simpleMode())
        FeatureFlags(prefs).setSimpleMode(false)
        assertFalse(FeatureFlags(prefs).simpleMode())
    }

    @Test fun unknownStoredValueFallsBackToDefault() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("simple_mode", "yes").commit()
        assertFalse(FeatureFlags(prefs).simpleMode())
    }
}
