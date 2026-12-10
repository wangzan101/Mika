package com.wangzan101.mika.calls.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 开场和来意不自报身份;代码拼的来意带语气词、拆成短句。 */
class PhoneScriptV43Test {
    private val profile = "\n机主资料：称呼：王先生"

    @Test fun purposeHasNoSelfIntroAndIsSplit() {
        val p = PhoneScript.quickPurpose("打给「东田造型」，想约周六下午2点左右剪发，指定Tony老师，男士短发。$profile", "王先生", "理发")
        assertFalse(p, p.contains("秘书"))
        assertTrue(p, p.startsWith("嗯，是这样，"))
        assertTrue(p, p.contains("想找Tony老师"))
        assertTrue(p, p.count { it == '。' } >= 2)
    }

    @Test fun openingWithoutCalleeHasNoSelfIntro() {
        assertEquals("喂，您好。", PhoneScript.quickOpening("订本周五晚上的位置，三位。$profile", "王先生", "餐厅"))
        assertEquals("喂，您好，是外婆家吧？", PhoneScript.quickOpening("打给「外婆家」，订位。$profile", "王先生", "餐厅"))
    }

    @Test fun promptsTellTheModelNotToIntroduceItself() {
        assertTrue(PhoneScript.COMMON.contains("开口不自报身份"))
        assertTrue(PhoneScript.PREP_SYS.contains("purpose 不自报身份"))
    }
}
